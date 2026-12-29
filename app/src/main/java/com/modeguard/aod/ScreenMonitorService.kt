package com.modeguard.aod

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
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class ScreenMonitorService : Service() {

    private var lastTriggerElapsedMs = 0L
    private val cooldownMs = 12_000L

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    ModeGuardWidgetProvider.refreshAll(context)
                    if (!ModeGuardPrefs.isAodEnabled(context)) return
                    if (!ModeGuardPrefs.hasAccess(context)) return

                    val now = SystemClock.elapsedRealtime()
                    if (now - lastTriggerElapsedMs < cooldownMs) return
                    lastTriggerElapsedMs = now

                    val overlayIntent = Intent(context, AodModeOverlayActivity::class.java).apply {
                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                Intent.FLAG_ACTIVITY_NO_ANIMATION
                        )
                    }
                    try {
                        context.startActivity(overlayIntent)
                    } catch (_: Exception) {
                    }
                }

                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_USER_PRESENT,
                AudioManager.RINGER_MODE_CHANGED_ACTION,
                NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> {
                    updateNotification()
                    ModeGuardWidgetProvider.refreshAll(context)
                    ModeGuardWidgetProvider.refreshAllDelayed(context)
                }
            }
        }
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

    companion object {
        private const val CHANNEL_ID = "modeguard_aod_channel"
        private const val NOTIFICATION_ID = 1001
    }
}
