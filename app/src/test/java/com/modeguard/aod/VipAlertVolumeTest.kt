package com.modeguard.aod

import com.modeguard.aod.core.VipAlertPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VipAlertVolumeTest {

    @Test
    fun `boosts zero or low non-zero alarm volume to max`() {
        assertEquals(7, VipAlertPlayer.computeTargetAlarmVolume(currentAlarm = 0, maxAlarm = 7))
        assertEquals(7, VipAlertPlayer.computeTargetAlarmVolume(currentAlarm = 1, maxAlarm = 7))
        assertEquals(7, VipAlertPlayer.computeTargetAlarmVolume(currentAlarm = 3, maxAlarm = 7))
        assertEquals(15, VipAlertPlayer.computeTargetAlarmVolume(currentAlarm = 2, maxAlarm = 15))
        assertEquals(15, VipAlertPlayer.computeTargetAlarmVolume(currentAlarm = 14, maxAlarm = 15))
    }

    @Test
    fun `does not adjust when already at max or max invalid`() {
        assertNull(VipAlertPlayer.computeTargetAlarmVolume(currentAlarm = 7, maxAlarm = 7))
        assertNull(VipAlertPlayer.computeTargetAlarmVolume(currentAlarm = 15, maxAlarm = 15))
        assertNull(VipAlertPlayer.computeTargetAlarmVolume(currentAlarm = 0, maxAlarm = 0))
        assertNull(VipAlertPlayer.computeTargetAlarmVolume(currentAlarm = 0, maxAlarm = -1))
    }
}
