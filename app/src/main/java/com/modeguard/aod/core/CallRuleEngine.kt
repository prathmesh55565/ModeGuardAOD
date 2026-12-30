package com.modeguard.aod.core

import com.modeguard.aod.data.PhoneUtils
import com.modeguard.aod.data.QuietHours
import com.modeguard.aod.data.VipContact

enum class CallTransport {
    PSTN_CELLULAR,
    VOIP_UNSUPPORTED // WhatsApp/Telegram/etc. are outside PHONE_STATE domain boundary
}

enum class CallRuleReason {
    ACCESS_DENIED,
    VOIP_UNSUPPORTED,
    RULES_DISABLED,
    NORMAL_RINGER_ACTIVE,
    TOTAL_DND_STRICT_BLOCK,
    QUIET_HOURS_ACTIVE,
    MISSING_NUMBER,
    VIP_SNOOZED,
    VIP_MATCH,
    REPEAT_CALL_THRESHOLD_MET,
    NO_RULE_MATCH
}

data class CallRuleInput(
    val incomingNumberRaw: String?,
    val defaultRegion: String,
    val transport: CallTransport = CallTransport.PSTN_CELLULAR,
    val currentMode: GuardMode,
    val hasAccess: Boolean,
    val vipEnabled: Boolean,
    val allowVipInTotalDnd: Boolean,
    val repeatCallerEnabled: Boolean,
    val repeatWindowMs: Long = 180_000L,
    val repeatThreshold: Int = 2,
    val quietHours: QuietHours = QuietHours(),
    val currentMinuteOfDay: Int = 12 * 60,
    val nowMs: Long,
    val vipContacts: List<VipContact>,
    val recentCallsByE164: MutableMap<String, MutableList<Long>>
)

data class CallRuleDecision(
    val shouldAlert: Boolean,
    val reason: CallRuleReason,
    val callerLabel: String? = null,
    val normalizedE164: String? = null
)

/**
 * Pure, deterministic call-escalation engine:
 * - Normalizes numbers to E.164 using caller/SIM region
 * - Enforces explicit PSTN vs VoIP domain boundary
 * - Handles Total Silent DND strict mode vs VIP breakthrough
 * - Supports per-VIP snooze and overnight quiet hours
 * - Tracks sliding-window repeat callers (e.g. 2 calls in 180s)
 */
object CallRuleEngine {

    private const val HARDWARE_DUPLICATE_DEBOUNCE_MS = 1_500L

    fun evaluate(input: CallRuleInput): CallRuleDecision {
        if (!input.hasAccess) {
            return CallRuleDecision(false, CallRuleReason.ACCESS_DENIED)
        }
        if (input.transport == CallTransport.VOIP_UNSUPPORTED) {
            return CallRuleDecision(false, CallRuleReason.VOIP_UNSUPPORTED)
        }
        if (!input.vipEnabled && !input.repeatCallerEnabled) {
            return CallRuleDecision(false, CallRuleReason.RULES_DISABLED)
        }
        if (input.currentMode == GuardMode.RING) {
            return CallRuleDecision(false, CallRuleReason.NORMAL_RINGER_ACTIVE)
        }
        if (input.currentMode == GuardMode.TOTAL_DND && !input.allowVipInTotalDnd) {
            return CallRuleDecision(false, CallRuleReason.TOTAL_DND_STRICT_BLOCK)
        }
        if (input.incomingNumberRaw.isNullOrBlank()) {
            return CallRuleDecision(false, CallRuleReason.MISSING_NUMBER)
        }

        val e164 = PhoneUtils.toE164(input.incomingNumberRaw, input.defaultRegion)
        if (e164.length < 4) {
            return CallRuleDecision(false, CallRuleReason.MISSING_NUMBER)
        }

        val matchedVip = if (input.vipEnabled) {
            input.vipContacts.firstOrNull { !it.deleted && PhoneUtils.matches(e164, it.phoneE164, input.defaultRegion) }
        } else {
            null
        }

        if (matchedVip != null) {
            if (matchedVip.snoozeUntilMs > input.nowMs) {
                return CallRuleDecision(false, CallRuleReason.VIP_SNOOZED, matchedVip.name, e164)
            }
            return CallRuleDecision(true, CallRuleReason.VIP_MATCH, matchedVip.name, e164)
        }

        if (isWithinQuietHours(input.quietHours, input.currentMinuteOfDay)) {
            return CallRuleDecision(false, CallRuleReason.QUIET_HOURS_ACTIVE, normalizedE164 = e164)
        }

        if (input.repeatCallerEnabled) {
            val isRepeat = recordAndCheckRepeatCaller(
                history = input.recentCallsByE164,
                key = e164,
                nowMs = input.nowMs,
                windowMs = input.repeatWindowMs,
                threshold = input.repeatThreshold
            )
            if (isRepeat) {
                return CallRuleDecision(
                    shouldAlert = true,
                    reason = CallRuleReason.REPEAT_CALL_THRESHOLD_MET,
                    callerLabel = "Repeat Caller ($e164)",
                    normalizedE164 = e164
                )
            }
        }

        return CallRuleDecision(false, CallRuleReason.NO_RULE_MATCH, normalizedE164 = e164)
    }

    fun isWithinQuietHours(quietHours: QuietHours, minuteOfDay: Int): Boolean {
        if (!quietHours.enabled) return false
        val start = quietHours.startMinutes.coerceIn(0, 1439)
        val end = quietHours.endMinutes.coerceIn(0, 1439)
        if (start == end) return false
        val cur = minuteOfDay.coerceIn(0, 1439)
        return if (start < end) {
            cur in start until end
        } else {
            // Overnight wrap (e.g., 23:00 -> 07:00 or 22:30 -> 06:30)
            cur >= start || cur < end
        }
    }

    private fun recordAndCheckRepeatCaller(
        history: MutableMap<String, MutableList<Long>>,
        key: String,
        nowMs: Long,
        windowMs: Long,
        threshold: Int
    ): Boolean {
        val timestamps = history.getOrPut(key) { mutableListOf() }
        // Prune timestamps outside the sliding window.
        timestamps.removeAll { (nowMs - it) > windowMs || it > nowMs }

        // Avoid double-counting duplicate PHONE_STATE ringing broadcasts for the same call.
        val last = timestamps.lastOrNull()
        if (last == null || (nowMs - last) >= HARDWARE_DUPLICATE_DEBOUNCE_MS) {
            timestamps.add(nowMs)
        }
        return timestamps.size >= threshold.coerceAtLeast(2)
    }
}
