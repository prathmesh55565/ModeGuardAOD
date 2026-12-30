package com.modeguard.aod.core

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.modeguard.aod.data.AppPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class GuardMode {
    RING,
    VIBRATE,
    SILENT,
    TOTAL_DND
}

enum class ModeFailureReason {
    NONE,
    DND_ACCESS_DENIED,
    SECURITY_EXCEPTION,
    DND_FILTER_STUCK,
    OEM_FORCED_VIBRATE,
    OEM_REVERT,
    CANCELLED
}

data class ModeApplyResult(
    val appliedMode: GuardMode,
    val verified: Boolean,
    val reason: ModeFailureReason,
    val detail: String = "",
    val actualRinger: Int = -1,
    val actualFilter: Int = -1
)

data class ModeSnapshot(
    val mode: GuardMode,
    val isDnd: Boolean,
    val updatedAtMs: Long,
    val source: String,
    val lastError: String? = null,
    val actualRinger: Int = AudioManager.RINGER_MODE_NORMAL,
    val actualFilter: Int = NotificationManager.INTERRUPTION_FILTER_ALL
)

/**
 * Single atomic owner of OS ringer and Do Not Disturb state for ModeGuard AOD.
 *
 * Guarantees:
 * - Only class in the codebase permitted to call setRingerMode / setInterruptionFilter.
 * - Serialized single-thread executor + Mutex + AtomicLong epoch so stale transitions never overwrite newer ones.
 * - 900ms self-echo suppression window ignoring intermediate RINGER_MODE_CHANGED / INTERRUPTION_FILTER_CHANGED broadcasts.
 * - Deterministic OS sequencing with a single read-back verification (zero retry storms).
 * - Single StateFlow<ModeSnapshot> consumed by HomeFragment, AodModeOverlayActivity, Widget, and Foreground Notification.
 */
object RingerModeController {

    const val LOG_TAG = "ModeGuardModeSync"
    const val SELF_ECHO_SUPPRESSION_MS = 900L
    const val FILTER_TO_RINGER_DELAY_MS = 160L
    const val DND_CLEAR_TIMEOUT_MS = 500L
    const val BRIDGE_NORMAL_DELAY_MS = 120L
    const val BRIDGE_NORMAL_TIMEOUT_MS = 500L
    const val BRIDGE_SETTLE_MARGIN_MS = 40L
    const val STATE_POLL_INTERVAL_MS = 40L
    const val SETTLE_VERIFY_DELAY_MS = 320L
    const val POST_VERIFY_RECONCILE_MS = 950L

