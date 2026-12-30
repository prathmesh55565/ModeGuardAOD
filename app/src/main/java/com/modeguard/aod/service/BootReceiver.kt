package com.modeguard.aod.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.modeguard.aod.core.PermissionHelper
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.widget.ModeGuardWidgetProvider

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        ModeGuardWidgetProvider.refreshAll(context)

        if (!AppPrefs.isMonitorDesired(context)) return
        if (!AppPrefs.hasAccess(context)) return
        if (!PermissionHelper.checkAll(context).coreAodReady) return

        try {
            ContextCompat.startForegroundService(
                context,
                Intent(context, ScreenMonitorService::class.java)
            )
            AppPrefs.recordTrigger(context, "Auto-started after reboot/update")
        } catch (e: Exception) {
            AppPrefs.recordTrigger(context, "Auto-start blocked: ${e.javaClass.simpleName}")
        }
    }
}
