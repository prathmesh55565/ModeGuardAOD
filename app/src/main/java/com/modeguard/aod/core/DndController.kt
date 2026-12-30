package com.modeguard.aod.core

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.widget.ModeGuardWidgetProvider
import java.util.concurrent.atomic.AtomicInteger

enum class GuardMode {
    RING,
    VIBRATE,
    SILENT,
    TOTAL_DND
}

enum class ModeSwitchFailure {
    NONE,
    DND_ACCESS_DENIED,
    SECURITY_EXCEPTION,
    DND_FILTER_STUCK,
    OEM_REVERT
}

object DndController {

    private const val TAG = "ModeGuardDnd"
    private const val FILTER_TO_RINGER_DELAY_MS = 160L
    private const val VERIFY_DELAY_MS = 280L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val applyLock = Any()
    private val switchToken = AtomicInteger(0)
    private var activeOnCancelled: (() -> Unit)? = null

    /**
     * Pure helper verifying BOTH interruptionFilter (DND off/on) AND ringerMode match target.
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
     * Pure classifier returning the exact failure reason when OS state does not match target.
     */
    fun classifySwitchOutcome(
        target: GuardMode,
        interruptionFilter: Int,
        ringerMode: Int,
        totalSilentFlag: Boolean
    ): ModeSwitchFailure {
        if (matchesTargetState(interruptionFilter, ringerMode, target, totalSilentFlag)) {
            return ModeSwitchFailure.NONE
        }
        return when {
            target == GuardMode.TOTAL_DND -> ModeSwitchFailure.DND_FILTER_STUCK
            (target == GuardMode.RING || target == GuardMode.VIBRATE) &&
                isSystemDndFilterOn(interruptionFilter) -> ModeSwitchFailure.DND_FILTER_STUCK
            target == GuardMode.SILENT &&
                (interruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE ||
                    interruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALARMS) ->
                ModeSwitchFailure.DND_FILTER_STUCK
            else -> ModeSwitchFailure.OEM_REVERT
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
     * Determines whether we must clear the interruption filter to ALL once BEFORE applying
     * the target ringerMode. Avoids disrupting an OEM that already mapped SILENT -> PRIORITY.
     */
    fun shouldClearDndBeforeRinger(
        target: GuardMode,
        interruptionFilter: Int,
        currentRingerMode: Int = AudioManager.RINGER_MODE_NORMAL
    ): Boolean {
        return when (target) {
            GuardMode.TOTAL_DND -> false
            GuardMode.RING, GuardMode.VIBRATE -> isSystemDndFilterOn(interruptionFilter)
            GuardMode.SILENT -> when (interruptionFilter) {
                NotificationManager.INTERRUPTION_FILTER_NONE,
                NotificationManager.INTERRUPTION_FILTER_ALARMS -> true
                NotificationManager.INTERRUPTION_FILTER_PRIORITY ->
                    currentRingerMode != AudioManager.RINGER_MODE_SILENT
                else -> false
            }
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

    /**
     * Read-only view of the true current system mode (never mutates ringer/filter state).
     * Only caches ring volume / clears stale totalSilentDnd flag when values actually changed.
     */
    fun getCurrentMode(context: Context): GuardMode {
        val appCtx = context.applicationContext
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val filter = nm.currentInterruptionFilter
        val ringer = am.ringerMode

        try {
            if (ringer == AudioManager.RINGER_MODE_NORMAL) {
                val vol = am.getStreamVolume(AudioManager.STREAM_RING)
                if (vol > 0 && vol != AppPrefs.getSavedRingVolume(appCtx)) {
                    AppPrefs.setSavedRingVolume(appCtx, vol)
                }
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

        return when (ringer) {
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
     * Single atomic mode-apply path matching the reliable legacy behavior without retry storms
     * or STREAM_RING zero/ADJUST_MUTE hacks that bounce VIBRATE -> SILENT back to VIBRATE.
     *
     * 1. Check isNotificationPolicyAccessGranted() FIRST (fails immediately with DND_ACCESS_DENIED).
     * 2. Cancel any superseded pending verification under applyLock.
     * 3. Apply NotificationManager DND filter (at most once) and AudioManager.ringerMode (once):
     *    - TOTAL_DND: setInterruptionFilter(INTERRUPTION_FILTER_NONE).
     *    - RING/VIBRATE/SILENT: clear active DND filter to ALL once (with a single 160ms handoff),
     *      or apply ringerMode immediately when no DND clear is needed (e.g. VIBRATE -> SILENT).
     * 4. Run ONE read-only verification check after 280ms and record exact OK / failure reason.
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
        val currentRinger = am.ringerMode
        val needsDndPolicy = mode == GuardMode.TOTAL_DND ||
            mode == GuardMode.SILENT ||
            isSystemDndFilterOn(currentFilter) ||
            currentRinger == AudioManager.RINGER_MODE_SILENT

        if (needsDndPolicy && !dndGranted) {
            recordFailure(
                appCtx = appCtx,
                target = mode,
                reason = ModeSwitchFailure.DND_ACCESS_DENIED,
                actual = getCurrentMode(appCtx),
                extra = "missing ACCESS_NOTIFICATION_POLICY"
            )
            return false
        }

        val previousCancel: (() -> Unit)?
        val token: Int
        synchronized(applyLock) {
            previousCancel = activeOnCancelled
            activeOnCancelled = onCancelled
            token = switchToken.incrementAndGet()
            mainHandler.removeCallbacksAndMessages(null)
        }
        previousCancel?.invoke()

        AppPrefs.setSavedPreviousFilter(appCtx, AppPrefs.NO_SAVED_FILTER)

        return try {
            if (currentRinger == AudioManager.RINGER_MODE_NORMAL) {
                val vol = safeInt { am.getStreamVolume(AudioManager.STREAM_RING) }
                if (vol > 0 && vol != AppPrefs.getSavedRingVolume(appCtx)) {
                    AppPrefs.setSavedRingVolume(appCtx, vol)
                }
            }

            if (mode == GuardMode.TOTAL_DND) {
                AppPrefs.setTotalSilentDnd(appCtx, true)
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)
                scheduleSingleVerify(appCtx, nm, am, mode, token, onSettled)
            } else {
                AppPrefs.setTotalSilentDnd(appCtx, false)
                if (shouldClearDndBeforeRinger(mode, currentFilter, currentRinger)) {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    mainHandler.postDelayed({
                        if (switchToken.get() != token) return@postDelayed
                        try {
                            applyRingerModeAtomic(appCtx, am, mode)
                            scheduleSingleVerify(appCtx, nm, am, mode, token, onSettled)
                        } catch (e: SecurityException) {
                            handleSecurityException(appCtx, mode, token, e, onSettled)
                        }
                    }, FILTER_TO_RINGER_DELAY_MS)
                } else {
                    applyRingerModeAtomic(appCtx, am, mode)
                    scheduleSingleVerify(appCtx, nm, am, mode, token, onSettled)
                }
            }
            true
        } catch (e: SecurityException) {
            recordFailure(
                appCtx = appCtx,
                target = mode,
                reason = ModeSwitchFailure.SECURITY_EXCEPTION,
                actual = getCurrentMode(appCtx),
                extra = e.message ?: e.javaClass.simpleName
            )
            ObservabilityManager.recordNonFatal(appCtx, "mode_switch_sec", e, "target=$mode")
            synchronized(applyLock) {
                if (switchToken.get() == token) activeOnCancelled = null
            }
            false
        }
    }

    private fun applyRingerModeAtomic(appCtx: Context, am: AudioManager, mode: GuardMode) {
        when (mode) {
            GuardMode.SILENT -> am.ringerMode = AudioManager.RINGER_MODE_SILENT
            GuardMode.VIBRATE -> am.ringerMode = AudioManager.RINGER_MODE_VIBRATE
            GuardMode.RING -> {
                am.ringerMode = AudioManager.RINGER_MODE_NORMAL
                restoreRingVolumeIfNeeded(appCtx, am)
            }
            GuardMode.TOTAL_DND -> Unit
        }
    }

    private fun scheduleSingleVerify(
        appCtx: Context,
        nm: NotificationManager,
        am: AudioManager,
        target: GuardMode,
        token: Int,
        onSettled: ((GuardMode, Boolean) -> Unit)?
    ) {
        mainHandler.postDelayed({
            if (switchToken.get() != token) return@postDelayed
            synchronized(applyLock) {
                if (switchToken.get() != token) return@postDelayed
                activeOnCancelled = null
            }

            val filter = nm.currentInterruptionFilter
            val ringer = am.ringerMode
            val flag = AppPrefs.isTotalSilentDnd(appCtx)
            val reason = classifySwitchOutcome(target, filter, ringer, flag)
            val matched = reason == ModeSwitchFailure.NONE
            val actual = getCurrentMode(appCtx)

            if (matched) {
                val msg = "OK $target | ${describeState(appCtx)}"
                Log.i(TAG, msg)
                AppPrefs.recordModeSwitchDiagnostic(appCtx, msg)
            } else {
                if (target == GuardMode.TOTAL_DND) {
                    AppPrefs.setTotalSilentDnd(appCtx, false)
                }
                recordFailure(appCtx, target, reason, actual, extra = null)
            }

            ModeGuardWidgetProvider.refreshAll(appCtx)
            onSettled?.invoke(actual, matched)
        }, VERIFY_DELAY_MS)
    }

    private fun handleSecurityException(
        appCtx: Context,
        target: GuardMode,
        token: Int,
        e: SecurityException,
        onSettled: ((GuardMode, Boolean) -> Unit)?
    ) {
        synchronized(applyLock) {
            if (switchToken.get() != token) return
            activeOnCancelled = null
        }
        val actual = getCurrentMode(appCtx)
        recordFailure(
            appCtx = appCtx,
            target = target,
            reason = ModeSwitchFailure.SECURITY_EXCEPTION,
            actual = actual,
            extra = e.message ?: e.javaClass.simpleName
        )
        ObservabilityManager.recordNonFatal(appCtx, "mode_switch_sec", e, "target=$target")
        ModeGuardWidgetProvider.refreshAll(appCtx)
        onSettled?.invoke(actual, false)
    }

    private fun recordFailure(
        appCtx: Context,
        target: GuardMode,
        reason: ModeSwitchFailure,
        actual: GuardMode,
        extra: String?
    ) {
        val suffix = if (!extra.isNullOrBlank()) " ($extra)" else ""
        val detail = "FAIL reason=$reason wanted=$target actual=$actual$suffix | ${describeState(appCtx)}"
        Log.w(TAG, detail)
        ObservabilityManager.breadcrumb(appCtx, "mode_switch_fail", detail)
        AppPrefs.recordModeSwitchDiagnostic(appCtx, detail)
        AppPrefs.recordTrigger(appCtx, "Mode failed ($reason): $target -> $actual")
    }

    private fun restoreRingVolumeIfNeeded(appCtx: Context, am: AudioManager) {
        if (safeBool { am.isVolumeFixed }) return
        try {
            if (safeBool { am.isStreamMute(AudioManager.STREAM_RING) }) {
                am.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_UNMUTE, 0)
            }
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
