package com.modeguard.aod.core

import android.content.Context
import android.os.SystemClock
import com.google.firebase.FirebaseApp
import com.google.firebase.functions.FirebaseFunctions
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.data.EntitlementEvaluation
import com.modeguard.aod.data.EntitlementEvaluator
import com.modeguard.aod.data.EntitlementSnapshot
import com.modeguard.aod.data.PlanStatus
import kotlinx.coroutines.tasks.await

/**
 * Authoritative client entitlement repository:
 * - Calls Firebase Cloud Functions (`claimTrial`, `verifyPlaySubscription`, `deleteUserData`)
 * - Caches server entitlement in EncryptedSharedPreferences with monotonic elapsedRealtime() anchor
 * - Enforces configurable offline grace window and detects wall-clock rollback
 */
object EntitlementRepository {
    private const val FUNCTIONS_REGION = "asia-south1"

    private fun functionsOrNull(context: Context): FirebaseFunctions? {
        return try {
            if (FirebaseApp.getApps(context.applicationContext).isEmpty()) null
            else FirebaseFunctions.getInstance(FUNCTIONS_REGION)
        } catch (_: Exception) {
            null
        }
    }

    fun evaluateLocal(context: Context): EntitlementEvaluation {
        val snapshot = AppPrefs.getEntitlementSnapshot(context)
        val graceHours = RemoteConfigManager.getOfflineGraceHours(context)
        return EntitlementEvaluator.evaluate(
            snapshot = snapshot,
            currentWallMs = System.currentTimeMillis(),
            currentElapsedMs = SystemClock.elapsedRealtime(),
            offlineGraceHours = graceHours
        ).also { eval ->
            ObservabilityManager.setPlanStatus(context, eval.effectiveStatus.wireValue)
        }
    }

    suspend fun claimTrial(context: Context): Result<EntitlementSnapshot> {
        val fn = functionsOrNull(context)
            ?: return Result.failure(IllegalStateException("Firebase not configured"))
        if (AuthManager.ensureSignedIn(context) == null) {
            return Result.failure(IllegalStateException("Authentication failed"))
        }

        return try {
            val result = fn.getHttpsCallable("claimTrial").call().await()
            val map = result.data as? Map<*, *>
                ?: return Result.failure(IllegalStateException("Malformed claimTrial response"))
            val snapshot = parseSnapshot(map)
            AppPrefs.saveEntitlementSnapshot(context, snapshot)
            ObservabilityManager.setPlanStatus(context, snapshot.planStatus.wireValue)
            Result.success(snapshot)
        } catch (e: Exception) {
            ObservabilityManager.recordNonFatal(context, "claim_trial", e)
            Result.failure(e)
        }
    }

    suspend fun verifyPlaySubscription(
        context: Context,
        purchaseToken: String,
        productId: String
    ): Result<EntitlementSnapshot> {
        val fn = functionsOrNull(context)
            ?: return Result.failure(IllegalStateException("Firebase not configured"))
        if (AuthManager.ensureSignedIn(context) == null) {
            return Result.failure(IllegalStateException("Authentication failed"))
        }

        val payload = hashMapOf(
            "purchaseToken" to purchaseToken,
            "productId" to productId,
            "installationId" to AppPrefs.getInstallationId(context)
        )

        return try {
            val result = fn.getHttpsCallable("verifyPlaySubscription").call(payload).await()
            val map = result.data as? Map<*, *>
                ?: return Result.failure(IllegalStateException("Malformed verifyPlaySubscription response"))
            val snapshot = parseSnapshot(map)
            AppPrefs.saveEntitlementSnapshot(context, snapshot)
            ObservabilityManager.setPlanStatus(context, snapshot.planStatus.wireValue)
            Result.success(snapshot)
        } catch (e: Exception) {
            ObservabilityManager.recordNonFatal(context, "verify_billing", e)
            Result.failure(e)
        }
    }

    suspend fun deleteUserData(context: Context): Result<Unit> {
        val fn = functionsOrNull(context)
            ?: run {
                AppPrefs.clearAllUserDataLocal(context)
                return Result.success(Unit)
            }
        return try {
            fn.getHttpsCallable("deleteUserData").call().await()
            AppPrefs.clearAllUserDataLocal(context)
            AuthManager.signOut(context)
            Result.success(Unit)
        } catch (e: Exception) {
            ObservabilityManager.recordNonFatal(context, "delete_user_data", e)
            Result.failure(e)
        }
    }

    private fun parseSnapshot(map: Map<*, *>): EntitlementSnapshot {
        val issuedAt = (map["serverIssuedAtMs"] as? Number)?.toLong() ?: System.currentTimeMillis()
        return EntitlementSnapshot(
            uid = map["uid"] as? String ?: "",
            planStatus = PlanStatus.fromWire(map["planStatus"] as? String),
            trialClaimedAtMs = (map["trialClaimedAtMs"] as? Number)?.toLong(),
            trialEndsAtMs = (map["trialEndsAtMs"] as? Number)?.toLong(),
            planExpiryAtMs = (map["planExpiryAtMs"] as? Number)?.toLong(),
            productId = map["productId"] as? String,
            lastOrderId = map["lastOrderId"] as? String,
            serverIssuedAtMs = issuedAt,
            elapsedRealtimeAnchorMs = SystemClock.elapsedRealtime(),
            signature = map["signature"] as? String
        )
    }
}
