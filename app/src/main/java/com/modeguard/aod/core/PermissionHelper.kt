package com.modeguard.aod.core

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat

data class PermissionStatus(
    val overlay: Boolean,
    val dnd: Boolean,
    val notifications: Boolean,
    val phone: Boolean,
    val unrestrictedBattery: Boolean
) {
    val missingCount: Int
        get() = listOf(overlay, dnd, notifications, phone, unrestrictedBattery).count { !it }

    val coreAodReady: Boolean
        get() = overlay && notifications
}

object PermissionHelper {

    fun checkAll(context: Context): PermissionStatus = PermissionStatus(
        overlay = hasOverlay(context),
        dnd = hasDnd(context),
        notifications = hasNotifications(context),
        phone = hasPhone(context),
        unrestrictedBattery = hasUnrestrictedBattery(context)
    )

    fun hasOverlay(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun hasDnd(context: Context): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return nm.isNotificationPolicyAccessGranted
    }

    fun hasNotifications(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else true

    fun hasPhone(context: Context): Boolean {
        val p = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        val c = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_CALL_LOG
        ) == PackageManager.PERMISSION_GRANTED
        return p && c
    }

    fun hasUnrestrictedBattery(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun overlaySettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))

    fun dndSettingsIntent(): Intent =
        Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)

    fun batterySettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))

    fun fallbackBatteryListIntent(): Intent =
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)

    fun appDetailsIntent(context: Context): Intent = OEMProfileResolver.resolveBestIntent(context)

    fun oemBatteryTip(): String = OEMProfileResolver.current().batteryGuide
}
