package com.modeguard.aod.core

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.FirebaseRemoteConfigSettings
import org.json.JSONObject

object RemoteConfigManager {
    const val KEY_AOD_LAUNCH_DELAY_MS = "aod_launch_delay_ms"
    const val KEY_AOD_COOLDOWN_MS = "aod_cooldown_ms"
    const val KEY_REPEAT_WINDOW_MS = "repeat_window_ms"
    const val KEY_REPEAT_THRESHOLD = "repeat_threshold"
    const val KEY_OFFLINE_GRACE_HOURS = "offline_grace_hours"
    const val KEY_OEM_DELAY_OVERRIDES_JSON = "oem_delay_overrides_json"
    const val KEY_BILLING_KILL_SWITCH = "billing_kill_switch"

    private const val DEFAULT_AOD_LAUNCH_DELAY_MS = 120L
    private const val DEFAULT_AOD_COOLDOWN_MS = 500L
    private const val DEFAULT_REPEAT_WINDOW_MS = 180_000L
    private const val DEFAULT_REPEAT_THRESHOLD = 2L
    private const val DEFAULT_OFFLINE_GRACE_HOURS = 72L
    private const val DEFAULT_OEM_DELAYS_JSON = "{}"
    private const val DEFAULT_BILLING_KILL_SWITCH = false

    private fun configOrNull(context: Context): FirebaseRemoteConfig? {
        return try {
            if (FirebaseApp.getApps(context.applicationContext).isEmpty()) null
            else FirebaseRemoteConfig.getInstance()
        } catch (_: Exception) {
            null
        }
    }

    fun initializeAndFetch(context: Context) {
        val rc = configOrNull(context) ?: return
        try {
            val settings = FirebaseRemoteConfigSettings.Builder()
                .setMinimumFetchIntervalInSeconds(3600L)
                .build()
            rc.setConfigSettingsAsync(settings)
            rc.setDefaultsAsync(
                mapOf(
                    KEY_AOD_LAUNCH_DELAY_MS to DEFAULT_AOD_LAUNCH_DELAY_MS,
                    KEY_AOD_COOLDOWN_MS to DEFAULT_AOD_COOLDOWN_MS,
                    KEY_REPEAT_WINDOW_MS to DEFAULT_REPEAT_WINDOW_MS,
                    KEY_REPEAT_THRESHOLD to DEFAULT_REPEAT_THRESHOLD,
                    KEY_OFFLINE_GRACE_HOURS to DEFAULT_OFFLINE_GRACE_HOURS,
                    KEY_OEM_DELAY_OVERRIDES_JSON to DEFAULT_OEM_DELAYS_JSON,
                    KEY_BILLING_KILL_SWITCH to DEFAULT_BILLING_KILL_SWITCH
                )
            )
            rc.fetchAndActivate()
        } catch (e: Exception) {
            ObservabilityManager.recordNonFatal(context, "remote_config", e)
        }
    }

    fun getAodLaunchDelayMs(context: Context): Long {
        val base = configOrNull(context)?.getLong(KEY_AOD_LAUNCH_DELAY_MS)?.takeIf { it >= 0L }
            ?: DEFAULT_AOD_LAUNCH_DELAY_MS
        val overridesJson = getOemDelayOverridesJson(context)
        return OEMProfileResolver.resolveLaunchDelayOverrideMs(
            oemKey = OEMProfileResolver.current().oemKey,
            overridesJson = overridesJson,
            fallbackMs = base
        )
    }

    fun getAodCooldownMs(context: Context): Long =
        configOrNull(context)?.getLong(KEY_AOD_COOLDOWN_MS)?.takeIf { it in 200L..10_000L }
            ?: DEFAULT_AOD_COOLDOWN_MS

    fun getRepeatWindowMs(context: Context): Long =
        configOrNull(context)?.getLong(KEY_REPEAT_WINDOW_MS)?.takeIf { it in 30_000L..900_000L }
            ?: DEFAULT_REPEAT_WINDOW_MS

    fun getRepeatThreshold(context: Context): Int =
        (configOrNull(context)?.getLong(KEY_REPEAT_THRESHOLD)?.takeIf { it in 2L..5L }
            ?: DEFAULT_REPEAT_THRESHOLD).toInt()

    fun getOfflineGraceHours(context: Context): Long =
        configOrNull(context)?.getLong(KEY_OFFLINE_GRACE_HOURS)?.takeIf { it in 1L..168L }
            ?: DEFAULT_OFFLINE_GRACE_HOURS

    fun getOemDelayOverridesJson(context: Context): String =
        configOrNull(context)?.getString(KEY_OEM_DELAY_OVERRIDES_JSON)?.takeIf { it.isNotBlank() }
            ?: DEFAULT_OEM_DELAYS_JSON

    fun isBillingKillSwitchEnabled(context: Context): Boolean =
        configOrNull(context)?.getBoolean(KEY_BILLING_KILL_SWITCH) ?: DEFAULT_BILLING_KILL_SWITCH

    /** Validates JSON safely for diagnostics/tests. */
    fun parseDelayOverride(oemKey: String, json: String): Long? {
        return try {
            val obj = JSONObject(json)
            if (!obj.has(oemKey)) null else obj.getLong(oemKey).takeIf { it in 0L..2_000L }
        } catch (_: Exception) {
            null
        }
    }
}
