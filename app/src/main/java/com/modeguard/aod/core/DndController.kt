package com.modeguard.aod.core

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.service.ScreenMonitorService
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

    const val LOG_TAG = "ModeGuardModeSync"
    const val REQUEST_DEBOUNCE_MS = 80L
    const val FILTER_TO_RINGER_DELAY_MS = 160L
    const val VERIFY_DELAY_MS = 280L
    const val SELF_CALLBACK_COOLDOWN_MS = 750L

    private val writerHandler = Handler(Looper.getMainLooper())
    private val writeLock = Any()
    private val switchToken = AtomicInteger(0)

    @Volatile
    private var switchCooldownUntilElapsedMs: Long = 0L

    @Volatile
    private var activeCallerSource: String = "unknown"

    @Volatile
    private var activeRequestedMode: GuardMode? = null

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
     * Pure cooldown check used by RINGER_MODE_CHANGED / INTERRUPTION_FILTER_CHANGED receivers
     * to ignore self-triggered intermediate callbacks right after an explicit user switch.
     */
    fun isWithinSwitchCooldown(nowElapsedMs: Long, cooldownUntilElapsedMs: Long): Boolean =
        nowElapsedMs < cooldownUntilElapsedMs

    fun isWithinSwitchCooldown(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Boolean =
        isWithinSwitchCooldown(nowElapsedMs, switchCooldownUntilElapsedMs)

    /**
     * Returns true when a system ringer/filter broadcast should be ignored because it falls
     * inside the post-switch cooldown window. Logs the ignored callback for diagnostics.
     */
    fun shouldIgnoreSystemCallback(
        callerSource: String,
        context: Context? = null,
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ): Boolean {
        val ignore = isWithinSwitchCooldown(nowElapsedMs)
        if (ignore && context != null) {
            val appCtx = context.applicationContext
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            logModeSync(
                appCtx = appCtx,
                event = "IGNORED_SELF_CALLBACK",
                requestedMode = activeRequestedMode,
                actualRinger = am.ringerMode,
                actualFilter = nm.currentInterruptionFilter,
                callerSource = callerSource,
                revertReason = "COOLDOWN_ACTIVE"
            )
        }
        return ignore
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
            AppPrefs.getSavedPreviousFilter(appCtx) == AppPrefs.NO_SAVED_FILTER &&
            !isWithinSwitchCooldown()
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

    fun setMode(context: Context, mode: GuardMode, callerSource: String = "api"): Boolean {
        return setModeVerified(context, mode, callerSource = callerSource, onSettled = null, onCancelled = null)
    }

    /**
     * Single-writer serialized & debounced mode controller for HomeFragment, ModeGuardWidgetProvider,
     * ScreenMonitorService, and SyncWorker:
     *
     * 1. Check isNotificationPolicyAccessGranted() FIRST (fails immediately with DND_ACCESS_DENIED).
     * 2. Serialize & debounce on writerHandler under writeLock (80ms coalescing; cancels superseded token).
     * 3. Extend self-callback cooldown (750ms) so intermediate RINGER_MODE_CHANGED /
     *    INTERRUPTION_FILTER_CHANGED broadcasts never snap SILENT back to VIBRATE.
     * 4. Sequence DND <-> Ringer cleanly:
     *    - TOTAL_DND: setInterruptionFilter(NONE) once.
     *    - RING / VIBRATE / SILENT: if leaving DND, setInterruptionFilter(ALL) first, wait 160ms,
     *      re-verify isNotificationPolicyAccessGranted(), then apply AudioManager.ringerMode once.
     * 5. Confirm via read-back after 280ms BEFORE updating AppPrefs, foreground notification, and widget.
     */
    fun setModeVerified(
        context: Context,
        mode: GuardMode,
        onSettled: ((actualMode: GuardMode, matched: Boolean) -> Unit)? = null,
        onCancelled: (() -> Unit)? = null,
        callerSource: String = "unknown"
    ): Boolean {
        val appCtx = context.applicationContext
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val dndGranted = nm.isNotificationPolicyAccessGranted

        val initialFilter = nm.currentInterruptionFilter
        val initialRinger = am.ringerMode
        val needsDndPolicy = mode == GuardMode.TOTAL_DND ||
            mode == GuardMode.SILENT ||
            isSystemDndFilterOn(initialFilter) ||
            initialRinger == AudioManager.RINGER_MODE_SILENT

        if (needsDndPolicy && !dndGranted) {
            recordFailure(
                appCtx = appCtx,
                target = mode,
                reason = ModeSwitchFailure.DND_ACCESS_DENIED,
                actual = getCurrentMode(appCtx),
                actualRinger = initialRinger,
                actualFilter = initialFilter,
                callerSource = callerSource,
                extra = "missing ACCESS_NOTIFICATION_POLICY"
            )
            return false
        }

        val previousCancel: (() -> Unit)?
        val token: Int
        synchronized(writeLock) {
            previousCancel = activeOnCancelled
            activeOnCancelled = onCancelled
            activeRequestedMode = mode
            activeCallerSource = callerSource
            switchCooldownUntilElapsedMs = SystemClock.elapsedRealtime() + SELF_CALLBACK_COOLDOWN_MS
            token = switchToken.incrementAndGet()
            writerHandler.removeCallbacksAndMessages(null)
            writerHandler.postDelayed({
                executeSerializedSwitch(appCtx, nm, am, mode, callerSource, token, onSettled)
            }, REQUEST_DEBOUNCE_MS)
        }
        previousCancel?.invoke()

        logModeSync(
            appCtx = appCtx,
            event = "QUEUED",
            requestedMode = mode,
            actualRinger = initialRinger,
            actualFilter = initialFilter,
            callerSource = callerSource,
            revertReason = "NONE"
        )
        return true
    }

    private fun executeSerializedSwitch(
        appCtx: Context,
        nm: NotificationManager,
        am: AudioManager,
        mode: GuardMode,
        callerSource: String,
        token: Int,
        onSettled: ((GuardMode, Boolean) -> Unit)?
    ) {
        if (switchToken.get() != token) return

        val dndGranted = nm.isNotificationPolicyAccessGranted
        val currentFilter = nm.currentInterruptionFilter
        val currentRinger = am.ringerMode
        val needsDndPolicy = mode == GuardMode.TOTAL_DND ||
            mode == GuardMode.SILENT ||
            isSystemDndFilterOn(currentFilter) ||
            currentRinger == AudioManager.RINGER_MODE_SILENT

        if (needsDndPolicy && !dndGranted) {
            finishWithFailure(
                appCtx = appCtx,
                nm = nm,
                am = am,
                target = mode,
                reason = ModeSwitchFailure.DND_ACCESS_DENIED,
                callerSource = callerSource,
                token = token,
                extra = "revoked before execution",
                onSettled = onSettled
            )
            return
        }

        synchronized(writeLock) {
            if (switchToken.get() != token) return
            switchCooldownUntilElapsedMs = SystemClock.elapsedRealtime() + SELF_CALLBACK_COOLDOWN_MS
        }

        try {
            if (currentRinger == AudioManager.RINGER_MODE_NORMAL) {
                val vol = safeInt { am.getStreamVolume(AudioManager.STREAM_RING) }
                if (vol > 0 && vol != AppPrefs.getSavedRingVolume(appCtx)) {
                    AppPrefs.setSavedRingVolume(appCtx, vol)
                }
            }

            if (mode == GuardMode.TOTAL_DND) {
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)
                scheduleReadBackVerify(appCtx, nm, am, mode, callerSource, token, onSettled)
            } else if (shouldClearDndBeforeRinger(mode, currentFilter, currentRinger)) {
                // Step 1: leave DND first and wait before touching ringerMode.
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                logModeSync(
                    appCtx = appCtx,
                    event = "CLEARED_DND_STEP",
                    requestedMode = mode,
                    actualRinger = currentRinger,
                    actualFilter = nm.currentInterruptionFilter,
                    callerSource = callerSource,
                    revertReason = "NONE"
                )
                writerHandler.postDelayed({
                    if (switchToken.get() != token) return@postDelayed
                    if (mode == GuardMode.SILENT && !nm.isNotificationPolicyAccessGranted) {
                        finishWithFailure(
                            appCtx = appCtx,
                            nm = nm,
                            am = am,
                            target = mode,
                            reason = ModeSwitchFailure.DND_ACCESS_DENIED,
                            callerSource = callerSource,
                            token = token,
                            extra = "DND access revoked after clearing filter",
                            onSettled = onSettled
                        )
                        return@postDelayed
                    }
                    try {
                        applyRingerModeAtomic(appCtx, am, mode)
                        scheduleReadBackVerify(appCtx, nm, am, mode, callerSource, token, onSettled)
                    } catch (e: SecurityException) {
                        handleSecurityException(appCtx, nm, am, mode, callerSource, token, e, onSettled)
                    }
                }, FILTER_TO_RINGER_DELAY_MS)
            } else {
                applyRingerModeAtomic(appCtx, am, mode)
                scheduleReadBackVerify(appCtx, nm, am, mode, callerSource, token, onSettled)
            }
        } catch (e: SecurityException) {
            handleSecurityException(appCtx, nm, am, mode, callerSource, token, e, onSettled)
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

    private fun scheduleReadBackVerify(
        appCtx: Context,
        nm: NotificationManager,
        am: AudioManager,
        target: GuardMode,
        callerSource: String,
        token: Int,
        onSettled: ((GuardMode, Boolean) -> Unit)?
    ) {
        writerHandler.postDelayed({
            if (switchToken.get() != token) return@postDelayed
            synchronized(writeLock) {
                if (switchToken.get() != token) return@postDelayed
                activeOnCancelled = null
            }

            val actualFilter = nm.currentInterruptionFilter
            val actualRinger = am.ringerMode
            val targetFlag = target == GuardMode.TOTAL_DND
            val reason = classifySwitchOutcome(target, actualFilter, actualRinger, targetFlag)
            val matched = reason == ModeSwitchFailure.NONE

            if (matched) {
                // Commit AppPrefs ONLY after read-back confirms the OS reached the requested mode.
                AppPrefs.setSavedPreviousFilter(appCtx, AppPrefs.NO_SAVED_FILTER)
                AppPrefs.setTotalSilentDnd(appCtx, targetFlag)
                val msg = "OK $target | ${describeState(appCtx)}"
                AppPrefs.recordModeSwitchDiagnostic(appCtx, msg)
                logModeSync(
                    appCtx = appCtx,
                    event = "CONFIRMED",
                    requestedMode = target,
                    actualRinger = actualRinger,
                    actualFilter = actualFilter,
                    callerSource = callerSource,
                    revertReason = "NONE"
                )
            } else {
                synchronized(writeLock) {
                    if (switchToken.get() == token) {
                        switchCooldownUntilElapsedMs = 0L
                        activeRequestedMode = null
                    }
                }
                if (target == GuardMode.TOTAL_DND) {
                    AppPrefs.setTotalSilentDnd(appCtx, false)
                }
                recordFailure(
                    appCtx = appCtx,
                    target = target,
                    reason = reason,
                    actual = getCurrentMode(appCtx),
                    actualRinger = actualRinger,
                    actualFilter = actualFilter,
                    callerSource = callerSource,
                    extra = null
                )
            }

            val actual = getCurrentMode(appCtx)
            ScreenMonitorService.syncNotification()
            ModeGuardWidgetProvider.refreshAll(appCtx)
            onSettled?.invoke(actual, matched)
        }, VERIFY_DELAY_MS)
    }

    private fun finishWithFailure(
        appCtx: Context,
        nm: NotificationManager,
        am: AudioManager,
        target: GuardMode,
        reason: ModeSwitchFailure,
        callerSource: String,
        token: Int,
        extra: String?,
        onSettled: ((GuardMode, Boolean) -> Unit)?
    ) {
        synchronized(writeLock) {
            if (switchToken.get() != token) return
            activeOnCancelled = null
            switchCooldownUntilElapsedMs = 0L
            activeRequestedMode = null
        }
        val actual = getCurrentMode(appCtx)
        recordFailure(
            appCtx = appCtx,
            target = target,
            reason = reason,
            actual = actual,
            actualRinger = am.ringerMode,
            actualFilter = nm.currentInterruptionFilter,
            callerSource = callerSource,
            extra = extra
        )
        ScreenMonitorService.syncNotification()
        ModeGuardWidgetProvider.refreshAll(appCtx)
        onSettled?.invoke(actual, false)
    }

    private fun handleSecurityException(
        appCtx: Context,
        nm: NotificationManager,
        am: AudioManager,
        target: GuardMode,
        callerSource: String,
        token: Int,
        e: SecurityException,
        onSettled: ((GuardMode, Boolean) -> Unit)?
    ) {
        ObservabilityManager.recordNonFatal(appCtx, "mode_switch_sec", e, "target=$target caller=$callerSource")
        finishWithFailure(
            appCtx = appCtx,
            nm = nm,
            am = am,
            target = target,
            reason = ModeSwitchFailure.SECURITY_EXCEPTION,
            callerSource = callerSource,
            token = token,
            extra = e.message ?: e.javaClass.simpleName,
            onSettled = onSettled
        )
    }

    private fun recordFailure(
        appCtx: Context,
        target: GuardMode,
        reason: ModeSwitchFailure,
        actual: GuardMode,
        actualRinger: Int,
        actualFilter: Int,
        callerSource: String,
        extra: String?
    ) {
        val reasonText = if (!extra.isNullOrBlank()) "$reason($extra)" else reason.name
        val detail = "FAIL reason=$reasonText wanted=$target actual=$actual | ${describeState(appCtx)}"
        AppPrefs.recordModeSwitchDiagnostic(appCtx, detail)
        AppPrefs.recordTrigger(appCtx, "Mode failed ($reason): $target -> $actual")
        logModeSync(
            appCtx = appCtx,
            event = "REVERT_OR_FAIL",
            requestedMode = target,
            actualRinger = actualRinger,
            actualFilter = actualFilter,
            callerSource = callerSource,
            revertReason = reasonText
        )
    }

    private fun logModeSync(
        appCtx: Context,
        event: String,
        requestedMode: GuardMode?,
        actualRinger: Int,
        actualFilter: Int,
        callerSource: String,
        revertReason: String
    ) {
        val msg = "event=$event requestedMode=${requestedMode?.name ?: "NONE"} " +
            "actualAudioRingerMode=${ringerName(actualRinger)}($actualRinger) " +
            "actualInterruptionFilter=${filterName(actualFilter)}($actualFilter) " +
            "callerSource=$callerSource revertReason=$revertReason"
        if (revertReason == "NONE") {
            Log.i(LOG_TAG, msg)
        } else {
            Log.w(LOG_TAG, msg)
        }
        ObservabilityManager.breadcrumb(appCtx, LOG_TAG, msg)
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
