package com.modeguard.aod.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import com.modeguard.aod.core.DndController
import com.modeguard.aod.core.GuardMode
import com.modeguard.aod.core.VipAlertPlayer
import com.modeguard.aod.data.AppPrefs

class CallMonitorReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            VipAlertPlayer.ACTION_STOP_VIP_ALERT -> VipAlertPlayer.stop(context)
            TelephonyManager.ACTION_PHONE_STATE_CHANGED -> handlePhoneState(context, intent)
        }
    }

    private fun handlePhoneState(context: Context, intent: Intent) {
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return

        when (state) {
            TelephonyManager.EXTRA_STATE_IDLE,
            TelephonyManager.EXTRA_STATE_OFFHOOK -> VipAlertPlayer.stop(context)

            TelephonyManager.EXTRA_STATE_RINGING -> {
                if (!AppPrefs.hasAccess(context)) return
                if (!AppPrefs.isVipEnabled(context) && !AppPrefs.isRepeatCallerEnabled(context)) return

                val currentMode = DndController.getCurrentMode(context)
                if (currentMode == GuardMode.TOTAL_DND && !AppPrefs.isVipBypassTotalSilent(context)) {
                    return
                }
                if (!DndController.isQuietOrDnd(context)) return

                @Suppress("DEPRECATION")
                val incomingNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
                if (incomingNumber.isNullOrBlank()) return

                val matchedVip = if (AppPrefs.isVipEnabled(context)) {
                    AppPrefs.findMatchingVip(context, incomingNumber)
                } else {
                    null
                }
                val isRepeat = if (AppPrefs.isRepeatCallerEnabled(context)) {
                    AppPrefs.checkAndRecordRepeatCaller(context, incomingNumber)
                } else {
                    false
                }

                if (matchedVip != null) {
                    VipAlertPlayer.startAlert(context, matchedVip.name, incomingNumber = incomingNumber)
                } else if (isRepeat) {
                    VipAlertPlayer.startAlert(
                        context,
                        "Repeat Caller ($incomingNumber)",
                        incomingNumber = incomingNumber
                    )
                }
            }
        }
    }
}
