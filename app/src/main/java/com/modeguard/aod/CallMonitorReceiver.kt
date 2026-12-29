package com.modeguard.aod

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.telephony.TelephonyManager

class CallMonitorReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            VipAlertPlayer.ACTION_STOP_VIP_ALERT -> {
                VipAlertPlayer.stop(context)
            }

            AudioManager.RINGER_MODE_CHANGED_ACTION,
            NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> {
                ModeGuardWidgetProvider.refreshAll(context)
            }

            TelephonyManager.ACTION_PHONE_STATE_CHANGED -> {
                handlePhoneState(context, intent)
            }
        }
    }

    private fun handlePhoneState(context: Context, intent: Intent) {
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return

        when (state) {
            TelephonyManager.EXTRA_STATE_IDLE,
            TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                VipAlertPlayer.stop(context)
            }

            TelephonyManager.EXTRA_STATE_RINGING -> {
                if (!ModeGuardPrefs.hasAccess(context)) return
                if (!ModeGuardPrefs.isVipEnabled(context) && !ModeGuardPrefs.isRepeatCallerEnabled(context)) {
                    return
                }

                // Respect Total Silent DND strict mode: if Total Silent DND is active
                // and VIP bypass is OFF, keep even VIP/repeat calls totally silent.
                val currentMode = DndController.getCurrentMode(context)
                if (currentMode == GuardMode.TOTAL_DND && !ModeGuardPrefs.isVipBypassTotalSilent(context)) {
                    return
                }

                // Only trigger override if device is currently quiet or in DND.
                if (!DndController.isQuietOrDnd(context)) return

                @Suppress("DEPRECATION")
                val incomingNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
                if (incomingNumber.isNullOrBlank()) return

                val matchedVip = if (ModeGuardPrefs.isVipEnabled(context)) {
                    ModeGuardPrefs.findMatchingVip(context, incomingNumber)
                } else {
                    null
                }

                val isRepeat = if (ModeGuardPrefs.isRepeatCallerEnabled(context)) {
                    ModeGuardPrefs.checkAndRecordRepeatCaller(context, incomingNumber)
                } else {
                    false
                }

                if (matchedVip != null) {
                    VipAlertPlayer.startAlert(context, matchedVip.name, incomingNumber = incomingNumber)
                } else if (isRepeat) {
                    VipAlertPlayer.startAlert(context, "Repeat Caller ($incomingNumber)", incomingNumber = incomingNumber)
                }
            }
        }
    }
}
