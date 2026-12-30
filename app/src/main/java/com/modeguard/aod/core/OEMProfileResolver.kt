package com.modeguard.aod.core

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import java.util.Locale

data class OEMIntentTarget(
    val packageName: String,
    val className: String
)

data class OEMProfile(
    val oemKey: String,
    val displayName: String,
    val aggressiveBatteryKiller: Boolean,
    val defaultAodLaunchDelayMs: Long,
    val batteryGuide: String,
    val intentTargets: List<OEMIntentTarget>
)

object OEMProfileResolver {

    fun current(): OEMProfile = resolve(Build.MANUFACTURER, Build.BRAND)

    fun resolve(manufacturer: String?, brand: String?): OEMProfile {
        val token = "${manufacturer.orEmpty()} ${brand.orEmpty()}".lowercase(Locale.US)
        return when {
            token.contains("redmi") -> OEMProfile(
                oemKey = "redmi",
                displayName = "Redmi (HyperOS / MIUI)",
                aggressiveBatteryKiller = true,
                defaultAodLaunchDelayMs = 160L,
                batteryGuide = "MIUI / HyperOS: Enable Autostart, set Battery Saver to 'No restrictions', and lock ModeGuard AOD in Recents.",
                intentTargets = xiaomiTargets()
            )
            token.contains("poco") -> OEMProfile(
                oemKey = "poco",
                displayName = "POCO (HyperOS / MIUI)",
                aggressiveBatteryKiller = true,
                defaultAodLaunchDelayMs = 160L,
                batteryGuide = "MIUI / HyperOS: Enable Autostart, set Battery Saver to 'No restrictions', and lock ModeGuard AOD in Recents.",
                intentTargets = xiaomiTargets()
            )
            token.contains("xiaomi") -> OEMProfile(
                oemKey = "xiaomi",
                displayName = "Xiaomi (HyperOS / MIUI)",
                aggressiveBatteryKiller = true,
                defaultAodLaunchDelayMs = 160L,
                batteryGuide = "MIUI / HyperOS: Enable Autostart, set Battery Saver to 'No restrictions', and lock ModeGuard AOD in Recents.",
                intentTargets = xiaomiTargets()
            )
            token.contains("samsung") -> OEMProfile(
                oemKey = "samsung",
                displayName = "Samsung (One UI)",
                aggressiveBatteryKiller = true,
                defaultAodLaunchDelayMs = 140L,
                batteryGuide = "One UI: App Info → Battery → Unrestricted, and remove ModeGuard AOD from Sleeping / Deep sleeping apps.",
                intentTargets = listOf(
                    OEMIntentTarget("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
                    OEMIntentTarget("com.samsung.android.sm", "com.samsung.android.sm.ui.battery.BatteryActivity")
                )
            )
            token.contains("realme") -> OEMProfile(
                oemKey = "realme",
                displayName = "Realme (Realme UI)",
                aggressiveBatteryKiller = true,
                defaultAodLaunchDelayMs = 150L,
                batteryGuide = "Realme UI: App Info → Battery usage → enable Allow background activity & Allow foreground activity / Auto-launch.",
                intentTargets = oppoRealmeTargets()
            )
            token.contains("oppo") -> OEMProfile(
                oemKey = "oppo",
                displayName = "OPPO (ColorOS)",
                aggressiveBatteryKiller = true,
                defaultAodLaunchDelayMs = 150L,
                batteryGuide = "ColorOS: Enable Auto-launch and Allow background activity in App Info → Battery usage.",
                intentTargets = oppoRealmeTargets()
            )
            token.contains("oneplus") -> OEMProfile(
                oemKey = "oneplus",
                displayName = "OnePlus (OxygenOS)",
                aggressiveBatteryKiller = true,
                defaultAodLaunchDelayMs = 140L,
                batteryGuide = "OxygenOS: App Info → Battery usage → allow background & foreground activity and disable Sleep standby optimization.",
                intentTargets = listOf(
                    OEMIntentTarget("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
                    OEMIntentTarget("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity")
                ) + oppoRealmeTargets()
            )
            token.contains("vivo") || token.contains("iqoo") -> OEMProfile(
                oemKey = "vivo",
                displayName = "Vivo / iQOO (Funtouch / OriginOS)",
                aggressiveBatteryKiller = true,
                defaultAodLaunchDelayMs = 160L,
                batteryGuide = "FuntouchOS / OriginOS: Set Battery to 'Unrestricted' and enable High background power consumption + Autostart.",
                intentTargets = listOf(
                    OEMIntentTarget("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
                    OEMIntentTarget("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
                    OEMIntentTarget("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager")
                )
            )
            token.contains("google") -> OEMProfile(
                oemKey = "google",
                displayName = "Google Pixel",
                aggressiveBatteryKiller = false,
                defaultAodLaunchDelayMs = 120L,
                batteryGuide = "Pixel: Set App Info → App battery usage to 'Unrestricted' for reliable instant screen-off response.",
                intentTargets = emptyList()
            )
            else -> OEMProfile(
                oemKey = "generic",
                displayName = manufacturer?.takeIf { it.isNotBlank() } ?: "Android Device",
                aggressiveBatteryKiller = true,
                defaultAodLaunchDelayMs = 120L,
                batteryGuide = "Open App Info → Battery and select 'Unrestricted' so Android never kills the screen-off monitor.",
                intentTargets = emptyList()
            )
        }
    }

    fun buildSettingsIntentChain(context: Context): List<Intent> {
        val profile = current()
        val intents = mutableListOf<Intent>()
        profile.intentTargets.forEach { target ->
            intents.add(
                Intent().apply {
                    component = ComponentName(target.packageName, target.className)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
        intents.add(
            Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:${context.packageName}")
            )
        )
        intents.add(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}")
            )
        )
        return intents
    }

    fun resolveBestIntent(context: Context): Intent {
        val pm = context.packageManager
        for (intent in buildSettingsIntentChain(context)) {
            if (intent.resolveActivity(pm) != null) return intent
        }
        return Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        )
    }

    fun resolveLaunchDelayOverrideMs(
        oemKey: String,
        overridesJson: String,
        fallbackMs: Long
    ): Long {
        return try {
            val obj = JSONObject(overridesJson)
            if (obj.has(oemKey)) obj.getLong(oemKey).coerceIn(0L, 2_000L) else fallbackMs
        } catch (_: Exception) {
            fallbackMs
        }
    }

    fun diagnosticsMetadata(): Map<String, String> {
        val p = current()
        return mapOf(
            "oem_key" to p.oemKey,
            "oem_display" to p.displayName,
            "manufacturer" to Build.MANUFACTURER.orEmpty(),
            "brand" to Build.BRAND.orEmpty(),
            "model" to Build.MODEL.orEmpty(),
            "sdk_int" to Build.VERSION.SDK_INT.toString(),
            "aggressive_killer" to p.aggressiveBatteryKiller.toString()
        )
    }

    private fun xiaomiTargets() = listOf(
        OEMIntentTarget("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
        OEMIntentTarget("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
    )

    private fun oppoRealmeTargets() = listOf(
        OEMIntentTarget("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
        OEMIntentTarget("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
        OEMIntentTarget("com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity")
    )
}
