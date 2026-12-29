package com.modeguard.aod

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.ContactsContract
import androidx.core.app.NotificationCompat

object VipAlertPlayer {
    const val ACTION_STOP_VIP_ALERT = "com.modeguard.aod.ACTION_STOP_VIP_ALERT"
    private const val CHANNEL_ID = "modeguard_vip_alert_channel"
    private const val NOTIFICATION_ID = 2002

    private var mediaPlayer: MediaPlayer? = null
    private var fallbackRingtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private var isPlaying = false
    private val handler = Handler(Looper.getMainLooper())
    private var autoStopRunnable: Runnable? = null

    fun startAlert(
        context: Context,
        callerLabel: String,
        incomingNumber: String? = null,
        isTest: Boolean = false,
        maxDurationMs: Long = 35_000L
    ) {
        val appCtx = context.applicationContext
        // Avoid restarting/stuttering if an alert for the same call is already ringing.
        if (!isTest && isPlaying) return
        stop(appCtx)

        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

        // If Total Silent DND was active and VIP bypass is allowed,
        // temporarily lift the filter so the ringtone audio can play, then restore on stop().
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

        // Preserve user's alarm volume; only raise it temporarily if alarm volume is 0.
        try {
            val maxAlarm = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val currentAlarm = am.getStreamVolume(AudioManager.STREAM_ALARM)
            if (currentAlarm == 0 && maxAlarm > 0) {
                ModeGuardPrefs.setSavedAlarmVolume(appCtx, currentAlarm)
                am.setStreamVolume(
                    AudioManager.STREAM_ALARM,
                    (maxAlarm * 0.75).toInt().coerceAtLeast(1),
                    0
                )
            }
        } catch (_: SecurityException) {
        }

        val ringtoneUri = resolveOriginalRingtoneUri(appCtx, incomingNumber)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        var started = false

        // Primary: MediaPlayer using the phone's exact original ringtone URI on USAGE_ALARM.
        if (ringtoneUri != null) {
            try {
                mediaPlayer = MediaPlayer().apply {
                    setAudioAttributes(audioAttributes)
                    setDataSource(appCtx, ringtoneUri)
                    isLooping = true
                    setOnErrorListener { mp, _, _ ->
                        try {
                            mp.release()
                        } catch (_: Exception) {
                        }
                        if (mediaPlayer === mp) mediaPlayer = null
                        true
                    }
                    prepare()
                    start()
                }
                started = true
            } catch (_: Exception) {
                try {
                    mediaPlayer?.release()
                } catch (_: Exception) {
                }
                mediaPlayer = null
            }
        }

        // Fallback: Ringtone API (handles protected OEM/custom ringtone URIs).
        if (!started) {
            val fallbackUri = ringtoneUri
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            if (fallbackUri != null) {
                try {
                    val rt = RingtoneManager.getRingtone(appCtx, fallbackUri)
                    if (rt != null) {
                        rt.audioAttributes = audioAttributes
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            rt.isLooping = true
                        }
                        rt.play()
                        fallbackRingtone = rt
                        started = true
                    }
                } catch (_: Exception) {
                    fallbackRingtone = null
                }
            }
        }

        isPlaying = started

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

    /**
     * Resolves the phone's exact original ringtone:
     * 1. Contact-specific custom ringtone (if available and readable).
     * 2. Actual system default phone ringtone (TYPE_RINGTONE).
     * 3. Default TYPE_RINGTONE URI.
     * 4. TYPE_ALARM only as last resort if the phone has no ringtone URI at all.
     */
    private fun resolveOriginalRingtoneUri(context: Context, incomingNumber: String?): Uri? {
        if (!incomingNumber.isNullOrBlank()) {
            try {
                val lookupUri = Uri.withAppendedPath(
                    ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                    Uri.encode(incomingNumber)
                )
                context.contentResolver.query(
                    lookupUri,
                    arrayOf(ContactsContract.PhoneLookup.CUSTOM_RINGTONE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val custom = cursor.getString(0)
                        if (!custom.isNullOrBlank()) {
                            return Uri.parse(custom)
                        }
                    }
                }
            } catch (_: Exception) {
                // Contact lookup permission may not be granted; fall back to default ringtone.
            }
        }

        return try {
            RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        } catch (_: Exception) {
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        }
    }

    fun stop(context: Context) {
        val appCtx = context.applicationContext
        autoStopRunnable?.let { handler.removeCallbacks(it) }
        autoStopRunnable = null
        isPlaying = false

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
            fallbackRingtone?.stop()
        } catch (_: Exception) {
        }
        fallbackRingtone = null

        try {
            vibrator?.cancel()
        } catch (_: Exception) {
        }
        vibrator = null

        // Restore alarm volume if we temporarily raised it from 0.
        val savedAlarmVol = ModeGuardPrefs.getSavedAlarmVolume(appCtx)
        if (savedAlarmVol != ModeGuardPrefs.NO_SAVED_VOLUME) {
            try {
                val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.setStreamVolume(AudioManager.STREAM_ALARM, savedAlarmVol, 0)
            } catch (_: SecurityException) {
            }
            ModeGuardPrefs.setSavedAlarmVolume(appCtx, ModeGuardPrefs.NO_SAVED_VOLUME)
        }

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
            ModeGuardWidgetProvider.refreshAllDelayed(appCtx)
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

        val title = if (isTest) "VIP Ringtone Test" else "VIP Call Breakthrough"
        val body = if (isTest) "Playing your original phone ringtone" else "$callerLabel is calling"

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
