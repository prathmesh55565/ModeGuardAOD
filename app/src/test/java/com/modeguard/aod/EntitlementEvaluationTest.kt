package com.modeguard.aod

import com.modeguard.aod.data.EntitlementEvaluator
import com.modeguard.aod.data.EntitlementSnapshot
import com.modeguard.aod.data.PlanStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EntitlementEvaluationTest {

    private val issuedAt = 1_767_000_000_000L
    private val anchorElapsed = 500_000L
    private val hour = 60L * 60L * 1000L
    private val day = 24L * hour

    private fun snapshot(
        status: PlanStatus,
        trialEndsAt: Long? = issuedAt + 3 * day,
        planExpiryAt: Long? = issuedAt + 365 * day
    ) = EntitlementSnapshot(
        uid = "uid_test",
        planStatus = status,
        trialClaimedAtMs = issuedAt,
        trialEndsAtMs = trialEndsAt,
        planExpiryAtMs = planExpiryAt,
        productId = if (status == PlanStatus.ACTIVE) "modeguard_yearly_20inr" else null,
        lastOrderId = "GPA.123",
        serverIssuedAtMs = issuedAt,
        elapsedRealtimeAnchorMs = anchorElapsed
    )

    @Test
    fun `missing server entitlement requires resync and denies access`() {
        val eval = EntitlementEvaluator.evaluate(null, issuedAt, anchorElapsed)
        assertFalse(eval.hasAccess)
        assertTrue(eval.requiresNetworkResync)
    }

    @Test
    fun `valid server trial grants access within offline grace`() {
        val eval = EntitlementEvaluator.evaluate(
            snapshot(PlanStatus.TRIAL),
            currentWallMs = issuedAt + 12 * hour,
            currentElapsedMs = anchorElapsed + 12 * hour,
            offlineGraceHours = 72L
        )
        assertTrue(eval.hasAccess)
        assertEquals(PlanStatus.TRIAL, eval.effectiveStatus)
        assertFalse(eval.clockTampered)
    }

    @Test
    fun `wall clock rollback triggers tamper detection and forces resync`() {
        val eval = EntitlementEvaluator.evaluate(
            snapshot(PlanStatus.TRIAL),
            currentWallMs = issuedAt - 2 * day,
            currentElapsedMs = anchorElapsed + 30 * 60 * 1000L,
            offlineGraceHours = 72L
        )
        assertFalse(eval.hasAccess)
        assertTrue(eval.clockTampered)
        assertTrue(eval.requiresNetworkResync)
    }

    @Test
    fun `offline grace window exceeded forces network resync`() {
        val eval = EntitlementEvaluator.evaluate(
            snapshot(PlanStatus.ACTIVE),
            currentWallMs = issuedAt + 80 * hour,
            currentElapsedMs = anchorElapsed + 80 * hour,
            offlineGraceHours = 72L
        )
        assertFalse(eval.hasAccess)
        assertTrue(eval.offlineGraceExceeded)
        assertTrue(eval.requiresNetworkResync)
    }

    @Test
    fun `revoked and refunded plans strictly deny access`() {
        assertFalse(
            EntitlementEvaluator.evaluate(
                snapshot(PlanStatus.REVOKED), issuedAt + hour, anchorElapsed + hour
            ).hasAccess
        )
        assertFalse(
            EntitlementEvaluator.evaluate(
                snapshot(PlanStatus.REFUNDED), issuedAt + hour, anchorElapsed + hour
            ).hasAccess
        )
    }
}
