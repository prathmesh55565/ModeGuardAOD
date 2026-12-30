package com.modeguard.aod.core

import android.content.Context
import android.os.Build
import com.google.firebase.FirebaseApp
import com.google.firebase.crashlytics.FirebaseCrashlytics

object ObservabilityManager {

    private fun crashlyticsOrNull(context: Context): FirebaseCrashlytics? {
        return try {
            if (FirebaseApp.getApps(context.applicationContext).isEmpty()) null
            else FirebaseCrashlytics.getInstance()
        } catch (_: Exception) {
            null
        }
    }

    fun initialize(context: Context, planStatus: String, serviceRunning: Boolean) {
        val c = crashlyticsOrNull(context) ?: return
        try {
            c.setCrashlyticsCollectionEnabled(true)
            c.setCustomKey("oem", Build.MANUFACTURER.lowercase())
            c.setCustomKey("model", Build.MODEL ?: "unknown")
            c.setCustomKey("sdk_int", Build.VERSION.SDK_INT)
            c.setCustomKey("plan_status", planStatus)
            c.setCustomKey("service_running", serviceRunning)
        } catch (_: Exception) {
        }
    }

    fun setPlanStatus(context: Context, planStatus: String) {
        crashlyticsOrNull(context)?.let { c ->
            try { c.setCustomKey("plan_status", planStatus) } catch (_: Exception) {}
        }
    }

    fun setServiceRunning(context: Context, running: Boolean) {
        crashlyticsOrNull(context)?.let { c ->
            try { c.setCustomKey("service_running", running) } catch (_: Exception) {}
        }
    }

    fun breadcrumb(context: Context, category: String, message: String) {
        crashlyticsOrNull(context)?.let { c ->
            try { c.log("[$category] $message") } catch (_: Exception) {}
        }
    }

    fun recordNonFatal(context: Context, category: String, throwable: Throwable, detail: String? = null) {
        crashlyticsOrNull(context)?.let { c ->
            try {
                c.log("[$category] ${detail ?: throwable.message ?: throwable.javaClass.simpleName}")
                c.recordException(throwable)
            } catch (_: Exception) {
            }
        }
    }
}
