package com.modeguard.aod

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
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class ScreenMonitorService : Service() {

    private val handler = Handler(LooperProvider.mainLooper)
    private var lastTriggerElapsedMs = 0L
    private var pendingLaunchRunnable: Runnable? = null

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    ModeGuardWidgetProvider.refreshAll(context)
                    if (!ModeGuardPrefs.isAodEnabled(context)) return
                    if (!ModeGuardPrefs.hasAccess(context)) return

                    val now = SystemClock.elapsedRealtime()
                    val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager

                    // If user pressed power button while our AOD overlay was already showing,
                    // let it close cleanly to pure black instead of immediately re-opening.
                    if (AodModeOverlayActivity.isCurrentlyVisible) {
                        ignoreNextScreenOff = false
                        return
                    }

                    // If our 10s AOD just auto-dismissed (or was tapped off) and the OS is now
                    // completing that single natural screen sleep while locked, skip once to avoid a loop.
                    if (ignoreNextScreenOff && km.isKeyguardLocked) {
                        ignoreNextScreenOff = false
                        return
                    }
                    ignoreNextScreenOff = false

                    // Short debounce only (500ms) for hardware bounce — never block rapid continuous testing.
                    if (now - lastTriggerElapsedMs < DEBOUNCE_MS) return
                    lastTriggerElapsedMs = now

                    scheduleAodLaunch(context.applicationContext)
                }

                Intent.ACTION_SCREEN_ON -> {
                    val now = SystemClock.elapsedRealtime()
                    // Distinguish our own WakeLock screen-on from a real user wake.
                    if (now - lastAodLaunchElapsedMs > SELF_WAKE_WINDOW_MS) {
                        ignoreNextScreenOff = false
                        lastTriggerElapsedMs = 0L
                    }
                    updateNotification()
                    ModeGuardWidgetProvider.refreshAll(context)
                    ModeGuardWidgetProvider.refreshAllDelayed(context)
                }

                Intent.ACTION_USER_PRESENT -> {
                    // User unlocked the phone — guaranteed fresh state for next lock.
                    ignoreNextScreenOff = false
                    lastTriggerElapsedMs = 0L
                    updateNotification()
                    ModeGuardWidgetProvider.refreshAll(context)
                    ModeGuardWidgetProvider.refreshAllDelayed(context)
                }

                AudioManager.RINGER_MODE_CHANGED_ACTION,
                NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> {
                    updateNotification()
                    ModeGuardWidgetProvider.refreshAll(context)
                    ModeGuardWidgetProvider.refreshAllDelayed(context)
                }
            }
        }
    }

    private fun scheduleAodLaunch(appCtx: Context) {
        pendingLaunchRunnable?.let { handler.removeCallbacks(it) }

        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as PowerManager
        // Hold a brief partial wake lock so the CPU does not suspend during the short handoff.
        val cpuLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ModeGuardAOD:HandoffCpu")
        cpuLock.setReferenceCounted(false)
        try {
            cpuLock.acquire(2_500L)
        } catch (_: Exception) {
        }

        val runnable = Runnable {
            try {
                // Abort if the user already woke and unlocked the phone within the 120ms delay.
                val km = appCtx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
                if (pm.isInteractive && !km.isKeyguardLocked) {
                    return@Runnable
                }

                lastAodLaunchElapsedMs = SystemClock.elapsedRealtime()

                // Briefly wake the display so OEM lockscreens reliably show the 10s AOD every time.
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
                } catch (_: Exception) {
                }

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
            } catch (_: Exception) {
            } finally {
                try {
                    if (cpuLock.isHeld) cpuLock.release()
                } catch (_: Exception) {
                }
            }
        }
        pendingLaunchRunnable = runnable
        handler.postDelayed(runnable, LAUNCH_DELAY_MS)
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        ModeGuardPrefs.setMonitorRunning(this, true)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
        }
        ContextCompat.registerReceiver(
            this,
            screenOffReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        updateNotification()
        ModeGuardWidgetProvider.refreshAll(this)
        return START_STICKY
    }

    override fun onDestroy() {
        pendingLaunchRunnable?.let { handler.removeCallbacks(it) }
        ModeGuardPrefs.setMonitorRunning(this, false)
        try {
            unregisterReceiver(screenOffReceiver)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun updateNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "ModeGuard AOD Monitor",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Monitors screen-off events to show the 10-second ringer mode AOD."
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val mode = DndController.getCurrentMode(this)
        val modeText = when (mode) {
            GuardMode.RING -> "RING"
            GuardMode.VIBRATE -> "VIBRATE"
            GuardMode.SILENT -> "SILENT"
            GuardMode.TOTAL_DND -> "TOTAL SILENT DND"
        }
        val vipSuffix = when {
            !ModeGuardPrefs.isVipEnabled(this) -> "VIP off"
            mode == GuardMode.TOTAL_DND && !ModeGuardPrefs.isVipBypassTotalSilent(this) -> "All muted"
            else -> "VIP active"
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("ModeGuard AOD • $modeText")
            .setContentText("10s AOD ready • $vipSuffix")
            .setSmallIcon(R.drawable.ic_shield)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    private object LooperProvider {
        val mainLooper get() = android.os.Looper.getMainLooper()
    }

    companion object {
        private const val CHANNEL_ID = "modeguard_aod_channel"
        private const val NOTIFICATION_ID = 1001
        private const val DEBOUNCE_MS = 500L
        private const val LAUNCH_DELAY_MS = 120L
        private const val SELF_WAKE_WINDOW_MS = 2_000L

        @Volatile
        var ignoreNextScreenOff = false

        @Volatile
        var lastAodLaunchElapsedMs = 0L

        fun markAodDismissedWhileLocked() {
            ignoreNextScreenOff = true
        }
    }
}
