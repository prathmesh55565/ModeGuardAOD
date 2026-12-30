package com.modeguard.aod.service

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.modeguard.aod.R
import com.modeguard.aod.core.GuardMode
import com.modeguard.aod.core.ModeSnapshot
import com.modeguard.aod.core.OEMProfileResolver
import com.modeguard.aod.core.ObservabilityManager
import com.modeguard.aod.core.PocketGuard
import com.modeguard.aod.core.RemoteConfigManager
import com.modeguard.aod.core.RingerModeController
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.ui.AodModeOverlayActivity
import com.modeguard.aod.ui.MainActivity
import com.modeguard.aod.widget.ModeGuardWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

class ScreenMonitorService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var modeObserverJob: Job? = null
    private val launchInFlight = AtomicBoolean(false)
    private var lastTriggerElapsedMs = 0L
    private var pendingLaunchRunnable: Runnable? = null

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> handleScreenOff(context.applicationContext)

                Intent.ACTION_SCREEN_ON -> {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastAodLaunchElapsedMs > SELF_WAKE_WINDOW_MS) {
                        ignoreNextScreenOff.set(false)
                        lastTriggerElapsedMs = 0L
                    }
                    val snapshot = RingerModeController.refreshSnapshot(context, source = "screen_on")
                    updateNotification(snapshot)
                    ModeGuardWidgetProvider.refreshFromSnapshot(context, snapshot)
                }

                Intent.ACTION_USER_PRESENT -> {
                    ignoreNextScreenOff.set(false)
                    lastTriggerElapsedMs = 0L
                    val snapshot = RingerModeController.refreshSnapshot(context, source = "user_present")
                    updateNotification(snapshot)
                    ModeGuardWidgetProvider.refreshFromSnapshot(context, snapshot)
                }
            }
        }
    }

    private fun handleScreenOff(appCtx: Context) {
        ModeGuardWidgetProvider.refreshFromSnapshot(appCtx, RingerModeController.currentSnapshot)

        if (!AppPrefs.isMonitorDesired(appCtx)) {
            AppPrefs.recordTrigger(appCtx, "Skipped: monitor off")
            return
        }
        if (!AppPrefs.hasAccess(appCtx)) {
            AppPrefs.recordTrigger(appCtx, "Skipped: trial/plan expired")
            return
        }
        if (AodModeOverlayActivity.isCurrentlyVisible) {
            ignoreNextScreenOff.set(false)
            AppPrefs.recordTrigger(appCtx, "Skipped: AOD already visible")
            return
        }

        val km = appCtx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (ignoreNextScreenOff.compareAndSet(true, false) && km.isKeyguardLocked) {
            return
        }

        val cooldownMs = RemoteConfigManager.getAodCooldownMs(appCtx)
        val now = SystemClock.elapsedRealtime()
        if (now - lastTriggerElapsedMs < cooldownMs) return
        if (!launchInFlight.compareAndSet(false, true)) return
        lastTriggerElapsedMs = now

        if (AppPrefs.isPocketModeEnabled(appCtx)) {
            PocketGuard.isCoveredAsync(appCtx) { covered ->
                if (covered) {
                    launchInFlight.set(false)
                    AppPrefs.recordTrigger(appCtx, "Skipped: pocket detected")
                } else {
                    scheduleAodLaunch(appCtx)
                }
            }
        } else {
            scheduleAodLaunch(appCtx)
        }
    }

    private fun scheduleAodLaunch(appCtx: Context) {
        pendingLaunchRunnable?.let { handler.removeCallbacks(it) }

        val delayMs = RemoteConfigManager.getAodLaunchDelayMs(appCtx).takeIf { it > 0L }
            ?: OEMProfileResolver.current().defaultAodLaunchDelayMs

        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as PowerManager
        val cpuLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ModeGuardAOD:HandoffCpu")
        cpuLock.setReferenceCounted(false)
        try {
            cpuLock.acquire(2_500L)
        } catch (e: Exception) {
            ObservabilityManager.recordNonFatal(appCtx, "wakelock_cpu", e)
        }

        val runnable = Runnable {
            try {
                val km = appCtx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
                if (pm.isInteractive && !km.isKeyguardLocked) {
                    AppPrefs.recordTrigger(appCtx, "Skipped: device unlocked")
                    return@Runnable
                }

                lastAodLaunchElapsedMs = SystemClock.elapsedRealtime()

                @Suppress("DEPRECATION")
                val screenLock = pm.newWakeLock(
                    PowerManager.SCREEN_DIM_WAKE_LOCK or
                        PowerManager.ACQUIRE_CAUSES_WAKEUP or
                        PowerManager.ON_AFTER_RELEASE,
                    "ModeGuardAOD:AodWake"
                )
                screenLock.setReferenceCounted(false)
                try {
                    screenLock.acquire(2_000L)
                } catch (e: Exception) {
                    ObservabilityManager.recordNonFatal(appCtx, "wakelock_screen", e)
                }

                val mode = RingerModeController.refreshSnapshot(appCtx, source = "aod_launch").mode
                val overlayIntent = Intent(appCtx, AodModeOverlayActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION or
                            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                    )
                }
                appCtx.startActivity(overlayIntent)
                AppPrefs.recordTrigger(appCtx, "Shown ($mode)")
            } catch (e: Exception) {
                AppPrefs.recordTrigger(appCtx, "Launch failed: ${e.javaClass.simpleName}")
                ObservabilityManager.recordNonFatal(appCtx, "aod_launch", e)
            } finally {
                launchInFlight.set(false)
                try {
                    if (cpuLock.isHeld) cpuLock.release()
                } catch (_: Exception) {
                }
            }
        }
        pendingLaunchRunnable = runnable
        handler.postDelayed(runnable, delayMs)
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        activeInstance = WeakReference(this)
        ObservabilityManager.setServiceRunning(this, true)
        createNotificationChannel()
        val initialSnapshot = RingerModeController.ensureInitialized(this)
        startForeground(NOTIFICATION_ID, buildNotification(initialSnapshot))

        // Screen events only; ringer/DND broadcasts are observed solely by RingerModeController.
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(this, systemReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        modeObserverJob = serviceScope.launch {
            RingerModeController.modeState.collect { snapshot ->
                updateNotification(snapshot)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val snapshot = RingerModeController.refreshSnapshot(this, source = "service_start")
        updateNotification(snapshot)
        ModeGuardWidgetProvider.refreshFromSnapshot(this, snapshot)
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        activeInstance = null
        launchInFlight.set(false)
        modeObserverJob?.cancel()
        modeObserverJob = null
        serviceScope.cancel()
        ObservabilityManager.setServiceRunning(this, false)
        pendingLaunchRunnable?.let { handler.removeCallbacks(it) }
        try {
            unregisterReceiver(systemReceiver)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun updateNotification(snapshot: ModeSnapshot = RingerModeController.currentSnapshot) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(snapshot))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "ModeGuard AOD Monitor",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the 10-second ringer mode AOD ready when screen turns off."
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(snapshot: ModeSnapshot): Notification {
        val mode = snapshot.mode
        val modeText = when (mode) {
            GuardMode.RING -> "RING"
            GuardMode.VIBRATE -> "VIBRATE"
            GuardMode.SILENT -> "SILENT"
            GuardMode.TOTAL_DND -> "TOTAL DND"
        }
        val vipSuffix = when {
            !AppPrefs.isVipEnabled(this) -> "VIP off"
            mode == GuardMode.TOTAL_DND && !AppPrefs.isVipBypassTotalSilent(this) -> "All muted"
            else -> "VIP active"
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("ModeGuard • $modeText")
            .setContentText("10s AOD active • $vipSuffix")
            .setSmallIcon(R.drawable.ic_shield)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "modeguard_aod_channel"
        private const val NOTIFICATION_ID = 1001
        private const val SELF_WAKE_WINDOW_MS = 2_000L

        @Volatile
        var isRunning = false

        private val ignoreNextScreenOff = AtomicBoolean(false)

        @Volatile
        var lastAodLaunchElapsedMs = 0L

        @Volatile
        private var activeInstance: WeakReference<ScreenMonitorService>? = null

        fun syncNotification(snapshot: ModeSnapshot = RingerModeController.currentSnapshot) {
            val instance = activeInstance?.get() ?: return
            if (!isRunning) return
            instance.handler.post {
                if (isRunning) {
                    try {
                        instance.updateNotification(snapshot)
                    } catch (_: Exception) {
                    }
                }
            }
        }

        fun markAodDismissedWhileLocked() {
            ignoreNextScreenOff.set(true)
        }
    }
}
