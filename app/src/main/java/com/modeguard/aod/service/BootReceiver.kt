package com.modeguard.aod.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.modeguard.aod.core.ObservabilityManager
import com.modeguard.aod.core.PermissionHelper
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.widget.ModeGuardWidgetProvider

/**
 * Re-arms ScreenMonitorService and WorkManager watchdog on device reboot or app update
 * ONLY when the user explicitly opted in and required runtime permissions are granted.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        val appCtx = context.applicationContext
        ModeGuardWidgetProvider.refreshAll(appCtx)
        SyncWorker.schedulePeriodic(appCtx)
        SyncWorker.enqueueImmediateSync(appCtx)

        if (!AppPrefs.isMonitorDesired(appCtx)) return
        if (!AppPrefs.hasAccess(appCtx)) {
            ObservabilityManager.breadcrumb(appCtx, "boot", "Skipped restart: no active entitlement")
            return
        }

        val perms = PermissionHelper.checkAll(appCtx)
        if (!perms.notifications || !perms.overlay) {
            ObservabilityManager.breadcrumb(appCtx, "boot", "Skipped restart: missing POST_NOTIFICATIONS or overlay")
            AppPrefs.recordTrigger(appCtx, "Auto-start skipped: missing permission")
            return
        }

        try {
            ContextCompat.startForegroundService(
                appCtx,
                Intent(appCtx, ScreenMonitorService::class.java)
            )
            AppPrefs.recordTrigger(appCtx, "Auto-started after $action")
            ObservabilityManager.breadcrumb(appCtx, "boot", "Service restarted on $action")
        } catch (e: Exception) {
            AppPrefs.recordTrigger(appCtx, "Auto-start blocked: ${e.javaClass.simpleName}")
            ObservabilityManager.recordNonFatal(appCtx, "boot_restart", e, "Action: $action")
        }
    }
}
