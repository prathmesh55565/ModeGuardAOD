package com.modeguard.aod.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.modeguard.aod.core.VipAlertPlayer

/**
 * Non-exported internal receiver for the VIP alert notification "Stop Alert" action
 * so external apps cannot broadcast ACTION_STOP_VIP_ALERT to dismiss active alerts.
 */
class VipAlertStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == VipAlertPlayer.ACTION_STOP_VIP_ALERT) {
            VipAlertPlayer.stop(context)
        }
    }
}
