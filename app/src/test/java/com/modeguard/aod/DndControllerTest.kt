package com.modeguard.aod

import android.app.NotificationManager
import android.media.AudioManager
import com.modeguard.aod.core.DndController
import com.modeguard.aod.core.GuardMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DndControllerTest {

    @Test
    fun `ring and vibrate require DND filter off as well as ringer mode`() {
        assertTrue(
            DndController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                target = GuardMode.RING,
                totalSilentFlag = false
            )
        )
        // Stuck DND (PRIORITY or NONE) must NOT count as RING reached
        assertFalse(
            DndController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_NONE,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                target = GuardMode.RING,
                totalSilentFlag = false
            )
        )
        assertFalse(
            DndController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY,
                ringerMode = AudioManager.RINGER_MODE_VIBRATE,
                target = GuardMode.VIBRATE,
                totalSilentFlag = false
            )
        )
        assertTrue(
            DndController.matchesTargetState(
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
            DndController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                target = GuardMode.SILENT,
                totalSilentFlag = false
            )
        )
        assertTrue(
            DndController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                target = GuardMode.SILENT,
                totalSilentFlag = false
            )
        )
        assertFalse(
            DndController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_NONE,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                target = GuardMode.SILENT,
                totalSilentFlag = false
            )
        )
        assertFalse(
            DndController.matchesTargetState(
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
            DndController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_NONE,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                target = GuardMode.TOTAL_DND,
                totalSilentFlag = true
            )
        )
        assertTrue(
            DndController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALARMS,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                target = GuardMode.TOTAL_DND,
                totalSilentFlag = true
            )
        )
        assertFalse(
            DndController.matchesTargetState(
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
            DndController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALARMS,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                target = GuardMode.SILENT,
                totalSilentFlag = false
            )
        )
        // Already SILENT + OEM mapped PRIORITY -> do not disrupt it
        assertFalse(
            DndController.shouldClearDndBeforeRinger(
                target = GuardMode.SILENT,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY,
                currentRingerMode = AudioManager.RINGER_MODE_SILENT
            )
        )
        // VIBRATE + stuck PRIORITY -> clear to ALL once before setting SILENT
        assertTrue(
            DndController.shouldClearDndBeforeRinger(
                target = GuardMode.SILENT,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY,
                currentRingerMode = AudioManager.RINGER_MODE_VIBRATE
            )
        )
        // Normal VIBRATE -> SILENT with ALL -> zero DND clear call needed
        assertFalse(
            DndController.shouldClearDndBeforeRinger(
                target = GuardMode.SILENT,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                currentRingerMode = AudioManager.RINGER_MODE_VIBRATE
            )
        )
        assertTrue(
            DndController.shouldClearDndBeforeRinger(
                target = GuardMode.SILENT,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_NONE,
                currentRingerMode = AudioManager.RINGER_MODE_VIBRATE
            )
        )
        assertTrue(
            DndController.shouldClearDndBeforeRinger(
                target = GuardMode.SILENT,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALARMS,
                currentRingerMode = AudioManager.RINGER_MODE_VIBRATE
            )
        )
        assertTrue(
            DndController.shouldClearDndBeforeRinger(
                target = GuardMode.RING,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY
            )
        )
        assertFalse(
            DndController.shouldClearDndBeforeRinger(
                target = GuardMode.VIBRATE,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_UNKNOWN
            )
        )
    }

    @Test
    fun `classifySwitchOutcome distinguishes NONE, DND_FILTER_STUCK, and OEM_REVERT`() {
        assertTrue(
            DndController.classifySwitchOutcome(
                target = GuardMode.SILENT,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                totalSilentFlag = false
            ) == com.modeguard.aod.core.ModeSwitchFailure.NONE
        )
        assertTrue(
            DndController.classifySwitchOutcome(
                target = GuardMode.SILENT,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                ringerMode = AudioManager.RINGER_MODE_VIBRATE,
                totalSilentFlag = false
            ) == com.modeguard.aod.core.ModeSwitchFailure.OEM_REVERT
        )
        assertTrue(
            DndController.classifySwitchOutcome(
                target = GuardMode.RING,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                totalSilentFlag = false
            ) == com.modeguard.aod.core.ModeSwitchFailure.DND_FILTER_STUCK
        )
        assertTrue(
            DndController.classifySwitchOutcome(
                target = GuardMode.TOTAL_DND,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                totalSilentFlag = true
            ) == com.modeguard.aod.core.ModeSwitchFailure.DND_FILTER_STUCK
        )
    }

    @Test
    fun `unknown filter is not treated as active DND and names map cleanly`() {
        assertFalse(DndController.isSystemDndFilterOn(NotificationManager.INTERRUPTION_FILTER_ALL))
        assertFalse(DndController.isSystemDndFilterOn(NotificationManager.INTERRUPTION_FILTER_UNKNOWN))
        assertTrue(DndController.isSystemDndFilterOn(NotificationManager.INTERRUPTION_FILTER_PRIORITY))
        assertTrue(DndController.isSystemDndFilterOn(NotificationManager.INTERRUPTION_FILTER_NONE))
        assertTrue(DndController.isSystemDndFilterOn(NotificationManager.INTERRUPTION_FILTER_ALARMS))

        assertTrue(
            DndController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_UNKNOWN,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                target = GuardMode.RING,
                totalSilentFlag = false
            )
        )
        assertTrue(DndController.filterName(NotificationManager.INTERRUPTION_FILTER_NONE) == "NONE")
        assertTrue(DndController.ringerName(AudioManager.RINGER_MODE_SILENT) == "SILENT")
    }

    @Test
    fun `self-callback cooldown ignores events inside window and resumes after expiry`() {
        val switchTime = 10_000L
        val cooldownUntil = switchTime + DndController.SELF_CALLBACK_COOLDOWN_MS
        assertTrue(DndController.SELF_CALLBACK_COOLDOWN_MS in 600L..800L)
        assertTrue(DndController.isWithinSwitchCooldown(switchTime, cooldownUntil))
        assertTrue(DndController.isWithinSwitchCooldown(switchTime + 400L, cooldownUntil))
        assertTrue(DndController.isWithinSwitchCooldown(cooldownUntil - 1L, cooldownUntil))
        assertFalse(DndController.isWithinSwitchCooldown(cooldownUntil, cooldownUntil))
        assertFalse(DndController.isWithinSwitchCooldown(cooldownUntil + 50L, cooldownUntil))
    }
}
