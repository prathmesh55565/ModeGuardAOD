package com.modeguard.aod

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

enum class GuardMode {
    RING,
    VIBRATE,
    SILENT,
    TOTAL_DND
}

object DndController {

    private val mainHandler = Handler(Looper.getMainLooper())

    fun hasDndAccess(context: Context): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return nm.isNotificationPolicyAccessGranted
    }

    /**
     * Reads the TRUE current system mode accurately across Pixel, Samsung, Xiaomi, OnePlus, Vivo, and Realme.
     * Clears any stale totalSilentDnd flag if the OS reports INTERRUPTION_FILTER_ALL.
     */
    fun getCurrentMode(context: Context): GuardMode {
        val appCtx = context.applicationContext
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val filter = nm.currentInterruptionFilter

        // Save user's non-zero ring volume whenever phone is in normal ringing mode.
        try {
            if (am.ringerMode == AudioManager.RINGER_MODE_NORMAL) {
                val vol = am.getStreamVolume(AudioManager.STREAM_RING)
                if (vol > 0) {
                    ModeGuardPrefs.setSavedRingVolume(appCtx, vol)
                }
            }
        } catch (_: SecurityException) {
        }

        // If user turned DND off from Quick Settings, clear our stored flag.
        if (filter == NotificationManager.INTERRUPTION_FILTER_ALL &&
            ModeGuardPrefs.isTotalSilentDnd(appCtx) &&
            ModeGuardPrefs.getSavedPreviousFilter(appCtx) == ModeGuardPrefs.NO_SAVED_FILTER
        ) {
            ModeGuardPrefs.setTotalSilentDnd(appCtx, false)
        }

        // True Total Silent DND check.
        if (filter == NotificationManager.INTERRUPTION_FILTER_NONE) {
            return GuardMode.TOTAL_DND
        }

        // Some OEMs clamp INTERRUPTION_FILTER_NONE to INTERRUPTION_FILTER_ALARMS; honor our flag only for ALARMS.
        if (filter == NotificationManager.INTERRUPTION_FILTER_ALARMS &&
            ModeGuardPrefs.isTotalSilentDnd(appCtx)
        ) {
            return GuardMode.TOTAL_DND
        }

        // If a VIP call temporarily lifted Total Silent DND, report TOTAL_DND so the UI stays consistent.
        if (ModeGuardPrefs.getSavedPreviousFilter(appCtx) == NotificationManager.INTERRUPTION_FILTER_NONE) {
            return GuardMode.TOTAL_DND
        }

        return when (am.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> GuardMode.SILENT
            AudioManager.RINGER_MODE_VIBRATE -> GuardMode.VIBRATE
            else -> GuardMode.RING
        }
    }

    fun isQuietOrDnd(context: Context): Boolean = getCurrentMode(context) != GuardMode.RING

    /**
     * Switches the system mode reliably, handling Android/OEM async races where
     * setInterruptionFilter() overrides ringerMode 50-200ms later.
     */
    fun setMode(context: Context, mode: GuardMode): Boolean {
        val appCtx = context.applicationContext
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val dndGranted = nm.isNotificationPolicyAccessGranted

        // Cancel any temporarily-saved VIP override filter when the user explicitly picks a mode.
        ModeGuardPrefs.setSavedPreviousFilter(appCtx, ModeGuardPrefs.NO_SAVED_FILTER)

        return try {
            // Remember non-zero ring volume before leaving RING mode.
            if (am.ringerMode == AudioManager.RINGER_MODE_NORMAL) {
                val vol = am.getStreamVolume(AudioManager.STREAM_RING)
                if (vol > 0) {
                    ModeGuardPrefs.setSavedRingVolume(appCtx, vol)
                }
            }

            when (mode) {
                GuardMode.TOTAL_DND -> {
                    if (!dndGranted) return false
                    ModeGuardPrefs.setTotalSilentDnd(appCtx, true)
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)
                }

                GuardMode.SILENT -> {
                    if (!dndGranted) return false
                    ModeGuardPrefs.setTotalSilentDnd(appCtx, false)
                    val wasFiltered = nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
                    if (wasFiltered) {
                        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    }
                    am.ringerMode = AudioManager.RINGER_MODE_SILENT
                    if (wasFiltered) {
                        // Re-apply after the OS finishes clearing DND asynchronously.
                        reapplyRingerMode(appCtx, AudioManager.RINGER_MODE_SILENT, 140L)
                        reapplyRingerMode(appCtx, AudioManager.RINGER_MODE_SILENT, 320L)
                    }
                }

                GuardMode.VIBRATE -> {
                    ModeGuardPrefs.setTotalSilentDnd(appCtx, false)
                    val wasFiltered = dndGranted &&
                        nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
                    if (wasFiltered) {
                        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    }
                    am.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                    if (wasFiltered) {
                        reapplyRingerMode(appCtx, AudioManager.RINGER_MODE_VIBRATE, 140L)
                        reapplyRingerMode(appCtx, AudioManager.RINGER_MODE_VIBRATE, 320L)
                    }
                }

                GuardMode.RING -> {
                    ModeGuardPrefs.setTotalSilentDnd(appCtx, false)
                    val wasFiltered = dndGranted &&
                        nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
                    if (wasFiltered) {
                        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    }
                    am.ringerMode = AudioManager.RINGER_MODE_NORMAL
                    ensureNonZeroRingVolume(appCtx, am)
                    if (wasFiltered) {
                        reapplyRingerMode(appCtx, AudioManager.RINGER_MODE_NORMAL, 140L, ensureRingVol = true)
                        reapplyRingerMode(appCtx, AudioManager.RINGER_MODE_NORMAL, 320L, ensureRingVol = true)
                    }
                }
            }

            // Show the requested mode immediately on widget, then verify true OS state.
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
                if (am.ringerMode != ringerMode) {
                    am.ringerMode = ringerMode
                }
                if (ensureRingVol) {
                    ensureNonZeroRingVolume(appCtx, am)
                }
            } catch (_: SecurityException) {
            }
        }, delayMs)
    }

    private fun ensureNonZeroRingVolume(appCtx: Context, am: AudioManager) {
        try {
            val current = am.getStreamVolume(AudioManager.STREAM_RING)
            if (current == 0) {
                val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_RING)
                val saved = ModeGuardPrefs.getSavedRingVolume(appCtx)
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
