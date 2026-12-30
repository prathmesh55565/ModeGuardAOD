package com.modeguard.aod.data

enum class PlanStatus(val wireValue: String) {
    TRIAL("trial"),
    ACTIVE("active"),
    GRACE("grace"),
    EXPIRED("expired"),
    REVOKED("revoked"),
    REFUNDED("refunded");

    companion object {
        fun fromWire(raw: String?): PlanStatus =
            values().firstOrNull { it.wireValue.equals(raw, ignoreCase = true) } ?: EXPIRED
    }
}

data class EntitlementSnapshot(
    val uid: String,
    val planStatus: PlanStatus,
    val trialClaimedAtMs: Long?,
    val trialEndsAtMs: Long?,
    val planExpiryAtMs: Long?,
    val productId: String?,
    val lastOrderId: String?,
    val serverIssuedAtMs: Long,
    val elapsedRealtimeAnchorMs: Long,
    val signature: String? = null
)

data class EntitlementEvaluation(
    val hasAccess: Boolean,
    val effectiveStatus: PlanStatus,
    val clockTampered: Boolean,
    val offlineGraceExceeded: Boolean,
    val requiresNetworkResync: Boolean,
    val reason: String
)

/**
 * Pure, unit-testable evaluator that enforces:
 * - Authoritative server-issued entitlement status
 * - Monotonic elapsedRealtime() anchor vs wall-clock rollback detection
 * - Configurable offline grace window (default 72h)
 */
object EntitlementEvaluator {
    const val DEFAULT_OFFLINE_GRACE_HOURS = 72L
    private const val HOUR_MS = 60L * 60L * 1000L
    private const val CLOCK_SKEW_TOLERANCE_MS = 5L * 60L * 1000L

    fun evaluate(
        snapshot: EntitlementSnapshot?,
        currentWallMs: Long,
        currentElapsedMs: Long,
        offlineGraceHours: Long = DEFAULT_OFFLINE_GRACE_HOURS
    ): EntitlementEvaluation {
        if (snapshot == null) {
            return EntitlementEvaluation(
                hasAccess = false,
                effectiveStatus = PlanStatus.EXPIRED,
                clockTampered = false,
                offlineGraceExceeded = false,
                requiresNetworkResync = true,
                reason = "no_server_entitlement"
            )
        }

        // Detect device reboot (elapsedRealtime resets to < anchor) vs monotonic delta.
        val rebooted = currentElapsedMs < snapshot.elapsedRealtimeAnchorMs
        val elapsedSinceSync = if (rebooted) {
            (currentWallMs - snapshot.serverIssuedAtMs).coerceAtLeast(0L)
        } else {
            currentElapsedMs - snapshot.elapsedRealtimeAnchorMs
        }

        // Estimate authoritative "server now" using monotonic anchor when not rebooted.
        val trustedNowMs = if (!rebooted) {
            snapshot.serverIssuedAtMs + elapsedSinceSync
        } else {
            currentWallMs
        }

        // Wall-clock rollback detection: if wall clock is significantly behind trusted server clock.
        val clockTampered = (!rebooted && (currentWallMs + CLOCK_SKEW_TOLERANCE_MS) < trustedNowMs) ||
            (currentWallMs + CLOCK_SKEW_TOLERANCE_MS) < snapshot.serverIssuedAtMs

        val offlineGraceMs = offlineGraceHours.coerceAtLeast(1L) * HOUR_MS
        val offlineGraceExceeded = elapsedSinceSync > offlineGraceMs

        if (snapshot.planStatus == PlanStatus.REVOKED ||
            snapshot.planStatus == PlanStatus.REFUNDED ||
            snapshot.planStatus == PlanStatus.EXPIRED
        ) {
            return EntitlementEvaluation(
                hasAccess = false,
                effectiveStatus = snapshot.planStatus,
                clockTampered = clockTampered,
                offlineGraceExceeded = offlineGraceExceeded,
                requiresNetworkResync = clockTampered,
                reason = "server_status_${snapshot.planStatus.wireValue}"
            )
        }

        if (clockTampered) {
            return EntitlementEvaluation(
                hasAccess = false,
                effectiveStatus = snapshot.planStatus,
                clockTampered = true,
                offlineGraceExceeded = offlineGraceExceeded,
                requiresNetworkResync = true,
                reason = "wall_clock_rollback_detected"
            )
        }

        if (offlineGraceExceeded) {
            return EntitlementEvaluation(
                hasAccess = false,
                effectiveStatus = snapshot.planStatus,
                clockTampered = false,
                offlineGraceExceeded = true,
                requiresNetworkResync = true,
                reason = "offline_grace_exceeded"
            )
        }

        val activeByExpiry = when (snapshot.planStatus) {
            PlanStatus.TRIAL -> snapshot.trialEndsAtMs != null && snapshot.trialEndsAtMs > trustedNowMs
            PlanStatus.ACTIVE, PlanStatus.GRACE ->
                snapshot.planExpiryAtMs == null || snapshot.planExpiryAtMs > trustedNowMs
            else -> false
        }

        return if (activeByExpiry) {
            EntitlementEvaluation(
                hasAccess = true,
                effectiveStatus = snapshot.planStatus,
                clockTampered = false,
                offlineGraceExceeded = false,
                requiresNetworkResync = false,
                reason = "entitled_${snapshot.planStatus.wireValue}"
            )
        } else {
            EntitlementEvaluation(
                hasAccess = false,
                effectiveStatus = PlanStatus.EXPIRED,
                clockTampered = false,
                offlineGraceExceeded = false,
                requiresNetworkResync = true,
                reason = "entitlement_expired"
            )
        }
    }
}
