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

    /**
     * Pure helper verifying BOTH interruptionFilter (DND off/on) AND ringerMode match target.
     * Prevents false positives where ringerMode changed to RING/VIBRATE while the system DND
     * icon remained stuck ON (INTERRUPTION_FILTER_PRIORITY / ALARMS / NONE).
     */
    fun matchesTargetState(
        interruptionFilter: Int,
        ringerMode: Int,
        target: GuardMode,
        totalSilentFlag: Boolean
    ): Boolean {
        return when (target) {
            GuardMode.TOTAL_DND ->
                interruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE ||
                    (interruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALARMS && totalSilentFlag)

            GuardMode.RING ->
                interruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL &&
                    ringerMode == AudioManager.RINGER_MODE_NORMAL

            GuardMode.VIBRATE ->
                interruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL &&
                    ringerMode == AudioManager.RINGER_MODE_VIBRATE

            GuardMode.SILENT ->
                // Some OEM ROMs (MIUI/HyperOS/Samsung) automatically map RINGER_MODE_SILENT
                // to INTERRUPTION_FILTER_PRIORITY, so accept SILENT when not stuck in NONE.
                ringerMode == AudioManager.RINGER_MODE_SILENT &&
                    interruptionFilter != NotificationManager.INTERRUPTION_FILTER_NONE
        }
    }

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
        return setModeVerified(context, mode, onSettled = null)
    }

    /**
     * 2-phase sequential mode switcher built for OEM ZenModeHelper/AudioService quirks:
     *
     * Phase 1 (Exiting DND -> RING / VIBRATE / SILENT):
     *   Clear DND filter to INTERRUPTION_FILTER_ALL FIRST and wait ~180ms WITHOUT touching
     *   ringerMode on the same millisecond (prevents OEM ROMs from cancelling/re-applying DND).
     *   If DND is still active after 180ms, re-issue INTERRUPTION_FILTER_ALL once more.
     *
     * Phase 2 (Applying ringerMode + OEM Silent fallback):
     *   For SILENT: try ringerMode = RINGER_MODE_SILENT first; on retry if still stuck,
     *   zero STREAM_RING silently + set ringerMode = RINGER_MODE_SILENT (avoids Pixel/Samsung
     *   ADJUST_MUTE landing on VIBRATE).
     *   For RING: set ringerMode = RINGER_MODE_NORMAL, unmute & restore saved volume.
     *   For VIBRATE: set ringerMode = RINGER_MODE_VIBRATE after DND is confirmed ALL.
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
                scheduleTotalDndChecks(appCtx, nm, token, onSettled)
            } else {
                AppPrefs.setTotalSilentDnd(appCtx, false)
                if (currentlyInDnd) {
                    // Phase 1: ONLY clear DND filter right now — do NOT touch ringerMode yet.
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    waitForDndExitThenApply(appCtx, nm, am, mode, token, attempt = 1, onSettled)
                } else {
                    applyRingerModeStep(appCtx, am, mode, useFallback = false)
                    scheduleVerificationChecks(appCtx, nm, am, mode, token, onSettled)
                }
            }
            true
        } catch (e: SecurityException) {
            ObservabilityManager.recordNonFatal(appCtx, "mode_switch_sec", e, "target=$mode")
            false
        }
    }

    private fun waitForDndExitThenApply(
        appCtx: Context,
        nm: NotificationManager,
        am: AudioManager,
        mode: GuardMode,
        token: Int,
        attempt: Int,
        onSettled: ((GuardMode, Boolean) -> Unit)?
    ) {
        mainHandler.postDelayed({
            if (switchToken.get() != token) return@postDelayed
            try {
                val filter = nm.currentInterruptionFilter
                if (filter != NotificationManager.INTERRUPTION_FILTER_ALL && attempt < 3) {
                    // Re-issue exit DND before touching ringerMode.
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    waitForDndExitThenApply(appCtx, nm, am, mode, token, attempt + 1, onSettled)
                    return@postDelayed
                }
                applyRingerModeStep(appCtx, am, mode, useFallback = false)
                scheduleVerificationChecks(appCtx, nm, am, mode, token, onSettled)
            } catch (e: SecurityException) {
                ObservabilityManager.recordNonFatal(appCtx, "dnd_exit_sec", e, "target=$mode")
                finishSettled(appCtx, nm, am, mode, token, onSettled)
            }
        }, 180L)
    }

    private fun scheduleTotalDndChecks(
        appCtx: Context,
        nm: NotificationManager,
        token: Int,
        onSettled: ((GuardMode, Boolean) -> Unit)?
    ) {
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        mainHandler.postDelayed({
            if (switchToken.get() != token) return@postDelayed
            try {
                val filter = nm.currentInterruptionFilter
                if (filter == NotificationManager.INTERRUPTION_FILTER_ALL) {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)
                }
            } catch (_: SecurityException) {
            }
            ModeGuardWidgetProvider.refreshAll(appCtx)
        }, 260L)

        mainHandler.postDelayed({
            if (switchToken.get() != token) return@postDelayed
            val filter = nm.currentInterruptionFilter
            if (!matchesTargetState(filter, am.ringerMode, GuardMode.TOTAL_DND, true)) {
                try {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)
                } catch (_: SecurityException) {
                }
            }
            mainHandler.postDelayed({
                if (switchToken.get() == token) {
                    val finalFilter = nm.currentInterruptionFilter
                    val reached = matchesTargetState(finalFilter, am.ringerMode, GuardMode.TOTAL_DND, true)
                    if (!reached) {
                        AppPrefs.setTotalSilentDnd(appCtx, false)
                    }
                    finishSettled(appCtx, nm, am, GuardMode.TOTAL_DND, token, onSettled)
                }
            }, 340L)
        }, 600L)
    }

    private fun scheduleVerificationChecks(
        appCtx: Context,
        nm: NotificationManager,
        am: AudioManager,
        mode: GuardMode,
        token: Int,
        onSettled: ((GuardMode, Boolean) -> Unit)?
    ) {
        // Check #1 (220ms): if DND slipped back on OR ringerMode didn't stick, retry specifically.
        mainHandler.postDelayed({
            if (switchToken.get() != token) return@postDelayed
            if (!matchesTargetState(nm.currentInterruptionFilter, am.ringerMode, mode, false)) {
                try {
                    if (nm.isNotificationPolicyAccessGranted &&
                        nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                        mode != GuardMode.SILENT
                    ) {
                        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    }
                    applyRingerModeStep(appCtx, am, mode, useFallback = true)
                } catch (_: SecurityException) {
                }
            }
            ModeGuardWidgetProvider.refreshAll(appCtx)
        }, 220L)

        // Check #2 (560ms): one more targeted retry if still mismatched.
        mainHandler.postDelayed({
            if (switchToken.get() != token) return@postDelayed
            if (!matchesTargetState(nm.currentInterruptionFilter, am.ringerMode, mode, false)) {
                try {
                    if (nm.isNotificationPolicyAccessGranted &&
                        nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
                    ) {
                        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    }
                    mainHandler.postDelayed({
                        if (switchToken.get() == token) {
                            applyRingerModeStep(appCtx, am, mode, useFallback = true)
                            finishSettled(appCtx, nm, am, mode, token, onSettled)
                        }
                    }, 160L)
                    return@postDelayed
                } catch (_: SecurityException) {
                }
            }
            finishSettled(appCtx, nm, am, mode, token, onSettled)
        }, 560L)
    }

    private fun finishSettled(
        appCtx: Context,
        nm: NotificationManager,
        am: AudioManager,
        target: GuardMode,
        token: Int,
        onSettled: ((GuardMode, Boolean) -> Unit)?
    ) {
        if (switchToken.get() != token) return
        val filter = nm.currentInterruptionFilter
        val ringer = am.ringerMode
        val flag = AppPrefs.isTotalSilentDnd(appCtx)
        val matched = matchesTargetState(filter, ringer, target, flag)
        val actual = getCurrentMode(appCtx)

        if (!matched) {
            val detail = "wanted=$target actual=$actual filter=$filter ringer=$ringer"
            ObservabilityManager.breadcrumb(appCtx, "mode_switch_mismatch", detail)
            AppPrefs.recordTrigger(appCtx, "Mode mismatch: $detail")
        }

        ModeGuardWidgetProvider.refreshAll(appCtx)
        onSettled?.invoke(actual, matched)
    }

    private fun applyRingerModeStep(
        appCtx: Context,
        am: AudioManager,
        mode: GuardMode,
        useFallback: Boolean
    ) {
        try {
            when (mode) {
                GuardMode.SILENT -> {
                    if (useFallback) {
                        // Two-step OEM workaround: zero ring stream first, then force RINGER_MODE_SILENT.
                        try {
                            am.setStreamVolume(AudioManager.STREAM_RING, 0, 0)
                        } catch (_: SecurityException) {
                        }
                    }
                    am.ringerMode = AudioManager.RINGER_MODE_SILENT
                }

                GuardMode.VIBRATE -> {
                    am.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                }

                GuardMode.RING -> {
                    am.ringerMode = AudioManager.RINGER_MODE_NORMAL
                    if (useFallback) {
                        try {
                            am.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_UNMUTE, 0)
                        } catch (_: SecurityException) {
                        }
                    }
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