    private val singleThreadExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ModeGuard-RingerWriter").apply { isDaemon = true }
    }
    private val controllerDispatcher = singleThreadExecutor.asCoroutineDispatcher()
    private val controllerScope = CoroutineScope(SupervisorJob() + controllerDispatcher)
    private val writeMutex = Mutex()
    private val epochCounter = AtomicLong(0L)
    private val observerRegistered = AtomicBoolean(false)

    @Volatile
    private var lastAppliedAtElapsedMs: Long = 0L

    @Volatile
    private var lastTargetMode: GuardMode? = null

    @Volatile
    private var writeInFlight: Boolean = false

    @Volatile
    private var onSnapshotUpdated: ((Context, ModeSnapshot) -> Unit)? = null

    private val _modeState = MutableStateFlow(
        ModeSnapshot(
            mode = GuardMode.RING,
            isDnd = false,
            updatedAtMs = 0L,
            source = "init"
        )
    )
    val modeState: StateFlow<ModeSnapshot> = _modeState.asStateFlow()

    val currentSnapshot: ModeSnapshot
        get() = _modeState.value

    private val systemModeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action ?: return
            if (action != AudioManager.RINGER_MODE_CHANGED_ACTION &&
                action != NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED
            ) {
                return
            }
            val appCtx = context.applicationContext
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val actualRinger = am.ringerMode
            val actualFilter = nm.currentInterruptionFilter
            val snap = _modeState.value
            val matchesCurrent = actualRinger == snap.actualRinger && actualFilter == snap.actualFilter
            val nowElapsed = SystemClock.elapsedRealtime()

            // Suppress echoes while a write is actively in-flight OR when the broadcast matches
            // the snapshot we just verified inside the 900ms window. Never suppress a post-write
            // OS revert that contradicts our verified snapshot (e.g. SILENT snapped back to VIBRATE).
            if (shouldSuppressBroadcast(nowElapsed, lastAppliedAtElapsedMs, writeInFlight, matchesCurrent)) {
                logModeSync(
                    appCtx = appCtx,
                    source = "os_broadcast",
                    requested = lastTargetMode?.name ?: "NONE",
                    actualRinger = actualRinger,
                    actualFilter = actualFilter,
                    error = "SELF_ECHO_SUPPRESSED"
                )
                return
            }

            val wasRecent = isWithinSelfEchoWindow(nowElapsed)
            val sourceTag = if (wasRecent && !matchesCurrent) "os_revert" else "os_broadcast"
            val snapshot = refreshSnapshot(appCtx, source = sourceTag)
            if (wasRecent && !matchesCurrent) {
                val msg = "REVERTED_AFTER_WRITE wanted=${lastTargetMode?.name ?: "NONE"} actual=${snapshot.mode} | ${describeState(appCtx)}"
                AppPrefs.recordModeSwitchDiagnostic(appCtx, msg)
                logModeSync(
                    appCtx = appCtx,
                    source = sourceTag,
                    requested = lastTargetMode?.name ?: "NONE",
                    actualRinger = actualRinger,
                    actualFilter = actualFilter,
                    error = "OS_REVERT_DETECTED"
                )
            }
            onSnapshotUpdated?.invoke(appCtx, snapshot)
        }
    }

    /**
     * Installs an optional external sink (e.g. widget refresh) invoked on OS broadcast or verified writes,
     * keeping RingerModeController decoupled from Android UI/widget internals.
     */
    fun setSnapshotListener(listener: ((Context, ModeSnapshot) -> Unit)?) {
        onSnapshotUpdated = listener
    }

    /**
     * Registers the single app-wide RINGER_MODE_CHANGED / INTERRUPTION_FILTER_CHANGED observer
     * and hydrates the initial ModeSnapshot from real OS state.
     */
    fun ensureInitialized(context: Context): ModeSnapshot {
        val appCtx = context.applicationContext
        if (observerRegistered.compareAndSet(false, true)) {
            val filter = IntentFilter().apply {
                addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            }
            try {
                ContextCompat.registerReceiver(
                    appCtx,
                    systemModeReceiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
            } catch (e: Exception) {
                observerRegistered.set(false)
                Log.w(LOG_TAG, "Failed to register system mode receiver: ${e.javaClass.simpleName}")
                ObservabilityManager.recordNonFatal(appCtx, "mode_receiver_register", e)
            }
        }
        return refreshSnapshot(appCtx, source = "init")
    }

    /**
     * Non-mutating read-back of actual OS ringer/DND state, updating the single StateFlow<ModeSnapshot>.
     */
    fun refreshSnapshot(context: Context, source: String = "refresh"): ModeSnapshot {
        val appCtx = context.applicationContext
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val filter = nm.currentInterruptionFilter
        val ringer = am.ringerMode

        cacheNormalRingVolume(appCtx, am, ringer)

        // Clear stale local totalSilentDnd flag only when OS is genuinely out of DND and outside echo suppression.
        val savedPrev = AppPrefs.getSavedPreviousFilter(appCtx)
        if ((filter == NotificationManager.INTERRUPTION_FILTER_ALL ||
                filter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN) &&
            AppPrefs.isTotalSilentDnd(appCtx) &&
            savedPrev == AppPrefs.NO_SAVED_FILTER &&
            !isWithinSelfEchoWindow()
        ) {
            AppPrefs.setTotalSilentDnd(appCtx, false)
        }

        val mode = deriveModeFromOsState(
            interruptionFilter = filter,
            ringerMode = ringer,
            totalSilentFlag = AppPrefs.isTotalSilentDnd(appCtx),
            savedPreviousFilter = savedPrev
        )
        val snapshot = ModeSnapshot(
            mode = mode,
            isDnd = mode == GuardMode.TOTAL_DND || isSystemDndFilterOn(filter),
            updatedAtMs = System.currentTimeMillis(),
            source = source,
            lastError = null,
            actualRinger = ringer,
            actualFilter = filter
        )
        _modeState.value = snapshot
        return snapshot
    }

    fun getCurrentMode(context: Context): GuardMode = refreshSnapshot(context, source = "read").mode

    fun isSystemDndActive(context: Context): Boolean {
        val nm = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return isSystemDndFilterOn(nm.currentInterruptionFilter)
    }

    fun requiresDndPolicy(
        targetMode: GuardMode,
        currentFilter: Int,
        currentRinger: Int
    ): Boolean = targetMode == GuardMode.TOTAL_DND ||
        targetMode == GuardMode.SILENT ||
        isSystemDndFilterOn(currentFilter) ||
        currentRinger == AudioManager.RINGER_MODE_SILENT

    fun needsDndAccessNow(context: Context, targetMode: GuardMode): Boolean {
        val appCtx = context.applicationContext
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.isNotificationPolicyAccessGranted) return false
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return requiresDndPolicy(targetMode, nm.currentInterruptionFilter, am.ringerMode)
    }

    /**
     * Pure helper verifying whether actual OS interruptionFilter + ringerMode match targetMode.
     */
    fun matchesTargetState(
        interruptionFilter: Int,
        ringerMode: Int,
        target: GuardMode,
        totalSilentFlag: Boolean
    ): Boolean = when (target) {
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
            // OEM ROMs (MIUI/HyperOS/Samsung) may map RINGER_MODE_SILENT -> INTERRUPTION_FILTER_PRIORITY.
            ringerMode == AudioManager.RINGER_MODE_SILENT &&
                interruptionFilter != NotificationManager.INTERRUPTION_FILTER_NONE &&
                interruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALARMS
    }

    /**
     * Pure classifier distinguishing OEM-forced VIBRATE, stuck DND filters, and generic OEM reverts.
     */
    fun classifySwitchOutcome(
        target: GuardMode,
        interruptionFilter: Int,
        ringerMode: Int,
        totalSilentFlag: Boolean,
        modeRingerSetting: Int = -1
    ): ModeFailureReason {
        if (target == GuardMode.SILENT &&
            ringerMode == AudioManager.RINGER_MODE_SILENT &&
            modeRingerSetting == AudioManager.RINGER_MODE_VIBRATE
        ) {
            return ModeFailureReason.OEM_FORCED_VIBRATE
        }
        if (matchesTargetState(interruptionFilter, ringerMode, target, totalSilentFlag)) {
            return ModeFailureReason.NONE
        }
        return when {
            target == GuardMode.TOTAL_DND -> ModeFailureReason.DND_FILTER_STUCK
            (target == GuardMode.RING || target == GuardMode.VIBRATE) &&
                isSystemDndFilterOn(interruptionFilter) -> ModeFailureReason.DND_FILTER_STUCK
            target == GuardMode.SILENT &&
                (interruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE ||
                    interruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALARMS) ->
                ModeFailureReason.DND_FILTER_STUCK
            target == GuardMode.SILENT && ringerMode == AudioManager.RINGER_MODE_VIBRATE ->
                ModeFailureReason.OEM_FORCED_VIBRATE
            else -> ModeFailureReason.OEM_REVERT
        }
    }

    /**
     * Pure check determining whether INTERRUPTION_FILTER_ALL must be restored BEFORE touching ringerMode.
     * Preserves OEM PRIORITY mapping when already in SILENT.
     */
    fun shouldClearDndBeforeRinger(
        target: GuardMode,
        interruptionFilter: Int,
        currentRingerMode: Int = AudioManager.RINGER_MODE_NORMAL
    ): Boolean = when (target) {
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

    fun isSystemDndFilterOn(interruptionFilter: Int): Boolean =
        interruptionFilter == NotificationManager.INTERRUPTION_FILTER_PRIORITY ||
            interruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE ||
            interruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALARMS

    fun deriveModeFromOsState(
        interruptionFilter: Int,
        ringerMode: Int,
        totalSilentFlag: Boolean,
        savedPreviousFilter: Int
    ): GuardMode {
        if (interruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE) {
            return GuardMode.TOTAL_DND
        }
        if (interruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALARMS && totalSilentFlag) {
            return GuardMode.TOTAL_DND
        }
        if (savedPreviousFilter == NotificationManager.INTERRUPTION_FILTER_NONE) {
            return GuardMode.TOTAL_DND
        }
        return when (ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> GuardMode.SILENT
            AudioManager.RINGER_MODE_VIBRATE -> GuardMode.VIBRATE
            else -> GuardMode.RING
        }
    }

    /**
     * Pure contradiction-aware self-echo suppression check:
     * - Always suppress intermediate echoes while a controller write is actively in flight (within 900ms).
     * - After the write + settle verification completes, only suppress broadcasts that MATCH the
     *   verified snapshot; allow contradicting broadcasts (e.g. OS reverting SILENT -> VIBRATE) through.
     */
    fun shouldSuppressBroadcast(
        nowElapsedMs: Long,
        lastAppliedElapsedMs: Long,
        writeInFlight: Boolean,
        matchesCurrentSnapshot: Boolean,
        windowMs: Long = SELF_ECHO_SUPPRESSION_MS
    ): Boolean {
        if (!isWithinSelfEchoWindow(nowElapsedMs, lastAppliedElapsedMs, windowMs)) return false
        return writeInFlight || matchesCurrentSnapshot
    }

    /**
     * Pure check for AOSP ZenModeHelper.onSetRingerModeExternal() quirk:
     * when ringerModeInternal is RINGER_MODE_VIBRATE, calling setRingerMode(RINGER_MODE_SILENT)
     * directly updates ringerModeExternal to SILENT while returning ringerModeInternal = VIBRATE.
     * Bridging briefly via RINGER_MODE_NORMAL (only when AudioManager.mode == MODE_NORMAL) clears
     * isVibrate so both external and internal ringer modes land cleanly on SILENT.
     */
    fun needsNormalBridgeForSilent(
        targetMode: GuardMode,
        currentRinger: Int,
        modeRingerSetting: Int,
        audioMode: Int = AudioManager.MODE_NORMAL
    ): Boolean {
        if (targetMode != GuardMode.SILENT) return false
        if (audioMode != AudioManager.MODE_NORMAL) return false
        if (currentRinger == AudioManager.RINGER_MODE_VIBRATE) return true
        return currentRinger == AudioManager.RINGER_MODE_SILENT &&
            modeRingerSetting == AudioManager.RINGER_MODE_VIBRATE
    }

    /**
     * Pure 900ms self-echo suppression check.
     */
    fun isWithinSelfEchoWindow(
        nowElapsedMs: Long,
        lastAppliedElapsedMs: Long,
        windowMs: Long = SELF_ECHO_SUPPRESSION_MS
    ): Boolean = lastAppliedElapsedMs > 0L && (nowElapsedMs - lastAppliedElapsedMs) in 0L until windowMs

    fun isWithinSelfEchoWindow(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Boolean =
        isWithinSelfEchoWindow(nowElapsedMs, lastAppliedAtElapsedMs, SELF_ECHO_SUPPRESSION_MS)

    fun shouldIgnoreSystemCallback(
        source: String,
        context: Context? = null,
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ): Boolean {
        val suppressed = isWithinSelfEchoWindow(nowElapsedMs)
        if (suppressed && context != null) {
            val appCtx = context.applicationContext
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            logModeSync(
                appCtx = appCtx,
                source = source,
                requested = lastTargetMode?.name ?: "NONE",
                actualRinger = am.ringerMode,
                actualFilter = nm.currentInterruptionFilter,
                error = "SELF_ECHO_SUPPRESSED"
            )
        }
        return suppressed
    }

    /**
     * Deterministic, serialized, single-writer OS mode switch with single read-back verification.
     *
     * Any older in-flight switch superseded by a newer epoch returns CANCELLED without mutating state.
     */
    suspend fun applyMode(
        context: Context,
        targetMode: GuardMode,
        source: String
    ): ModeApplyResult {
        val appCtx = context.applicationContext
        val myEpoch = epochCounter.incrementAndGet()

        return withContext(controllerDispatcher) {
            ensureObserverOnly(appCtx)

            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

            writeMutex.withLock {
                if (epochCounter.get() != myEpoch) {
                    return@withLock cancelledResult(am, nm, targetMode, source, appCtx)
                }

                val initialFilter = nm.currentInterruptionFilter
                val initialRinger = am.ringerMode

                if (requiresDndPolicy(targetMode, initialFilter, initialRinger) &&
                    !nm.isNotificationPolicyAccessGranted
                ) {
                    return@withLock failWithoutRetry(
                        appCtx = appCtx,
                        nm = nm,
                        am = am,
                        targetMode = targetMode,
                        reason = ModeFailureReason.DND_ACCESS_DENIED,
                        detail = "missing ACCESS_NOTIFICATION_POLICY",
                        source = source
                    )
                }

                cacheNormalRingVolume(appCtx, am, initialRinger)

                writeInFlight = true
                // Stamp self-echo suppression immediately before the first OS write.
                markControllerWrite(targetMode)

                try {
                    try {
                        when (targetMode) {
                            GuardMode.TOTAL_DND -> {
                                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)
                            }

                            GuardMode.SILENT -> {
                                if (shouldClearDndBeforeRinger(targetMode, initialFilter, initialRinger)) {
                                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                                    awaitOsCondition(DND_CLEAR_TIMEOUT_MS, myEpoch) {
                                        !isSystemDndFilterOn(nm.currentInterruptionFilter)
                                    }
                                    if (epochCounter.get() != myEpoch) {
                                        return@withLock cancelledResult(am, nm, targetMode, source, appCtx)
                                    }
                                    if (!nm.isNotificationPolicyAccessGranted) {
                                        return@withLock failWithoutRetry(
                                            appCtx = appCtx,
                                            nm = nm,
                                            am = am,
                                            targetMode = targetMode,
                                            reason = ModeFailureReason.DND_ACCESS_DENIED,
                                            detail = "DND access revoked after clearing filter",
                                            source = source
                                        )
                                    }
                                    markControllerWrite(targetMode)
                                }
                                val ringerBeforeSilent = am.ringerMode
                                val modeRingerSetting = readModeRingerSetting(appCtx)
                                val audioMode = safeInt { am.mode }.takeIf { it >= 0 }
                                    ?: AudioManager.MODE_NORMAL
                                if (needsNormalBridgeForSilent(
                                        targetMode = targetMode,
                                        currentRinger = ringerBeforeSilent,
                                        modeRingerSetting = modeRingerSetting,
                                        audioMode = audioMode
                                    )
                                ) {
                                    // Step through NORMAL until AudioService actually commits NORMAL
                                    // (avoiding blind 120ms races where ZenModeHelper still sees isVibrate=true).
                                    am.ringerMode = AudioManager.RINGER_MODE_NORMAL
                                    val normalSettled = awaitOsCondition(BRIDGE_NORMAL_TIMEOUT_MS, myEpoch) {
                                        am.ringerMode == AudioManager.RINGER_MODE_NORMAL &&
                                            readModeRingerSetting(appCtx) != AudioManager.RINGER_MODE_VIBRATE
                                    }
                                    if (epochCounter.get() != myEpoch) {
                                        return@withLock cancelledResult(am, nm, targetMode, source, appCtx)
                                    }
                                    logModeSync(
                                        appCtx = appCtx,
                                        source = source,
                                        requested = "SILENT_BRIDGE_NORMAL",
                                        actualRinger = am.ringerMode,
                                        actualFilter = nm.currentInterruptionFilter,
                                        error = if (normalSettled) "NONE" else "BRIDGE_WAIT_TIMEOUT"
                                    )
                                    delay(BRIDGE_SETTLE_MARGIN_MS)
                                    if (epochCounter.get() != myEpoch) {
                                        return@withLock cancelledResult(am, nm, targetMode, source, appCtx)
                                    }
                                    markControllerWrite(targetMode)
                                } else if (ringerBeforeSilent == AudioManager.RINGER_MODE_NORMAL &&
                                    modeRingerSetting == AudioManager.RINGER_MODE_VIBRATE
                                ) {
                                    // Previous NORMAL transition is still propagating internally; wait briefly.
                                    awaitOsCondition(BRIDGE_NORMAL_TIMEOUT_MS, myEpoch) {
                                        readModeRingerSetting(appCtx) != AudioManager.RINGER_MODE_VIBRATE
                                    }
                                    if (epochCounter.get() != myEpoch) {
                                        return@withLock cancelledResult(am, nm, targetMode, source, appCtx)
                                    }
                                    markControllerWrite(targetMode)
                                }
                                am.ringerMode = AudioManager.RINGER_MODE_SILENT
                            }

                            GuardMode.VIBRATE -> {
                                if (shouldClearDndBeforeRinger(targetMode, initialFilter, initialRinger)) {
                                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                                    awaitOsCondition(DND_CLEAR_TIMEOUT_MS, myEpoch) {
                                        !isSystemDndFilterOn(nm.currentInterruptionFilter)
                                    }
                                    if (epochCounter.get() != myEpoch) {
                                        return@withLock cancelledResult(am, nm, targetMode, source, appCtx)
                                    }
                                    markControllerWrite(targetMode)
                                }
                                am.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                            }

                            GuardMode.RING -> {
                                if (shouldClearDndBeforeRinger(targetMode, initialFilter, initialRinger)) {
                                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                                    awaitOsCondition(DND_CLEAR_TIMEOUT_MS, myEpoch) {
                                        !isSystemDndFilterOn(nm.currentInterruptionFilter)
                                    }
                                    if (epochCounter.get() != myEpoch) {
                                        return@withLock cancelledResult(am, nm, targetMode, source, appCtx)
                                    }
                                    markControllerWrite(targetMode)
                                }
                                am.ringerMode = AudioManager.RINGER_MODE_NORMAL
                                restoreRingVolumeIfNeeded(appCtx, am)
                            }
                        }
                    } catch (e: SecurityException) {
                        ObservabilityManager.recordNonFatal(
                            appCtx,
                            "mode_switch_sec",
                            e,
                            "target=$targetMode source=$source"
                        )
                        return@withLock failWithoutRetry(
                            appCtx = appCtx,
                            nm = nm,
                            am = am,
                            targetMode = targetMode,
                            reason = ModeFailureReason.SECURITY_EXCEPTION,
                            detail = e.message ?: e.javaClass.simpleName,
                            source = source
                        )
                    }

                    // Single settle wait + single read-back verification (no retry loop).
                    delay(SETTLE_VERIFY_DELAY_MS)
                    if (epochCounter.get() != myEpoch) {
                        return@withLock cancelledResult(am, nm, targetMode, source, appCtx)
                    }

                    val actualFilter = nm.currentInterruptionFilter
                    val actualRinger = am.ringerMode
                    val actualModeRinger = readModeRingerSetting(appCtx)
                    val isTotalTarget = targetMode == GuardMode.TOTAL_DND
                    val reason = classifySwitchOutcome(
                        target = targetMode,
                        interruptionFilter = actualFilter,
                        ringerMode = actualRinger,
                        totalSilentFlag = isTotalTarget,
                        modeRingerSetting = actualModeRinger
                    )
                    val verified = reason == ModeFailureReason.NONE

                    if (verified) {
                        AppPrefs.setSavedPreviousFilter(appCtx, AppPrefs.NO_SAVED_FILTER)
                        AppPrefs.setTotalSilentDnd(appCtx, isTotalTarget)
                        AppPrefs.recordModeSwitchDiagnostic(appCtx, "OK $targetMode | ${describeState(appCtx)}")
                    } else if (isTotalTarget) {
                        AppPrefs.setTotalSilentDnd(appCtx, false)
                    }

                    val appliedMode = deriveModeFromOsState(
                        interruptionFilter = actualFilter,
                        ringerMode = actualRinger,
                        totalSilentFlag = if (verified) isTotalTarget else AppPrefs.isTotalSilentDnd(appCtx),
                        savedPreviousFilter = AppPrefs.getSavedPreviousFilter(appCtx)
                    )

                    val errorText = if (verified) {
                        null
                    } else {
                        when (reason) {
                            ModeFailureReason.OEM_FORCED_VIBRATE ->
                                "OEM forced VIBRATE instead of SILENT (policy/DND restriction)"
                            ModeFailureReason.DND_FILTER_STUCK ->
                                "System DND filter stayed ${filterName(actualFilter)}"
                            else ->
                                "OS reverted to ${ringerName(actualRinger)} / ${filterName(actualFilter)}"
                        }
                    }

                    if (!verified) {
                        AppPrefs.recordModeSwitchDiagnostic(
                            appCtx,
                            "FAIL $reason wanted=$targetMode actual=$appliedMode | ${describeState(appCtx)}"
                        )
                        AppPrefs.recordTrigger(appCtx, "Mode failed ($reason): $targetMode -> $appliedMode")
                    }

                    val snapshot = ModeSnapshot(
                        mode = appliedMode,
                        isDnd = appliedMode == GuardMode.TOTAL_DND || isSystemDndFilterOn(actualFilter),
                        updatedAtMs = System.currentTimeMillis(),
                        source = source,
                        lastError = errorText,
                        actualRinger = actualRinger,
                        actualFilter = actualFilter
                    )
                    _modeState.value = snapshot
                    onSnapshotUpdated?.invoke(appCtx, snapshot)

                    logModeSync(
                        appCtx = appCtx,
                        source = source,
                        requested = targetMode.name,
                        actualRinger = actualRinger,
                        actualFilter = actualFilter,
                        error = if (verified) "NONE" else "${reason.name}: $errorText"
                    )

                    if (verified) {
                        schedulePostVerifyReconcile(appCtx, myEpoch, targetMode, actualRinger, actualFilter)
                    }

                    ModeApplyResult(
                        appliedMode = appliedMode,
                        verified = verified,
                        reason = reason,
                        detail = errorText.orEmpty(),
                        actualRinger = actualRinger,
                        actualFilter = actualFilter
                    )
                } finally {
                    writeInFlight = false
                }
            }
        }
    }

    /**
     * Single read-only reconciliation check after the echo window to catch silent OEM reverts
     * (e.g. Nothing OS reverting SILENT -> VIBRATE without firing a broadcast). Never retries writes.
     */
    private fun schedulePostVerifyReconcile(
        appCtx: Context,
        expectedEpoch: Long,
        expectedTarget: GuardMode,
        expectedRinger: Int,
        expectedFilter: Int
    ) {
        controllerScope.launch {
            delay(POST_VERIFY_RECONCILE_MS)
            if (epochCounter.get() != expectedEpoch) return@launch
            if (writeInFlight) return@launch

            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val actualFilter = nm.currentInterruptionFilter
            val actualRinger = am.ringerMode

            if (actualRinger != expectedRinger || actualFilter != expectedFilter) {
                val snapshot = refreshSnapshot(appCtx, source = "post_verify_drift")
                AppPrefs.recordModeSwitchDiagnostic(
                    appCtx,
                    "DRIFT wanted=$expectedTarget actual=${snapshot.mode} | ${describeState(appCtx)}"
                )
                logModeSync(
                    appCtx = appCtx,
                    source = "post_verify_drift",
                    requested = expectedTarget.name,
                    actualRinger = actualRinger,
                    actualFilter = actualFilter,
                    error = "POST_VERIFY_DRIFT"
                )
                onSnapshotUpdated?.invoke(appCtx, snapshot)
            }
        }
    }

    /**
     * Temporarily lifts INTERRUPTION_FILTER_NONE during an active VIP breakthrough call,
     * routed through the same single-writer lock & self-echo suppression window.
     */
    fun liftTotalDndForVip(
        context: Context,
        source: String = "vip_alert",
        onLifted: (() -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        val myEpoch = epochCounter.incrementAndGet()
        controllerScope.launch {
            writeMutex.withLock {
                if (epochCounter.get() != myEpoch) return@withLock
                val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (!nm.isNotificationPolicyAccessGranted) return@withLock
                if (nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_NONE) return@withLock

                AppPrefs.setSavedPreviousFilter(appCtx, NotificationManager.INTERRUPTION_FILTER_NONE)
                writeInFlight = true
                markControllerWrite(GuardMode.RING)
                try {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    logModeSync(
                        appCtx = appCtx,
                        source = source,
                        requested = "VIP_LIFT_DND",
                        actualRinger = am.ringerMode,
                        actualFilter = nm.currentInterruptionFilter,
                        error = "NONE"
                    )
                    onLifted?.invoke()
                } catch (e: SecurityException) {
                    ObservabilityManager.recordNonFatal(appCtx, "vip_lift_dnd", e)
                } finally {
                    writeInFlight = false
                }
            }
        }
    }

    /**
     * Restores the previously lifted DND interruption filter after a VIP breakthrough call ends.
     */
    fun restoreDndAfterVip(context: Context, source: String = "vip_alert_stop") {
        val appCtx = context.applicationContext
        val prevFilter = AppPrefs.getSavedPreviousFilter(appCtx)
        if (prevFilter == AppPrefs.NO_SAVED_FILTER) return

        val myEpoch = epochCounter.incrementAndGet()
        controllerScope.launch {
            writeMutex.withLock {
                if (epochCounter.get() != myEpoch) return@withLock
                val stored = AppPrefs.getSavedPreviousFilter(appCtx)
                if (stored == AppPrefs.NO_SAVED_FILTER) return@withLock

                val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                if (!nm.isNotificationPolicyAccessGranted) {
                    AppPrefs.setSavedPreviousFilter(appCtx, AppPrefs.NO_SAVED_FILTER)
                    return@withLock
                }

                writeInFlight = true
                markControllerWrite(
                    if (stored == NotificationManager.INTERRUPTION_FILTER_NONE) GuardMode.TOTAL_DND
                    else _modeState.value.mode
                )
                try {
                    nm.setInterruptionFilter(stored)
                    AppPrefs.setSavedPreviousFilter(appCtx, AppPrefs.NO_SAVED_FILTER)
                    val snapshot = refreshSnapshot(appCtx, source = source)
                    onSnapshotUpdated?.invoke(appCtx, snapshot)
                    logModeSync(
                        appCtx = appCtx,
                        source = source,
                        requested = "VIP_RESTORE_${filterName(stored)}",
                        actualRinger = am.ringerMode,
                        actualFilter = nm.currentInterruptionFilter,
                        error = "NONE"
                    )
                } catch (e: SecurityException) {
                    ObservabilityManager.recordNonFatal(appCtx, "vip_restore_dnd", e)
                } finally {
                    writeInFlight = false
                }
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

    fun describeState(context: Context): String {
        val appCtx = context.applicationContext
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val filter = nm.currentInterruptionFilter
        val ringer = am.ringerMode
        val modeRinger = safeInt { Settings.Global.getInt(appCtx.contentResolver, "mode_ringer", -1) }
        val zenMode = safeInt { Settings.Global.getInt(appCtx.contentResolver, "zen_mode", -1) }
        val ringVol = safeInt { am.getStreamVolume(AudioManager.STREAM_RING) }
        val ringMax = safeInt { am.getStreamMaxVolume(AudioManager.STREAM_RING) }
        val muted = safeBool { am.isStreamMute(AudioManager.STREAM_RING) }
        val volFixed = safeBool { am.isVolumeFixed }
        val dndOk = nm.isNotificationPolicyAccessGranted
        return "filter=${filterName(filter)}($filter) ringer=${ringerName(ringer)}($ringer) " +
            "mode_ringer=$modeRinger zen=$zenMode ring=$ringVol/$ringMax muted=$muted dnd=$dndOk fixed=$volFixed"
    }

    private fun ensureObserverOnly(appCtx: Context) {
        if (observerRegistered.compareAndSet(false, true)) {
            val filter = IntentFilter().apply {
                addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            }
            try {
                ContextCompat.registerReceiver(
                    appCtx,
                    systemModeReceiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
            } catch (e: Exception) {
                observerRegistered.set(false)
                ObservabilityManager.recordNonFatal(appCtx, "mode_receiver_register", e)
            }
        }
    }

    private fun markControllerWrite(targetMode: GuardMode) {
        lastAppliedAtElapsedMs = SystemClock.elapsedRealtime()
        lastTargetMode = targetMode
    }

    private fun failWithoutRetry(
        appCtx: Context,
        nm: NotificationManager,
        am: AudioManager,
        targetMode: GuardMode,
        reason: ModeFailureReason,
        detail: String,
        source: String
    ): ModeApplyResult {
        val actualFilter = nm.currentInterruptionFilter
        val actualRinger = am.ringerMode
        val actualMode = deriveModeFromOsState(
            interruptionFilter = actualFilter,
            ringerMode = actualRinger,
            totalSilentFlag = AppPrefs.isTotalSilentDnd(appCtx),
            savedPreviousFilter = AppPrefs.getSavedPreviousFilter(appCtx)
        )
        val snapshot = ModeSnapshot(
            mode = actualMode,
            isDnd = actualMode == GuardMode.TOTAL_DND || isSystemDndFilterOn(actualFilter),
            updatedAtMs = System.currentTimeMillis(),
            source = source,
            lastError = "${reason.name}: $detail",
            actualRinger = actualRinger,
            actualFilter = actualFilter
        )
        _modeState.value = snapshot
        onSnapshotUpdated?.invoke(appCtx, snapshot)

        AppPrefs.recordModeSwitchDiagnostic(
            appCtx,
            "FAIL $reason($detail) wanted=$targetMode actual=$actualMode | ${describeState(appCtx)}"
        )
        AppPrefs.recordTrigger(appCtx, "Mode failed ($reason): $targetMode -> $actualMode")
        logModeSync(
            appCtx = appCtx,
            source = source,
            requested = targetMode.name,
            actualRinger = actualRinger,
            actualFilter = actualFilter,
            error = "${reason.name}: $detail"
        )
        return ModeApplyResult(
            appliedMode = actualMode,
            verified = false,
            reason = reason,
            detail = detail,
            actualRinger = actualRinger,
            actualFilter = actualFilter
        )
    }

    private fun cancelledResult(
        am: AudioManager,
        nm: NotificationManager,
        targetMode: GuardMode,
        source: String,
        appCtx: Context
    ): ModeApplyResult {
        val actualRinger = am.ringerMode
        val actualFilter = nm.currentInterruptionFilter
        logModeSync(
            appCtx = appCtx,
            source = source,
            requested = targetMode.name,
            actualRinger = actualRinger,
            actualFilter = actualFilter,
            error = "CANCELLED_STALE_EPOCH"
        )
        return ModeApplyResult(
            appliedMode = _modeState.value.mode,
            verified = false,
            reason = ModeFailureReason.CANCELLED,
            detail = "Superseded by newer mode request",
            actualRinger = actualRinger,
            actualFilter = actualFilter
        )
    }

    private fun cacheNormalRingVolume(appCtx: Context, am: AudioManager, ringer: Int) {
        if (ringer != AudioManager.RINGER_MODE_NORMAL) return
        val vol = safeInt { am.getStreamVolume(AudioManager.STREAM_RING) }
        if (vol > 0 && vol != AppPrefs.getSavedRingVolume(appCtx)) {
            AppPrefs.setSavedRingVolume(appCtx, vol)
        }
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

    private fun logModeSync(
        appCtx: Context,
        source: String,
        requested: String,
        actualRinger: Int,
        actualFilter: Int,
        error: String
    ) {
        val msg = "source=$source requested=$requested " +
            "actualRinger=${ringerName(actualRinger)}($actualRinger) " +
            "actualFilter=${filterName(actualFilter)}($actualFilter) " +
            "error=$error"
        if (error == "NONE") {
            Log.i(LOG_TAG, msg)
        } else {
            Log.w(LOG_TAG, msg)
        }
        ObservabilityManager.breadcrumb(appCtx, LOG_TAG, msg)
    }

    private fun readModeRingerSetting(appCtx: Context): Int =
        safeInt { Settings.Global.getInt(appCtx.contentResolver, "mode_ringer", -1) }

    /**
     * Bounded state-confirmation wait (never retries OS writes): returns early as soon as
     * the OS reports the prerequisite transition settled, or false on timeout/stale epoch.
     */
    private suspend fun awaitOsCondition(
        timeoutMs: Long,
        expectedEpoch: Long,
        pollMs: Long = STATE_POLL_INTERVAL_MS,
        predicate: () -> Boolean
    ): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (epochCounter.get() != expectedEpoch) return false
            if (predicate()) return true
            delay(pollMs)
        }
        return epochCounter.get() == expectedEpoch && predicate()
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
