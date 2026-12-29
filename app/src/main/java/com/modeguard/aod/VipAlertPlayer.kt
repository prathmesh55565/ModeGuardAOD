package com.modeguard.aod

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat

object VipAlertPlayer {
    const val ACTION_STOP_VIP_ALERT = "com.modeguard.aod.ACTION_STOP_VIP_ALERT"
    private const val CHANNEL_ID = "modeguard_vip_alert_channel"
    private const val NOTIFICATION_ID = 2002

    private var mediaPlayer: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private val handler = Handler(Looper.getMainLooper())
    private var autoStopRunnable: Runnable? = null

    fun startAlert(
        context: Context,
        callerLabel: String,
        isTest: Boolean = false,
        maxDurationMs: Long = 35_000L
    ) {
        val appCtx = context.applicationContext
        stop(appCtx)

        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

        // If Total Silent DND was active and we are allowed to bypass it for VIPs,
        // temporarily lift the filter so the alarm sound can play, then restore on stop().
        if (!isTest &&
            nm.isNotificationPolicyAccessGranted &&
            nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE
        ) {
            ModeGuardPrefs.setSavedPreviousFilter(appCtx, NotificationManager.INTERRUPTION_FILTER_NONE)
            try {
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            } catch (_: SecurityException) {
            }
        }

        // Ensure alarm volume isn't zero when alerting for a VIP call (if we have permission).
        try {
            val maxAlarm = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val currentAlarm = am.getStreamVolume(AudioManager.STREAM_ALARM)
            if (currentAlarm < (maxAlarm / 2)) {
                am.setStreamVolume(AudioManager.STREAM_ALARM, (maxAlarm * 0.75).toInt().coerceAtLeast(1), 0)
            }
        } catch (_: SecurityException) {
        }

        val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)

        try {
            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(appCtx, soundUri)
                isLooping = true
                prepare()
                start()
            }
        } catch (_: Exception) {
            mediaPlayer?.release()
            mediaPlayer = null
        }

        try {
            vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = appCtx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                appCtx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            val pattern = longArrayOf(0, 600, 350, 600, 500)
            vibrator?.vibrate(VibrationEffect.createWaveform(pattern, 0))
        } catch (_: Exception) {
        }

        showStopNotification(appCtx, callerLabel, isTest)

        val runnable = Runnable { stop(appCtx) }
        autoStopRunnable = runnable
        handler.postDelayed(runnable, maxDurationMs)
    }

    fun stop(context: Context) {
        val appCtx = context.applicationContext
        autoStopRunnable?.let { handler.removeCallbacks(it) }
        autoStopRunnable = null

        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null

        try {
            vibrator?.cancel()
        } catch (_: Exception) {
        }
        vibrator = null

        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(NOTIFICATION_ID)

        // Restore Total Silent DND if we temporarily lifted it for a VIP call.
        val prevFilter = ModeGuardPrefs.getSavedPreviousFilter(appCtx)
        if (prevFilter != ModeGuardPrefs.NO_SAVED_FILTER && nm.isNotificationPolicyAccessGranted) {
            try {
                nm.setInterruptionFilter(prevFilter)
            } catch (_: SecurityException) {
            }
            ModeGuardPrefs.setSavedPreviousFilter(appCtx, ModeGuardPrefs.NO_SAVED_FILTER)
            ModeGuardWidgetProvider.refreshAll(appCtx)
        }
    }

    private fun showStopNotification(context: Context, callerLabel: String, isTest: Boolean) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "VIP Call Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Alerts when a VIP contact or repeat caller breaks through Silent/DND."
                setSound(null, null)
            }
            nm.createNotificationChannel(channel)
        }

        val stopIntent = Intent(context, CallMonitorReceiver::class.java).apply {
            action = ACTION_STOP_VIP_ALERT
        }
        val stopPendingIntent = PendingIntent.getBroadcast(
            context,
            401,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openIntent = Intent(context, MainActivity::class.java)
        val openPendingIntent = PendingIntent.getActivity(
            context,
            402,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (isTest) "VIP Alarm Test" else "VIP Call Breakthrough"
        val body = if (isTest) "Playing alarm audio override" else "$callerLabel is calling"

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vip)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(openPendingIntent)
            .addAction(0, "Stop Alert", stopPendingIntent)
            .setOngoing(true)
            .build()

        try {
            nm.notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
        }
    }
}
