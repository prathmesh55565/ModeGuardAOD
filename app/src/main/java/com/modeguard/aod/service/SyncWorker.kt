package com.modeguard.aod.service

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.modeguard.aod.core.AuthManager
import com.modeguard.aod.core.RingerModeController
import com.modeguard.aod.core.EntitlementRepository
import com.modeguard.aod.core.ObservabilityManager
import com.modeguard.aod.core.PermissionHelper
import com.modeguard.aod.core.RemoteConfigManager
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.data.SyncQueueItem
import com.modeguard.aod.data.VipContact
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * WorkManager watchdog & offline-first Firestore sync engine:
 * 1. Verifies ScreenMonitorService liveness, ringerMode, alarmVolume, and DND access.
 * 2. Restarts ScreenMonitorService if opted in and permitted.
 * 3. Drains coalesced offline mutations (settings, vipContacts) with last-write-wins semantics.
 * 4. Publishes device heartbeat telemetry and pulls remote updates when stale.
 */
class SyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        return try {
            runHealthWatchdog(ctx)
            RemoteConfigManager.initializeAndFetch(ctx)

            val eval = EntitlementRepository.evaluateLocal(ctx)
            if (eval.requiresNetworkResync && isFirebaseReady(ctx)) {
                EntitlementRepository.claimTrial(ctx)
            }

            if (isFirebaseReady(ctx)) {
                syncWithFirestore(ctx)
            }
            Result.success()
        } catch (e: Exception) {
            ObservabilityManager.recordNonFatal(ctx, "sync_worker", e)
            Result.retry()
        }
    }

    private fun runHealthWatchdog(ctx: Context) {
        val perms = PermissionHelper.checkAll(ctx)
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val mode = RingerModeController.refreshSnapshot(ctx, "sync_worker").mode
        val alarmVol = am.getStreamVolume(AudioManager.STREAM_ALARM)
        val serviceAlive = ScreenMonitorService.isRunning

        if (AppPrefs.isMonitorDesired(ctx) && !serviceAlive && perms.coreAodReady && AppPrefs.hasAccess(ctx)) {
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, ScreenMonitorService::class.java))
                ObservabilityManager.breadcrumb(ctx, "watchdog", "Restarted dead ScreenMonitorService")
            } catch (e: Exception) {
                ObservabilityManager.recordNonFatal(ctx, "watchdog_restart", e)
            }
        }

        val summary = "mode=$mode alarmVol=$alarmVol dnd=${perms.dnd} service=${ScreenMonitorService.isRunning}"
        AppPrefs.setLastHealthSummary(ctx, summary)
        ObservabilityManager.setServiceRunning(ctx, ScreenMonitorService.isRunning)
    }

    private suspend fun syncWithFirestore(ctx: Context) {
        val uid = AuthManager.ensureSignedIn(ctx) ?: return
        val db = FirebaseFirestore.getInstance()
        val userRef = db.collection("users").document(uid)

        // 1. Drain offline queue with last-write-wins timestamp checks.
        val pending = AppPrefs.getSyncQueue(ctx)
        val failed = mutableListOf<SyncQueueItem>()

        for (item in pending) {
            try {
                when (item.entityType) {
                    "settings" -> {
                        val settingsRef = userRef.collection("settings").document("main")
                        val remoteSnap = settingsRef.get().await()
                        val remoteUpdated = remoteSnap.getLong("updatedAt") ?: 0L
                        if (item.updatedAt >= remoteUpdated) {
                            settingsRef.set(jsonToMap(item.payloadJson), SetOptions.merge()).await()
                        }
                    }

                    "vip_upsert" -> {
                        val contactRef = userRef.collection("vipContacts").document(item.entityId)
                        val remoteSnap = contactRef.get().await()
                        val remoteUpdated = remoteSnap.getLong("updatedAt") ?: 0L
                        if (item.updatedAt >= remoteUpdated) {
                            contactRef.set(jsonToMap(item.payloadJson), SetOptions.merge()).await()
                        }
                    }

                    "vip_delete" -> {
                        userRef.collection("vipContacts").document(item.entityId).delete().await()
                    }
                }
            } catch (e: Exception) {
                ObservabilityManager.recordNonFatal(ctx, "sync_item_${item.entityType}", e)
                failed.add(item)
            }
        }
        AppPrefs.saveSyncQueue(ctx, failed)

        // 2. Pull remote settings & VIP contacts if queue is empty (avoid overwriting local unsent edits).
        if (failed.isEmpty()) {
            try {
                val settingsSnap = userRef.collection("settings").document("main").get().await()
                val remoteData = settingsSnap.data
                val remoteUpdated = (remoteData?.get("updatedAt") as? Number)?.toLong() ?: 0L
                if (remoteData != null &&
                    remoteUpdated > AppPrefs.getSettingsUpdatedAt(ctx) &&
                    !RingerModeController.isWithinSelfEchoWindow()
                ) {
                    AppPrefs.applyRemoteSettings(ctx, remoteData, remoteUpdated)
                }

                val vipDocs = userRef.collection("vipContacts").get().await()
                val contacts = vipDocs.documents.mapNotNull { doc ->
                    val e164 = doc.getString("phoneE164") ?: return@mapNotNull null
                    VipContact(
                        name = doc.getString("displayName") ?: e164,
                        phone = e164,
                        phoneE164 = e164,
                        snoozeUntilMs = doc.getLong("snoozeUntilMs") ?: 0L,
                        updatedAt = doc.getLong("updatedAt") ?: 0L
                    )
                }
                if (contacts.isNotEmpty() || AppPrefs.getVipContacts(ctx).isEmpty()) {
                    AppPrefs.replaceVipContactsFromRemote(ctx, contacts)
                }
            } catch (e: Exception) {
                ObservabilityManager.recordNonFatal(ctx, "sync_pull", e)
            }
        }

        // 3. Publish device registry heartbeat.
        try {
            val installId = AppPrefs.getInstallationId(ctx)
            val pkgInfo = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pkgInfo.longVersionCode.toInt()
            } else {
                @Suppress("DEPRECATION")
                pkgInfo.versionCode
            }
            val heartbeat = hashMapOf(
                "manufacturer" to (Build.MANUFACTURER ?: "unknown"),
                "model" to (Build.MODEL ?: "unknown"),
                "sdkInt" to Build.VERSION.SDK_INT,
                "appVersionCode" to versionCode,
                "serviceHealthy" to ScreenMonitorService.isRunning,
                "lastHeartbeatAt" to System.currentTimeMillis()
            )
            userRef.collection("devices").document(installId)
                .set(heartbeat, SetOptions.merge())
                .await()
        } catch (e: Exception) {
            ObservabilityManager.recordNonFatal(ctx, "device_heartbeat", e)
        }
    }

    private fun isFirebaseReady(ctx: Context): Boolean {
        return try {
            FirebaseApp.getApps(ctx).isNotEmpty()
        } catch (_: Exception) {
            false
        }
    }

    private fun jsonToMap(json: String): Map<String, Any?> {
        val obj = JSONObject(json)
        val out = mutableMapOf<String, Any?>()
        obj.keys().forEach { key ->
            val value = obj.get(key)
            out[key] = when (value) {
                is JSONObject -> jsonToMap(value.toString())
                JSONObject.NULL -> null
                else -> value
            }
        }
        return out
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "modeguard_health_sync_periodic"
        private const val IMMEDIATE_WORK_NAME = "modeguard_health_sync_now"

        fun schedulePeriodic(context: Context) {
            val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun enqueueImmediateSync(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
