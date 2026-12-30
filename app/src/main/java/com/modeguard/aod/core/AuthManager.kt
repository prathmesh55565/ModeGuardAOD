package com.modeguard.aod.core

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.tasks.await

/**
 * Firebase Auth wrapper supporting:
 * - Anonymous sign-in for immediate frictionless server-side trial anchoring
 * - Anonymous-to-Google upgrade path (linkWithCredential with collision fallback to signIn)
 */
object AuthManager {

    private fun authOrNull(context: Context): FirebaseAuth? {
        return try {
            if (FirebaseApp.getApps(context.applicationContext).isEmpty()) null
            else FirebaseAuth.getInstance()
        } catch (_: Exception) {
            null
        }
    }

    fun currentUser(context: Context): FirebaseUser? = authOrNull(context)?.currentUser

    fun currentUid(context: Context): String? = currentUser(context)?.uid

    suspend fun ensureSignedIn(context: Context): String? {
        val auth = authOrNull(context) ?: return null
        auth.currentUser?.let { return it.uid }
        return try {
            val result = auth.signInAnonymously().await()
            result.user?.uid
        } catch (e: Exception) {
            ObservabilityManager.recordNonFatal(context, "auth_anon", e)
            null
        }
    }

    suspend fun signInOrUpgradeWithGoogle(context: Context, googleIdToken: String): Result<FirebaseUser> {
        val auth = authOrNull(context)
            ?: return Result.failure(IllegalStateException("Firebase not configured (missing google-services.json)"))
        val credential = GoogleAuthProvider.getCredential(googleIdToken, null)
        return try {
            val current = auth.currentUser
            val user = if (current != null && current.isAnonymous) {
                try {
                    current.linkWithCredential(credential).await().user!!
                } catch (_: FirebaseAuthUserCollisionException) {
                    // Existing Google account already owns server entitlement; switch to it cleanly.
                    auth.signInWithCredential(credential).await().user!!
                }
            } else {
                auth.signInWithCredential(credential).await().user!!
            }
            ObservabilityManager.breadcrumb(context, "auth", "Google auth ready (anon=${user.isAnonymous})")
            Result.success(user)
        } catch (e: Exception) {
            ObservabilityManager.recordNonFatal(context, "auth_google", e)
            Result.failure(e)
        }
    }

    fun signOut(context: Context) {
        authOrNull(context)?.signOut()
    }
}
