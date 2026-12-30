package com.modeguard.aod

import com.modeguard.aod.core.CallRuleEngine
import com.modeguard.aod.core.CallRuleInput
import com.modeguard.aod.core.CallRuleReason
import com.modeguard.aod.core.CallTransport
import com.modeguard.aod.core.GuardMode
import com.modeguard.aod.data.PhoneUtils
import com.modeguard.aod.data.QuietHours
import com.modeguard.aod.data.VipContact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallRuleEngineTest {

    private val now = 1_767_000_000_000L

    private fun baseInput(
        incoming: String? = "+919876543210",
        mode: GuardMode = GuardMode.SILENT,
        transport: CallTransport = CallTransport.PSTN_CELLULAR,
        hasAccess: Boolean = true,
        vipEnabled: Boolean = true,
        allowVipInDnd: Boolean = false,
        repeatEnabled: Boolean = true,
        quietHours: QuietHours = QuietHours(enabled = false),
        minuteOfDay: Int = 12 * 60,
        vips: List<VipContact> = listOf(VipContact("Mom", "9876543210", "+919876543210")),
        history: MutableMap<String, MutableList<Long>> = mutableMapOf()
    ) = CallRuleInput(
        incomingNumberRaw = incoming,
        defaultRegion = "IN",
        transport = transport,
        currentMode = mode,
        hasAccess = hasAccess,
        vipEnabled = vipEnabled,
        allowVipInTotalDnd = allowVipInDnd,
        repeatCallerEnabled = repeatEnabled,
        repeatWindowMs = 180_000L,
        repeatThreshold = 2,
        quietHours = quietHours,
        currentMinuteOfDay = minuteOfDay,
        nowMs = now,
        vipContacts = vips,
        recentCallsByE164 = history
    )

    @Test
    fun `e164 normalization matches local and country-code formats`() {
        assertEquals("+919876543210", PhoneUtils.toE164("098765 43210", "IN"))
        assertEquals("+919876543210", PhoneUtils.toE164("+91-98765-43210", "IN"))
        assertTrue(PhoneUtils.matches("9876543210", "+91 98765 43210", "IN"))
    }

    @Test
    fun `vip call breaks through silent and respects snooze`() {
        val allowed = CallRuleEngine.evaluate(baseInput(incoming = "9876543210", mode = GuardMode.SILENT))
        assertTrue(allowed.shouldAlert)
        assertEquals(CallRuleReason.VIP_MATCH, allowed.reason)
        assertEquals("Mom", allowed.callerLabel)

        val snoozed = CallRuleEngine.evaluate(
            baseInput(
                vips = listOf(VipContact("Mom", "9876543210", "+919876543210", snoozeUntilMs = now + 60_000L))
            )
        )
        assertFalse(snoozed.shouldAlert)
        assertEquals(CallRuleReason.VIP_SNOOZED, snoozed.reason)
    }

    @Test
    fun `total silent dnd strict mode blocks even vip unless bypass enabled`() {
        val blocked = CallRuleEngine.evaluate(baseInput(mode = GuardMode.TOTAL_DND, allowVipInDnd = false))
        assertFalse(blocked.shouldAlert)
        assertEquals(CallRuleReason.TOTAL_DND_STRICT_BLOCK, blocked.reason)

        val bypassed = CallRuleEngine.evaluate(baseInput(mode = GuardMode.TOTAL_DND, allowVipInDnd = true))
        assertTrue(bypassed.shouldAlert)
        assertEquals(CallRuleReason.VIP_MATCH, bypassed.reason)
    }

    @Test
    fun `repeat caller escalates on second call inside window and ignores duplicate bounce`() {
        val history = mutableMapOf<String, MutableList<Long>>()
        val first = CallRuleEngine.evaluate(
            baseInput(incoming = "9123456789", vips = emptyList(), history = history)
        )
        assertFalse(first.shouldAlert)

        // Hardware duplicate within 1.5s must NOT count as a second call
        val bounce = CallRuleEngine.evaluate(
            baseInput(incoming = "9123456789", vips = emptyList(), history = history).copy(nowMs = now + 500L)
        )
        assertFalse(bounce.shouldAlert)

        // Genuine second call 45s later escalates
        val second = CallRuleEngine.evaluate(
            baseInput(incoming = "9123456789", vips = emptyList(), history = history).copy(nowMs = now + 45_000L)
        )
        assertTrue(second.shouldAlert)
        assertEquals(CallRuleReason.REPEAT_CALL_THRESHOLD_MET, second.reason)
    }

    @Test
    fun `quiet hours handle overnight wrap`() {
        val qh = QuietHours(enabled = true, startMinutes = 22 * 60, endMinutes = 7 * 60)
        assertTrue(CallRuleEngine.isWithinQuietHours(qh, 23 * 60))
        assertTrue(CallRuleEngine.isWithinQuietHours(qh, 3 * 60))
        assertFalse(CallRuleEngine.isWithinQuietHours(qh, 12 * 60))

        val nonVipBlocked = CallRuleEngine.evaluate(
            baseInput(
                incoming = "9123456789",
                vips = emptyList(),
                quietHours = qh,
                minuteOfDay = 23 * 60 + 30
            )
        )
        assertFalse(nonVipBlocked.shouldAlert)
        assertEquals(CallRuleReason.QUIET_HOURS_ACTIVE, nonVipBlocked.reason)
    }

    @Test
    fun `quiet hours default to 23-00 through 07-00`() {
        val qh = QuietHours(enabled = true)
        assertEquals(23 * 60, qh.startMinutes)
        assertEquals(7 * 60, qh.endMinutes)
        assertTrue(CallRuleEngine.isWithinQuietHours(qh, 23 * 60))
        assertTrue(CallRuleEngine.isWithinQuietHours(qh, 6 * 60 + 59))
        assertFalse(CallRuleEngine.isWithinQuietHours(qh, 7 * 60))
        assertFalse(CallRuleEngine.isWithinQuietHours(qh, 22 * 60 + 59))
    }

    @Test
    fun `quiet hours handle custom overnight same-day and equal endpoints`() {
        val customOvernight = QuietHours(enabled = true, startMinutes = 22 * 60 + 30, endMinutes = 6 * 60 + 30)
        assertTrue(CallRuleEngine.isWithinQuietHours(customOvernight, 22 * 60 + 30))
        assertTrue(CallRuleEngine.isWithinQuietHours(customOvernight, 2 * 60))
        assertFalse(CallRuleEngine.isWithinQuietHours(customOvernight, 6 * 60 + 30))

        val sameDay = QuietHours(enabled = true, startMinutes = 13 * 60, endMinutes = 17 * 60 + 30)
        assertFalse(CallRuleEngine.isWithinQuietHours(sameDay, 12 * 60 + 59))
        assertTrue(CallRuleEngine.isWithinQuietHours(sameDay, 13 * 60))
        assertTrue(CallRuleEngine.isWithinQuietHours(sameDay, 15 * 60))
        assertFalse(CallRuleEngine.isWithinQuietHours(sameDay, 17 * 60 + 30))

        val zeroWidth = QuietHours(enabled = true, startMinutes = 12 * 60, endMinutes = 12 * 60)
        assertFalse(CallRuleEngine.isWithinQuietHours(zeroWidth, 12 * 60))
    }

    @Test
    fun `voip calls explicitly flagged unsupported`() {
        val decision = CallRuleEngine.evaluate(baseInput(transport = CallTransport.VOIP_UNSUPPORTED))
        assertFalse(decision.shouldAlert)
        assertEquals(CallRuleReason.VOIP_UNSUPPORTED, decision.reason)
    }
}
