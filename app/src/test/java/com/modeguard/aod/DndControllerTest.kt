package com.modeguard.aod

import android.app.NotificationManager
import android.media.AudioManager
import com.modeguard.aod.core.GuardMode
import com.modeguard.aod.core.ModeFailureReason
import com.modeguard.aod.core.RingerModeController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DndControllerTest {

    @Test
    fun `ring and vibrate require DND filter off as well as ringer mode`() {
        assertTrue(
            RingerModeController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                target = GuardMode.RING,
                totalSilentFlag = false
            )
        )
        assertFalse(
            RingerModeController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_NONE,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                target = GuardMode.RING,
                totalSilentFlag = false
            )
        )
        assertFalse(
            RingerModeController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY,
                ringerMode = AudioManager.RINGER_MODE_VIBRATE,
                target = GuardMode.VIBRATE,
                totalSilentFlag = false
            )
        )
        assertTrue(
            RingerModeController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                ringerMode = AudioManager.RINGER_MODE_VIBRATE,
                target = GuardMode.VIBRATE,
                totalSilentFlag = false
            )
        )
    }

    @Test
    fun `silent accepts oem PRIORITY mapping but rejects NONE or VIBRATE`() {
        assertTrue(
            RingerModeController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                target = GuardMode.SILENT,
                totalSilentFlag = false
            )
        )
        assertTrue(
            RingerModeController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                target = GuardMode.SILENT,
                totalSilentFlag = false
            )
        )
        assertFalse(
            RingerModeController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_NONE,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                target = GuardMode.SILENT,
                totalSilentFlag = false
            )
        )
        assertFalse(
            RingerModeController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                ringerMode = AudioManager.RINGER_MODE_VIBRATE,
                target = GuardMode.SILENT,
                totalSilentFlag = false
            )
        )
    }

    @Test
    fun `total dnd matches NONE or ALARMS when explicitly flagged`() {
        assertTrue(
            RingerModeController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_NONE,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                target = GuardMode.TOTAL_DND,
                totalSilentFlag = true
            )
        )
        assertTrue(
            RingerModeController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALARMS,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                target = GuardMode.TOTAL_DND,
                totalSilentFlag = true
            )
        )
        assertFalse(
            RingerModeController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                target = GuardMode.TOTAL_DND,
                totalSilentFlag = true
            )
        )
    }

    @Test
    fun `silent rejects ALARMS and clears PRIORITY only when not already SILENT`() {
        assertFalse(
            RingerModeController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALARMS,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                target = GuardMode.SILENT,
                totalSilentFlag = false
            )
        )
        assertFalse(
            RingerModeController.shouldClearDndBeforeRinger(
                target = GuardMode.SILENT,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY,
                currentRingerMode = AudioManager.RINGER_MODE_SILENT
            )
        )
        assertTrue(
            RingerModeController.shouldClearDndBeforeRinger(
                target = GuardMode.SILENT,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY,
                currentRingerMode = AudioManager.RINGER_MODE_VIBRATE
            )
        )
        assertFalse(
            RingerModeController.shouldClearDndBeforeRinger(
                target = GuardMode.SILENT,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                currentRingerMode = AudioManager.RINGER_MODE_VIBRATE
            )
        )
        assertTrue(
            RingerModeController.shouldClearDndBeforeRinger(
                target = GuardMode.SILENT,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_NONE,
                currentRingerMode = AudioManager.RINGER_MODE_VIBRATE
            )
        )
        assertTrue(
            RingerModeController.shouldClearDndBeforeRinger(
                target = GuardMode.SILENT,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALARMS,
                currentRingerMode = AudioManager.RINGER_MODE_VIBRATE
            )
        )
        assertTrue(
            RingerModeController.shouldClearDndBeforeRinger(
                target = GuardMode.RING,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY
            )
        )
        assertFalse(
            RingerModeController.shouldClearDndBeforeRinger(
                target = GuardMode.VIBRATE,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_UNKNOWN
            )
        )
    }

    @Test
    fun `classifySwitchOutcome distinguishes NONE, DND_FILTER_STUCK, OEM_FORCED_VIBRATE, and OEM_REVERT`() {
        assertEquals(
            ModeFailureReason.NONE,
            RingerModeController.classifySwitchOutcome(
                target = GuardMode.SILENT,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                totalSilentFlag = false
            )
        )
        assertEquals(
            ModeFailureReason.OEM_FORCED_VIBRATE,
            RingerModeController.classifySwitchOutcome(
                target = GuardMode.SILENT,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                ringerMode = AudioManager.RINGER_MODE_VIBRATE,
                totalSilentFlag = false
            )
        )
        assertEquals(
            ModeFailureReason.OEM_FORCED_VIBRATE,
            RingerModeController.classifySwitchOutcome(
                target = GuardMode.SILENT,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                totalSilentFlag = false,
                modeRingerSetting = AudioManager.RINGER_MODE_VIBRATE
            )
        )
        assertEquals(
            ModeFailureReason.OEM_REVERT,
            RingerModeController.classifySwitchOutcome(
                target = GuardMode.SILENT,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                totalSilentFlag = false
            )
        )
        assertEquals(
            ModeFailureReason.DND_FILTER_STUCK,
            RingerModeController.classifySwitchOutcome(
                target = GuardMode.RING,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                totalSilentFlag = false
            )
        )
        assertEquals(
            ModeFailureReason.DND_FILTER_STUCK,
            RingerModeController.classifySwitchOutcome(
                target = GuardMode.TOTAL_DND,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                totalSilentFlag = true
            )
        )
    }

    @Test
    fun `unknown filter is not treated as active DND and names map cleanly`() {
        assertFalse(RingerModeController.isSystemDndFilterOn(NotificationManager.INTERRUPTION_FILTER_ALL))
        assertFalse(RingerModeController.isSystemDndFilterOn(NotificationManager.INTERRUPTION_FILTER_UNKNOWN))
        assertTrue(RingerModeController.isSystemDndFilterOn(NotificationManager.INTERRUPTION_FILTER_PRIORITY))
        assertTrue(RingerModeController.isSystemDndFilterOn(NotificationManager.INTERRUPTION_FILTER_NONE))
        assertTrue(RingerModeController.isSystemDndFilterOn(NotificationManager.INTERRUPTION_FILTER_ALARMS))

        assertTrue(
            RingerModeController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_UNKNOWN,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                target = GuardMode.RING,
                totalSilentFlag = false
            )
        )
        assertEquals("NONE", RingerModeController.filterName(NotificationManager.INTERRUPTION_FILTER_NONE))
        assertEquals("SILENT", RingerModeController.ringerName(AudioManager.RINGER_MODE_SILENT))
    }

    @Test
    fun `self-echo suppression window is 900ms and expires cleanly`() {
        val appliedAt = 10_000L
        assertEquals(900L, RingerModeController.SELF_ECHO_SUPPRESSION_MS)
        assertTrue(RingerModeController.isWithinSelfEchoWindow(appliedAt, appliedAt))
        assertTrue(RingerModeController.isWithinSelfEchoWindow(appliedAt + 450L, appliedAt))
        assertTrue(RingerModeController.isWithinSelfEchoWindow(appliedAt + 899L, appliedAt))
        assertFalse(RingerModeController.isWithinSelfEchoWindow(appliedAt + 900L, appliedAt))
        assertFalse(RingerModeController.isWithinSelfEchoWindow(appliedAt + 1_200L, appliedAt))
        assertFalse(RingerModeController.isWithinSelfEchoWindow(appliedAt, 0L))
    }

    @Test
    fun `shouldSuppressBroadcast suppresses in-flight or matching echoes but allows post-write reverts`() {
        val appliedAt = 10_000L
        // During active write inside 900ms: suppress even contradicting intermediate broadcasts.
        assertTrue(
            RingerModeController.shouldSuppressBroadcast(
                nowElapsedMs = appliedAt + 150L,
                lastAppliedElapsedMs = appliedAt,
                writeInFlight = true,
                matchesCurrentSnapshot = false
            )
        )
        // After write verified inside 900ms: suppress matching self-echo.
        assertTrue(
            RingerModeController.shouldSuppressBroadcast(
                nowElapsedMs = appliedAt + 350L,
                lastAppliedElapsedMs = appliedAt,
                writeInFlight = false,
                matchesCurrentSnapshot = true
            )
        )
        // After write verified inside 900ms: DO NOT suppress contradicting OS revert (SILENT -> VIBRATE).
        assertFalse(
            RingerModeController.shouldSuppressBroadcast(
                nowElapsedMs = appliedAt + 350L,
                lastAppliedElapsedMs = appliedAt,
                writeInFlight = false,
                matchesCurrentSnapshot = false
            )
        )
        // Outside 900ms window: never suppress.
        assertFalse(
            RingerModeController.shouldSuppressBroadcast(
                nowElapsedMs = appliedAt + 950L,
                lastAppliedElapsedMs = appliedAt,
                writeInFlight = true,
                matchesCurrentSnapshot = true
            )
        )
    }

    @Test
    fun `needsNormalBridgeForSilent handles VIBRATE, split-brain, NORMAL, and active call guard`() {
        assertTrue(
            RingerModeController.needsNormalBridgeForSilent(
                targetMode = GuardMode.SILENT,
                currentRinger = AudioManager.RINGER_MODE_VIBRATE,
                modeRingerSetting = AudioManager.RINGER_MODE_VIBRATE,
                audioMode = AudioManager.MODE_NORMAL
            )
        )
        // Split-brain: external is already SILENT(0) while Settings.Global mode_ringer is still VIBRATE(1).
        assertTrue(
            RingerModeController.needsNormalBridgeForSilent(
                targetMode = GuardMode.SILENT,
                currentRinger = AudioManager.RINGER_MODE_SILENT,
                modeRingerSetting = AudioManager.RINGER_MODE_VIBRATE,
                audioMode = AudioManager.MODE_NORMAL
            )
        )
        // Already NORMAL -> SILENT needs no bridge.
        assertFalse(
            RingerModeController.needsNormalBridgeForSilent(
                targetMode = GuardMode.SILENT,
                currentRinger = AudioManager.RINGER_MODE_NORMAL,
                modeRingerSetting = AudioManager.RINGER_MODE_NORMAL,
                audioMode = AudioManager.MODE_NORMAL
            )
        )
        // Already SILENT & mode_ringer=SILENT needs no bridge.
        assertFalse(
            RingerModeController.needsNormalBridgeForSilent(
                targetMode = GuardMode.SILENT,
                currentRinger = AudioManager.RINGER_MODE_SILENT,
                modeRingerSetting = AudioManager.RINGER_MODE_SILENT,
                audioMode = AudioManager.MODE_NORMAL
            )
        )
        // Never bridge through NORMAL during an active or ringing call.
        assertFalse(
            RingerModeController.needsNormalBridgeForSilent(
                targetMode = GuardMode.SILENT,
                currentRinger = AudioManager.RINGER_MODE_VIBRATE,
                modeRingerSetting = AudioManager.RINGER_MODE_VIBRATE,
                audioMode = AudioManager.MODE_RINGTONE
            )
        )
        // Never bridge for non-SILENT targets.
        assertFalse(
            RingerModeController.needsNormalBridgeForSilent(
                targetMode = GuardMode.VIBRATE,
                currentRinger = AudioManager.RINGER_MODE_VIBRATE,
                modeRingerSetting = AudioManager.RINGER_MODE_VIBRATE,
                audioMode = AudioManager.MODE_NORMAL
            )
        )
    }
}
