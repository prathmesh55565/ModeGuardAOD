package com.modeguard.aod.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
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
import com.modeguard.aod.R
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.service.VipAlertStopReceiver
import com.modeguard.aod.ui.MainActivity

object VipAlertPlayer {
    const val ACTION_STOP_VIP_ALERT = "com.modeguard.aod.ACTION_STOP_VIP_ALERT"
    private const val CHANNEL_ID = "modeguard_vip_alert_channel"
    private const val NOTIFICATION_ID = 2002

    private var mediaPlayer: MediaPlayer? = null
    private var fallbackRingtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    @Volatile
    private var isPlaying = false
    private val handler = Handler(Looper.getMainLooper())
    private var autoStopRunnable: Runnable? = null

    /**
     * Returns the loud target alarm volume (full maxAlarm) whenever the current volume is below max,
     * or null if no adjustment is needed or maxAlarm is invalid.
     */
    internal fun computeTargetAlarmVolume(currentAlarm: Int, maxAlarm: Int): Int? {
        if (maxAlarm <= 0) return null
        return if (currentAlarm < maxAlarm) maxAlarm else null
    }

    private fun ensureLoudAlarmVolume(appCtx: Context, am: AudioManager) {
        try {
            if (am.isStreamMute(AudioManager.STREAM_ALARM)) {
                am.adjustStreamVolume(AudioManager.STREAM_ALARM, AudioManager.ADJUST_UNMUTE, 0)
            }
            val maxAlarm = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val currentAlarm = am.getStreamVolume(AudioManager.STREAM_ALARM)
            val targetAlarm = computeTargetAlarmVolume(currentAlarm, maxAlarm)
            if (targetAlarm != null) {
                if (AppPrefs.getSavedAlarmVolume(appCtx) == AppPrefs.NO_SAVED_VOLUME) {
                    AppPrefs.setSavedAlarmVolume(appCtx, currentAlarm)
                }
                am.setStreamVolume(AudioManager.STREAM_ALARM, targetAlarm, 0)
                val actualAlarm = am.getStreamVolume(AudioManager.STREAM_ALARM)
                ObservabilityManager.breadcrumb(
                    appCtx,
                    "vip_audio",
                    "Boosted alarm volume prev=$currentAlarm target=$targetAlarm actual=$actualAlarm max=$maxAlarm"
                )
            }
        } catch (e: SecurityException) {
            ObservabilityManager.recordNonFatal(appCtx, "vip_audio_vol", e)
        }
    }

    fun startAlert(
        context: Context,
        callerLabel: String,
        incomingNumber: String? = null,
        isTest: Boolean = false,
        maxDurationMs: Long = 35_000L
    ) {
        val appCtx = context.applicationContext
        if (!isTest && isPlaying) return
        stop(appCtx)

        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

        ensureLoudAlarmVolume(appCtx, am)

        if (!isTest) {
            RingerModeController.liftTotalDndForVip(appCtx, source = "vip_alert") {
                if (isPlaying) {
                    ensureLoudAlarmVolume(appCtx, am)
                }
            }
        }

        val ringtoneUri = resolveOriginalRingtoneUri(appCtx, incomingNumber)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        try {
            val focusReq = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(audioAttributes)
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener { /* Keep playing VIP breakthrough alert regardless of transient focus */ }
                .build()
            am.requestAudioFocus(focusReq)
            audioFocusRequest = focusReq
        } catch (_: Exception) {
        }

        var started = false
        if (ringtoneUri != null) {
            try {
                mediaPlayer = MediaPlayer().apply {
                    setAudioAttributes(audioAttributes)
                    setVolume(1.0f, 1.0f)
                    setDataSource(appCtx, ringtoneUri)
                    isLooping = true
                    setOnErrorListener { mp, _, _ ->
                        try { mp.release() } catch (_: Exception) {}
                        if (mediaPlayer === mp) mediaPlayer = null
                        true
                    }
                    prepare()
                    setVolume(1.0f, 1.0f)
                    start()
                }
                started = true
            } catch (_: Exception) {
                try { mediaPlayer?.release() } catch (_: Exception) {}
                mediaPlayer = null
            }
        }

        if (!started) {
            val candidates = listOfNotNull(
                ringtoneUri,
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ).distinct()
            for (candidate in candidates) {
                try {
                    val rt = RingtoneManager.getRingtone(appCtx, candidate)
                    if (rt != null) {
                        rt.audioAttributes = audioAttributes
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            rt.isLooping = true
                            rt.volume = 1.0f
                        }
                        rt.play()
                        fallbackRingtone = rt
                        started = true
                        break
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
            vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 350, 600, 500), 0))
        } catch (_: Exception) {
        }

        showStopNotification(appCtx, callerLabel, isTest)
        val runnable = Runnable { stop(appCtx) }
        autoStopRunnable = runnable
        handler.postDelayed(runnable, maxDurationMs)
    }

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
                    null, null, null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val custom = cursor.getString(0)
                        if (!custom.isNullOrBlank()) return Uri.parse(custom)
                    }
                }
            } catch (_: Exception) {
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

        try { mediaPlayer?.stop() } catch (_: Exception) {}
        try { mediaPlayer?.release() } catch (_: Exception) {}
        mediaPlayer = null

        try { fallbackRingtone?.stop() } catch (_: Exception) {}
        fallbackRingtone = null

        audioFocusRequest?.let { req ->
            try {
                val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.abandonAudioFocusRequest(req)
            } catch (_: Exception) {
            }
        }
        audioFocusRequest = null

        try { vibrator?.cancel() } catch (_: Exception) {}
        vibrator = null

        val savedAlarmVol = AppPrefs.getSavedAlarmVolume(appCtx)
        if (savedAlarmVol != AppPrefs.NO_SAVED_VOLUME) {
            try {
                val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.setStreamVolume(AudioManager.STREAM_ALARM, savedAlarmVol, 0)
            } catch (_: SecurityException) {
            }
            AppPrefs.setSavedAlarmVolume(appCtx, AppPrefs.NO_SAVED_VOLUME)
        }

        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(NOTIFICATION_ID)

        RingerModeController.restoreDndAfterVip(appCtx, source = "vip_alert_stop")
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

        val stopPending = PendingIntent.getBroadcast(
            context,
            401,
            Intent(context, VipAlertStopReceiver::class.java).apply { action = ACTION_STOP_VIP_ALERT },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openPending = PendingIntent.getActivity(
            context,
            402,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vip)
            .setContentTitle(if (isTest) "VIP Ringtone Test" else "VIP Call Breakthrough")
            .setContentText(if (isTest) "Playing your original phone ringtone" else "$callerLabel is calling")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(openPending)
            .addAction(0, "Stop Alert", stopPending)
            .setOngoing(true)
            .build()

        try { nm.notify(NOTIFICATION_ID, notification) } catch (_: SecurityException) {}
    }
}
