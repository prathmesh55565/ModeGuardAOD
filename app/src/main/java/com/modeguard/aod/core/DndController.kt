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
    private var activeOnCancelled: (() -> Unit)? = null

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
                (interruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL ||
                    interruptionFilter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN) &&
                    ringerMode == AudioManager.RINGER_MODE_NORMAL

            GuardMode.VIBRATE ->
                (interruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL ||
                    interruptionFilter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN) &&
                    ringerMode == AudioManager.RINGER_MODE_VIBRATE

            GuardMode.SILENT ->
                // Some OEM ROMs (MIUI/HyperOS/Samsung) automatically map RINGER_MODE_SILENT
                // to INTERRUPTION_FILTER_PRIORITY, so accept SILENT when not stuck in NONE/ALARMS.
                ringerMode == AudioManager.RINGER_MODE_SILENT &&
                    interruptionFilter != NotificationManager.INTERRUPTION_FILTER_NONE &&
                    interruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALARMS
        }
    }

    /**
     * True when Android's interruption filter represents an active Do Not Disturb state
     * (ignores INTERRUPTION_FILTER_ALL and INTERRUPTION_FILTER_UNKNOWN).
     */
    fun isSystemDndFilterOn(interruptionFilter: Int): Boolean =
        interruptionFilter == NotificationManager.INTERRUPTION_FILTER_PRIORITY ||
            interruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE ||
            interruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALARMS

    /**
     * Determines whether we must clear the system interruption filter to ALL before applying
     * the target ringerMode. Avoids fighting PRIORITY on OEMs that map SILENT -> PRIORITY.
     */
    fun shouldClearDndBeforeRinger(target: GuardMode, interruptionFilter: Int): Boolean {
        return when (target) {
            GuardMode.TOTAL_DND -> false
            GuardMode.RING, GuardMode.VIBRATE -> isSystemDndFilterOn(interruptionFilter)
            GuardMode.SILENT ->
                interruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE ||
                    interruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALARMS
        }
    }

    fun filterName(filter: Int): String = when (filter) {
        NotificationManager.INTERRUPTION_FILTER_UNKNOWN -> "UNKNOWN"
        NotificationManager.INTERRUPTION_FILTER_ALL -> "ALL"
        NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "PRIORITY"
        NotificationManager.INTERRUPTION_FILTER_NONE -> "NONE"
        NotificationManager.INTERRUPTION_FILTER_ALARMS -> "ALARMS"
        else -> "FILTER_$filter"
    }

    fun ringerName(ringer: Int): String = when (ringer) {
        AudioManager.RINGER_MODE_SILENT -> "SILENT"
        AudioManager.RINGER_MODE_VIBRATE -> "VIBRATE"
        AudioManager.RINGER_MODE_NORMAL -> "NORMAL"
        else -> "RINGER_$ringer"
    }

    fun isSystemDndActive(context: Context): Boolean {
        val nm = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return isSystemDndFilterOn(nm.currentInterruptionFilter)
    }

    fun describeState(context: Context): String {
        val appCtx = context.applicationContext
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val filter = nm.currentInterruptionFilter
        val ringer = am.ringerMode
        val ringVol = safeInt { am.getStreamVolume(AudioManager.STREAM_RING) }
        val ringMax = safeInt { am.getStreamMaxVolume(AudioManager.STREAM_RING) }
        val muted = safeBool { am.isStreamMute(AudioManager.STREAM_RING) }
        val volFixed = safeBool { am.isVolumeFixed }
        val dndOk = nm.isNotificationPolicyAccessGranted
        return "filter=${filterName(filter)}($filter) ringer=${ringerName(ringer)}($ringer) " +
            "ring=$ringVol/$ringMax muted=$muted dnd=$dndOk fixed=$volFixed"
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

        if ((filter == NotificationManager.INTERRUPTION_FILTER_ALL ||
                filter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN) &&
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
        return setModeVerified(context, mode, onSettled = null, onCancelled = null)
    }

    /**
     * 2-phase sequential mode switcher built for OEM ZenModeHelper / AudioService quirks:
     *
     * Phase 1 (Exiting DND -> RING / VIBRATE / SILENT):
     *   Clear DND filter to INTERRUPTION_FILTER_ALL FIRST and wait WITHOUT touching ringerMode
     *   or stream volumes on the same millisecond. Re-issues ALL up to 4 times (~220ms apart).
     *   Preserves PRIORITY when targeting SILENT so OEMs that map SILENT -> PRIORITY stay silent.
     *
     * Phase 2 (Applying ringerMode with separated async steps):
     *   - SILENT: try ringerMode = RINGER_MODE_SILENT alone first. If stuck, zero STREAM_RING
     *     and WAIT 140ms before setting RINGER_MODE_SILENT (avoids AudioService bouncing to
     *     VIBRATE). Final retry uses ADJUST_MUTE -> 140ms -> RINGER_MODE_SILENT.
     *   - RING: set ringerMode = RINGER_MODE_NORMAL first, WAIT 120ms, then unmute & restore volume.
     *   - VIBRATE: set ringerMode = RINGER_MODE_VIBRATE only after DND is confirmed clear.
     */
    fun setModeVerified(
        context: Context,
        mode: GuardMode,
        onSettled: ((actualMode: GuardMode, matched: Boolean) -> Unit)? = null,
        onCancelled: (() -> Unit)? = null
    ): Boolean {
        val appCtx = context.applicationContext
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val dndGranted = nm.isNotificationPolicyAccessGranted

        val currentFilter = nm.currentInterruptionFilter
        val currentlyInDnd = isSystemDndFilterOn(currentFilter)
        val currentlySilent = am.ringerMode == AudioManager.RINGER_MODE_SILENT
        val needsDndPolicy = mode == GuardMode.TOTAL_DND ||
            mode == GuardMode.SILENT ||
            currentlyInDnd ||
            currentlySilent

        if (needsDndPolicy && !dndGranted) {
            val detail = "Blocked $mode: missing DND access | ${describeState(appCtx)}"
            ObservabilityManager.breadcrumb(appCtx, "mode_switch", detail)
            AppPrefs.recordModeSwitchDiagnostic(appCtx, detail)
            return false
        }

        // Release any prior superseded listener (e.g. widget goAsync()) cleanly before replacing.
        val previousCancel = activeOnCancelled
        activeOnCancelled = onCancelled
        val token = switchToken.incrementAndGet()
        mainHandler.removeCallbacksAndMessages(null)
        previousCancel?.invoke()

        AppPrefs.setSavedPreviousFilter(appCtx, AppPrefs.NO_SAVED_FILTER)

        return try {
            if (am.ringerMode == AudioManager.RINGER_MODE_NORMAL) {
                val vol = am.getStreamVolume(AudioManager.STREAM_RING)
                if (vol > 0) AppPrefs.setSavedRingVolume(appCtx, vol)
            }

            if (mode == GuardMode.TOTAL_DND) {
                AppPrefs.setTotalSilentDnd(appCtx, true)
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)
                scheduleTotalDndChecks(appCtx, nm, am, token, onSettled)
            } else {
                AppPrefs.setTotalSilentDnd(appCtx, false)
                if (shouldClearDndBeforeRinger(mode, currentFilter)) {
                    // Phase 1: ONLY clear DND filter right now — do NOT touch ringerMode yet.
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    waitForDndExitThenApply(appCtx, nm, am, mode, token, attempt = 1, onSettled)
                } else {
                    startPhase2(appCtx, nm, am, mode, token, onSettled)
                }
            }
            true
        } catch (e: SecurityException) {
            val detail = "SecurityException switching to $mode | ${describeState(appCtx)}"
            ObservabilityManager.recordNonFatal(appCtx, "mode_switch_sec", e, detail)
            AppPrefs.recordModeSwitchDiagnostic(appCtx, detail)
            if (switchToken.get() == token) activeOnCancelled = null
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
                if (shouldClearDndBeforeRinger(mode, filter)) {
                    if (attempt < 4) {
                        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                        waitForDndExitThenApply(appCtx, nm, am, mode, token, attempt + 1, onSettled)
                        return@postDelayed
                    }
                    // Last-resort poke: some stock ROMs clear Zen only when ringerMode is set directly.
                    applyDirectRingerOnly(am, mode)
                    mainHandler.postDelayed({
                        if (switchToken.get() == token) {
                            if (mode == GuardMode.RING) {
                                restoreRingVolumeIfAllowed(appCtx, am)
                            }
                            finishSettled(appCtx, nm, am, mode, token, onSettled)
                        }
                    }, 220L)
                    return@postDelayed
                }
                startPhase2(appCtx, nm, am, mode, token, onSettled)
            } catch (e: SecurityException) {
                ObservabilityManager.recordNonFatal(appCtx, "dnd_exit_sec", e, "target=$mode")
                finishSettled(appCtx, nm, am, mode, token, onSettled)
            }
        }, 220L)
    }

    private fun startPhase2(
        appCtx: Context,
        nm: NotificationManager,
        am: AudioManager,
        mode: GuardMode,
        token: Int,
        onSettled: ((GuardMode, Boolean) -> Unit)?
    ) {
        applyDirectRingerOnly(am, mode)
        if (mode == GuardMode.RING) {
            mainHandler.postDelayed({
                if (switchToken.get() == token) {
                    restoreRingVolumeIfAllowed(appCtx, am)
                }
            }, 120L)
        }
        verifyAfterStep(appCtx, nm, am, mode, token, retryStage = 1, onSettled)
    }

    private fun verifyAfterStep(
        appCtx: Context,
        nm: NotificationManager,
        am: AudioManager,
        mode: GuardMode,
        token: Int,
        retryStage: Int,
        onSettled: ((GuardMode, Boolean) -> Unit)?
    ) {
        val delayMs = if (retryStage == 1) 240L else 320L
        mainHandler.postDelayed({
            if (switchToken.get() != token) return@postDelayed
            val filter = nm.currentInterruptionFilter
            val ringer = am.ringerMode
            if (matchesTargetState(filter, ringer, mode, false)) {
                if (retryStage == 1) {
                    // Catch ROMs that momentarily show target then bounce back after ~250ms.
                    ModeGuardWidgetProvider.refreshAll(appCtx)
                    verifyAfterStep(appCtx, nm, am, mode, token, retryStage = 2, onSettled)
                } else {
                    finishSettled(appCtx, nm, am, mode, token, onSettled)
                }
                return@postDelayed
            }

            if (retryStage > 2) {
                finishSettled(appCtx, nm, am, mode, token, onSettled)
                return@postDelayed
            }

            // Never fire setInterruptionFilter(ALL) and ringer/volume calls in the same millisecond.
            if (nm.isNotificationPolicyAccessGranted && shouldClearDndBeforeRinger(mode, filter)) {
                try {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                } catch (_: SecurityException) {
                }
                mainHandler.postDelayed({
                    if (switchToken.get() == token) {
                        applyDirectRingerOnly(am, mode)
                        if (mode == GuardMode.RING) {
                            mainHandler.postDelayed({
                                if (switchToken.get() == token) {
                                    restoreRingVolumeIfAllowed(appCtx, am)
                                    verifyAfterStep(appCtx, nm, am, mode, token, retryStage + 1, onSettled)
                                }
                            }, 120L)
                        } else {
                            verifyAfterStep(appCtx, nm, am, mode, token, retryStage + 1, onSettled)
                        }
                    }
                }, 220L)
                return@postDelayed
            }

            when (mode) {
                GuardMode.SILENT -> applySilentFallbackSeparated(appCtx, nm, am, token, retryStage, onSettled)
                GuardMode.RING -> {
                    applyDirectRingerOnly(am, GuardMode.RING)
                    mainHandler.postDelayed({
                        if (switchToken.get() == token) {
                            restoreRingVolumeIfAllowed(appCtx, am)
                            ModeGuardWidgetProvider.refreshAll(appCtx)
                            verifyAfterStep(appCtx, nm, am, mode, token, retryStage + 1, onSettled)
                        }
                    }, 120L)
                }
                GuardMode.VIBRATE -> {
                    applyDirectRingerOnly(am, GuardMode.VIBRATE)
                    ModeGuardWidgetProvider.refreshAll(appCtx)
                    verifyAfterStep(appCtx, nm, am, mode, token, retryStage + 1, onSettled)
                }
                GuardMode.TOTAL_DND -> finishSettled(appCtx, nm, am, mode, token, onSettled)
            }
        }, delayMs)
    }

    /**
     * Separated two-step Silent fallback so AudioService finishes volume processing
     * BEFORE we assert RINGER_MODE_SILENT (prevents the classic race landing on VIBRATE).
     */
    private fun applySilentFallbackSeparated(
        appCtx: Context,
        nm: NotificationManager,
        am: AudioManager,
        token: Int,
        retryStage: Int,
        onSettled: ((GuardMode, Boolean) -> Unit)?
    ) {
        if (!safeBool { am.isVolumeFixed }) {
            try {
                if (retryStage == 1) {
                    am.setStreamVolume(AudioManager.STREAM_RING, 0, 0)
                } else {
                    am.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_MUTE, 0)
                }
            } catch (_: SecurityException) {
            }
        }
        mainHandler.postDelayed({
            if (switchToken.get() != token) return@postDelayed
            applyDirectRingerOnly(am, GuardMode.SILENT)
            ModeGuardWidgetProvider.refreshAll(appCtx)
            verifyAfterStep(appCtx, nm, am, GuardMode.SILENT, token, retryStage + 1, onSettled)
        }, 140L)
    }

    private fun scheduleTotalDndChecks(
        appCtx: Context,
        nm: NotificationManager,
        am: AudioManager,
        token: Int,
        onSettled: ((GuardMode, Boolean) -> Unit)?
    ) {
        mainHandler.postDelayed({
            if (switchToken.get() != token) return@postDelayed
            try {
                val filter = nm.currentInterruptionFilter
                if (!matchesTargetState(filter, am.ringerMode, GuardMode.TOTAL_DND, true)) {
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

    private fun finishSettled(
        appCtx: Context,
        nm: NotificationManager,
        am: AudioManager,
        target: GuardMode,
        token: Int,
        onSettled: ((GuardMode, Boolean) -> Unit)?
    ) {
        if (switchToken.get() != token) return
        activeOnCancelled = null
        val filter = nm.currentInterruptionFilter
        val ringer = am.ringerMode
        val flag = AppPrefs.isTotalSilentDnd(appCtx)
        val matched = matchesTargetState(filter, ringer, target, flag)
        val actual = getCurrentMode(appCtx)
        val stateDesc = describeState(appCtx)

        if (!matched) {
            val detail = "FAIL wanted=$target actual=$actual | $stateDesc"
            ObservabilityManager.breadcrumb(appCtx, "mode_switch_mismatch", detail)
            AppPrefs.recordModeSwitchDiagnostic(appCtx, detail)
            AppPrefs.recordTrigger(appCtx, "Mode mismatch: wanted=$target actual=$actual")
        } else {
            AppPrefs.recordModeSwitchDiagnostic(appCtx, "OK $target | $stateDesc")
        }

        ModeGuardWidgetProvider.refreshAll(appCtx)
        onSettled?.invoke(actual, matched)
    }

    private fun applyDirectRingerOnly(am: AudioManager, mode: GuardMode) {
        try {
            when (mode) {
                GuardMode.SILENT -> am.ringerMode = AudioManager.RINGER_MODE_SILENT
                GuardMode.VIBRATE -> am.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                GuardMode.RING -> am.ringerMode = AudioManager.RINGER_MODE_NORMAL
                GuardMode.TOTAL_DND -> Unit
            }
        } catch (_: SecurityException) {
        }
    }

    private fun restoreRingVolumeIfAllowed(appCtx: Context, am: AudioManager) {
        if (safeBool { am.isVolumeFixed }) return
        try {
            if (safeBool { am.isStreamMute(AudioManager.STREAM_RING) }) {
                am.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_UNMUTE, 0)
            }
        } catch (_: SecurityException) {
        }
        ensureNonZeroRingVolume(appCtx, am)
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

    private inline fun safeInt(block: () -> Int): Int = try {
        block()
    } catch (_: Exception) {
        -1
    }

    private inline fun safeBool(block: () -> Boolean): Boolean = try {
        block()
    } catch (_: Exception) {
        false
    }
}
