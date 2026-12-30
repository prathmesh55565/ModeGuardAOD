package com.modeguard.aod.core

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.widget.ModeGuardWidgetProvider

enum class GuardMode {
    RING,
    VIBRATE,
    SILENT,
    TOTAL_DND
}

object DndController {

    private val mainHandler = Handler(Looper.getMainLooper())

    fun getCurrentMode(context: Context): GuardMode {
        val appCtx = context.applicationContext
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val filter = nm.currentInterruptionFilter

        try {
            if (am.ringerMode == AudioManager.RINGER_MODE_NORMAL) {
                val vol = am.getStreamVolume(AudioManager.STREAM_RING)
                if (vol > 0) AppPrefs.setSavedRingVolume(appCtx, vol)
            }
        } catch (_: SecurityException) {
        }

        if (filter == NotificationManager.INTERRUPTION_FILTER_ALL &&
            AppPrefs.isTotalSilentDnd(appCtx) &&
            AppPrefs.getSavedPreviousFilter(appCtx) == AppPrefs.NO_SAVED_FILTER
        ) {
            AppPrefs.setTotalSilentDnd(appCtx, false)
        }

        if (filter == NotificationManager.INTERRUPTION_FILTER_NONE) {
            return GuardMode.TOTAL_DND
        }
        if (filter == NotificationManager.INTERRUPTION_FILTER_ALARMS &&
            AppPrefs.isTotalSilentDnd(appCtx)
        ) {
            return GuardMode.TOTAL_DND
        }
        if (AppPrefs.getSavedPreviousFilter(appCtx) == NotificationManager.INTERRUPTION_FILTER_NONE) {
            return GuardMode.TOTAL_DND
        }

        return when (am.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> GuardMode.SILENT
            AudioManager.RINGER_MODE_VIBRATE -> GuardMode.VIBRATE
            else -> GuardMode.RING
        }
    }

    fun isQuietOrDnd(context: Context): Boolean = getCurrentMode(context) != GuardMode.RING

    fun setMode(context: Context, mode: GuardMode): Boolean {
        val appCtx = context.applicationContext
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val dndGranted = nm.isNotificationPolicyAccessGranted

        AppPrefs.setSavedPreviousFilter(appCtx, AppPrefs.NO_SAVED_FILTER)

        return try {
            if (am.ringerMode == AudioManager.RINGER_MODE_NORMAL) {
                val vol = am.getStreamVolume(AudioManager.STREAM_RING)
                if (vol > 0) AppPrefs.setSavedRingVolume(appCtx, vol)
            }

            when (mode) {
                GuardMode.TOTAL_DND -> {
                    if (!dndGranted) return false
                    AppPrefs.setTotalSilentDnd(appCtx, true)
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)
                }

                GuardMode.SILENT -> {
                    if (!dndGranted) return false
                    AppPrefs.setTotalSilentDnd(appCtx, false)
                    val wasFiltered = nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
                    if (wasFiltered) nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    am.ringerMode = AudioManager.RINGER_MODE_SILENT
                    if (wasFiltered) {
                        reapplyRingerMode(appCtx, AudioManager.RINGER_MODE_SILENT, 140L)
                        reapplyRingerMode(appCtx, AudioManager.RINGER_MODE_SILENT, 320L)
                    }
                }

                GuardMode.VIBRATE -> {
                    AppPrefs.setTotalSilentDnd(appCtx, false)
                    val wasFiltered = dndGranted &&
                        nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
                    if (wasFiltered) nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    am.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                    if (wasFiltered) {
                        reapplyRingerMode(appCtx, AudioManager.RINGER_MODE_VIBRATE, 140L)
                        reapplyRingerMode(appCtx, AudioManager.RINGER_MODE_VIBRATE, 320L)
                    }
                }

                GuardMode.RING -> {
                    AppPrefs.setTotalSilentDnd(appCtx, false)
                    val wasFiltered = dndGranted &&
                        nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
                    if (wasFiltered) nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    am.ringerMode = AudioManager.RINGER_MODE_NORMAL
                    ensureNonZeroRingVolume(appCtx, am)
                    if (wasFiltered) {
                        reapplyRingerMode(appCtx, AudioManager.RINGER_MODE_NORMAL, 140L, ensureRingVol = true)
                        reapplyRingerMode(appCtx, AudioManager.RINGER_MODE_NORMAL, 320L, ensureRingVol = true)
                    }
                }
            }

            ModeGuardWidgetProvider.refreshAll(appCtx, overrideMode = mode)
            ModeGuardWidgetProvider.refreshAllDelayed(appCtx)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun reapplyRingerMode(
        appCtx: Context,
        ringerMode: Int,
        delayMs: Long,
        ensureRingVol: Boolean = false
    ) {
        mainHandler.postDelayed({
            try {
                val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                if (am.ringerMode != ringerMode) am.ringerMode = ringerMode
                if (ensureRingVol) ensureNonZeroRingVolume(appCtx, am)
            } catch (_: SecurityException) {
            }
        }, delayMs)
    }

    private fun ensureNonZeroRingVolume(appCtx: Context, am: AudioManager) {
        try {
            if (am.getStreamVolume(AudioManager.STREAM_RING) == 0) {
                val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_RING)
                val saved = AppPrefs.getSavedRingVolume(appCtx)
                val target = when {
                    saved > 0 -> saved.coerceAtMost(maxVol)
                    maxVol > 0 -> (maxVol * 0.6).toInt().coerceAtLeast(1)
                    else -> 1
                }
                am.setStreamVolume(AudioManager.STREAM_RING, target, 0)
            }
        } catch (_: SecurityException) {
        }
    }
}
