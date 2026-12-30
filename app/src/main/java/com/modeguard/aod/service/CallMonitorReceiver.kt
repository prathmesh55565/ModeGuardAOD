package com.modeguard.aod.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import com.modeguard.aod.core.CallRuleEngine
import com.modeguard.aod.core.CallRuleInput
import com.modeguard.aod.core.CallTransport
import com.modeguard.aod.core.ObservabilityManager
import com.modeguard.aod.core.RemoteConfigManager
import com.modeguard.aod.core.RingerModeController
import com.modeguard.aod.core.VipAlertPlayer
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.data.PhoneUtils
import java.util.Calendar

/**
 * Handles system PSTN/cellular call state broadcasts via CallRuleEngine.
 *
 * Explicit domain boundary: VoIP apps (WhatsApp, Telegram, Signal, etc.) do NOT emit
 * standard PHONE_STATE ringing intents with caller numbers and are unsupported here.
 */
class CallMonitorReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == TelephonyManager.ACTION_PHONE_STATE_CHANGED) {
            handlePhoneState(context, intent)
        }
    }

    private fun handlePhoneState(context: Context, intent: Intent) {
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return

        when (state) {
            TelephonyManager.EXTRA_STATE_IDLE,
            TelephonyManager.EXTRA_STATE_OFFHOOK -> VipAlertPlayer.stop(context)

            TelephonyManager.EXTRA_STATE_RINGING -> {
                val appCtx = context.applicationContext
                @Suppress("DEPRECATION")
                val incomingNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)

                val nowMs = System.currentTimeMillis()
                val cal = Calendar.getInstance()
                val minuteOfDay = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
                val history = AppPrefs.getRecentCallsMap(appCtx)

                val decision = CallRuleEngine.evaluate(
                    CallRuleInput(
                        incomingNumberRaw = incomingNumber,
                        defaultRegion = PhoneUtils.detectDefaultRegion(appCtx),
                        transport = CallTransport.PSTN_CELLULAR,
                        currentMode = RingerModeController.refreshSnapshot(appCtx, "call_monitor").mode,
                        hasAccess = AppPrefs.hasAccess(appCtx),
                        vipEnabled = AppPrefs.isVipEnabled(appCtx),
                        allowVipInTotalDnd = AppPrefs.isVipBypassTotalSilent(appCtx),
                        repeatCallerEnabled = AppPrefs.isRepeatCallerEnabled(appCtx),
                        repeatWindowMs = RemoteConfigManager.getRepeatWindowMs(appCtx),
                        repeatThreshold = RemoteConfigManager.getRepeatThreshold(appCtx),
                        quietHours = AppPrefs.getQuietHours(appCtx),
                        currentMinuteOfDay = minuteOfDay,
                        nowMs = nowMs,
                        vipContacts = AppPrefs.getVipContacts(appCtx),
                        recentCallsByE164 = history
                    )
                )

                AppPrefs.saveRecentCallsMap(appCtx, history, nowMs)
                ObservabilityManager.breadcrumb(appCtx, "call_rule", "reason=${decision.reason} alert=${decision.shouldAlert}")

                if (decision.shouldAlert && decision.callerLabel != null) {
                    AppPrefs.recordBreakthrough(
                        context = appCtx,
                        label = decision.callerLabel,
                        phoneE164 = decision.normalizedE164 ?: incomingNumber.orEmpty(),
                        timestampMs = nowMs,
                        reason = decision.reason.name
                    )
                    VipAlertPlayer.startAlert(
                        context = appCtx,
                        callerLabel = decision.callerLabel,
                        incomingNumber = decision.normalizedE164 ?: incomingNumber
                    )
                }
            }
        }
    }
}
