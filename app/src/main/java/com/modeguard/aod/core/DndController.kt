package com.modeguard.aod.core

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.widget.ModeGuardWidgetProvider
import java.util.concurrent.atomic.AtomicInteger

enum class GuardMode {
    RING,
    VIBRATE,
    SILENT,
    TOTAL_DND
}

object DndController {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val switchToken = AtomicInteger(0)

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

    /**
     * Legacy synchronous wrapper used by MainActivity/fragments.
     * Cancels any stale pending switch and verifies the real OS state.
     */
    fun setMode(context: Context, mode: GuardMode): Boolean {
        return setModeVerified(context, mode, onSettled = null)
    }

    /**
     * Reliable mode switcher that:
     * 1. Cancels stale delayed callbacks from rapid taps (using an atomic generation token).
     * 2. Sequences clearing DND filter -> waiting briefly -> applying ringerMode + stream volume.
     * 3. Retries once if an OEM ROM drops or reverts the async binder write.
     * 4. Reports the TRUE verified system mode via [onSettled] so the widget never lies.
     */
    fun setModeVerified(
        context: Context,
        mode: GuardMode,
        onSettled: ((actualMode: GuardMode, matched: Boolean) -> Unit)? = null
    ): Boolean {
        val appCtx = context.applicationContext
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val dndGranted = nm.isNotificationPolicyAccessGranted

        // Changing into or out of SILENT / TOTAL_DND requires DND policy access on Android 7+.
        val currentFilter = nm.currentInterruptionFilter
        val currentlyInDnd = currentFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        val currentlySilent = am.ringerMode == AudioManager.RINGER_MODE_SILENT
        val needsDndPolicy = mode == GuardMode.TOTAL_DND ||
            mode == GuardMode.SILENT ||
            currentlyInDnd ||
            currentlySilent

        if (needsDndPolicy && !dndGranted) {
            ObservabilityManager.breadcrumb(appCtx, "mode_switch", "Blocked $mode: missing DND access")
            return false
        }

        // Invalidate any earlier queued retries from a previous tap.
        val token = switchToken.incrementAndGet()
        mainHandler.removeCallbacksAndMessages(null)
        AppPrefs.setSavedPreviousFilter(appCtx, AppPrefs.NO_SAVED_FILTER)

        return try {
            if (am.ringerMode == AudioManager.RINGER_MODE_NORMAL) {
                val vol = am.getStreamVolume(AudioManager.STREAM_RING)
                if (vol > 0) AppPrefs.setSavedRingVolume(appCtx, vol)
            }

            if (mode == GuardMode.TOTAL_DND) {
                AppPrefs.setTotalSilentDnd(appCtx, true)
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)
            } else {
                AppPrefs.setTotalSilentDnd(appCtx, false)
                if (currentlyInDnd) {
                    // Step 1: Lift Zen/DND filter first, let ZenModeHelper finish before setting ringerMode.
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    applyRingerModeRaw(appCtx, am, mode)
                    mainHandler.postDelayed({
                        if (switchToken.get() != token) return@postDelayed
                        applyRingerModeRaw(appCtx, am, mode)
                    }, 120L)
                } else {
                    applyRingerModeRaw(appCtx, am, mode)
                }
            }

            // Verification pass #1 (280ms): retry once if OS still reports a different mode.
            mainHandler.postDelayed({
                if (switchToken.get() != token) return@postDelayed
                val actual = getCurrentMode(appCtx)
                if (actual != mode) {
                    retryApply(appCtx, nm, am, mode)
                }
                ModeGuardWidgetProvider.refreshAll(appCtx)
            }, 280L)

            // Verification pass #2 (680ms): final truth check — never leave widget out of sync.
            mainHandler.postDelayed({
                if (switchToken.get() != token) return@postDelayed
                var actual = getCurrentMode(appCtx)
                if (mode == GuardMode.TOTAL_DND && actual != GuardMode.TOTAL_DND) {
                    // OS refused TOTAL_DND; clear our flag so UI & widget reflect truth.
                    AppPrefs.setTotalSilentDnd(appCtx, false)
                    actual = getCurrentMode(appCtx)
                }
                val matched = actual == mode
                if (!matched) {
                    ObservabilityManager.breadcrumb(
                        appCtx,
                        "mode_switch",
                        "Mismatch after retry: wanted=$mode actual=$actual"
                    )
                }
                ModeGuardWidgetProvider.refreshAll(appCtx)
                onSettled?.invoke(actual, matched)
            }, 680L)

            true
        } catch (e: SecurityException) {
            ObservabilityManager.recordNonFatal(appCtx, "mode_switch_sec", e, "target=$mode")
            false
        }
    }

    private fun retryApply(
        appCtx: Context,
        nm: NotificationManager,
        am: AudioManager,
        mode: GuardMode
    ) {
        try {
            if (mode == GuardMode.TOTAL_DND) {
                if (nm.isNotificationPolicyAccessGranted) {
                    AppPrefs.setTotalSilentDnd(appCtx, true)
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)
                }
            } else {
                AppPrefs.setTotalSilentDnd(appCtx, false)
                if (nm.isNotificationPolicyAccessGranted &&
                    nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
                ) {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                }
                applyRingerModeRaw(appCtx, am, mode)
            }
        } catch (_: SecurityException) {
        }
    }

    private fun applyRingerModeRaw(appCtx: Context, am: AudioManager, mode: GuardMode) {
        try {
            when (mode) {
                GuardMode.SILENT -> {
                    am.ringerMode = AudioManager.RINGER_MODE_SILENT
                    if (am.ringerMode != AudioManager.RINGER_MODE_SILENT) {
                        // OEM fallback: mute ring stream directly.
                        am.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_MUTE, 0)
                    }
                }
                GuardMode.VIBRATE -> {
                    am.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                }
                GuardMode.RING -> {
                    am.ringerMode = AudioManager.RINGER_MODE_NORMAL
                    am.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_UNMUTE, 0)
                    ensureNonZeroRingVolume(appCtx, am)
                }
                GuardMode.TOTAL_DND -> Unit
            }
        } catch (_: SecurityException) {
        }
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
