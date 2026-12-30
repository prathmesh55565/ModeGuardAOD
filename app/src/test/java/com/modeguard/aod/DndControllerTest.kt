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
    fun `silent rejects ALARMS and clears only NONE or ALARMS not PRIORITY`() {
        assertFalse(
            DndController.matchesTargetState(
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALARMS,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                target = GuardMode.SILENT,
                totalSilentFlag = false
            )
        )
        assertFalse(
            DndController.shouldClearDndBeforeRinger(
                target = GuardMode.SILENT,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY
            )
        )
        assertTrue(
            DndController.shouldClearDndBeforeRinger(
                target = GuardMode.SILENT,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_NONE
            )
        )
        assertTrue(
            DndController.shouldClearDndBeforeRinger(
                target = GuardMode.SILENT,
                interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALARMS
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
}
