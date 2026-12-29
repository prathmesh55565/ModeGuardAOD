package com.modeguard.aod

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class VipContact(
    val name: String,
    val phone: String
)

object ModeGuardPrefs {
    private const val PREFS_NAME = "modeguard_billing_prefs"
    private const val KEY_TRIAL_START_MS = "trial_start_ms"
    private const val KEY_IS_SUBSCRIBED = "is_subscribed"

    private const val KEY_AOD_ENABLED = "aod_enabled"
    private const val KEY_MONITOR_RUNNING = "monitor_running"
    private const val KEY_VIP_ENABLED = "vip_enabled"
    private const val KEY_TOTAL_SILENT_DND = "total_silent_dnd"
    private const val KEY_VIP_BYPASS_TOTAL_SILENT = "vip_bypass_total_silent"
    private const val KEY_REPEAT_CALLER_ENABLED = "repeat_caller_enabled"
    private const val KEY_VIP_CONTACTS = "vip_contacts_json"
    private const val KEY_LAST_CALL_NUMBER = "last_call_number"
    private const val KEY_LAST_CALL_TIME_MS = "last_call_time_ms"
    private const val KEY_PREV_FILTER = "prev_interruption_filter"
    private const val KEY_SAVED_RING_VOL = "saved_ring_vol"
    private const val KEY_SAVED_ALARM_VOL = "saved_alarm_vol"

    private const val DAY_MS = 24L * 60L * 60L * 1000L
    private const val TRIAL_DURATION_MS = 3L * DAY_MS
    private const val REPEAT_CALL_WINDOW_MS = 3L * 60L * 1000L
    const val NO_SAVED_FILTER = -1
    const val NO_SAVED_VOLUME = -1

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun ensureTrialInitialized(context: Context) {
        val p = prefs(context)
        if (!p.contains(KEY_TRIAL_START_MS)) {
            p.edit().putLong(KEY_TRIAL_START_MS, System.currentTimeMillis()).apply()
        }
    }

    fun isSubscribed(context: Context): Boolean = prefs(context).getBoolean(KEY_IS_SUBSCRIBED, false)

    fun setSubscribed(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_IS_SUBSCRIBED, value).apply()
    }

    fun isTrialActive(context: Context): Boolean {
        ensureTrialInitialized(context)
        val start = prefs(context).getLong(KEY_TRIAL_START_MS, System.currentTimeMillis())
        return (System.currentTimeMillis() - start) < TRIAL_DURATION_MS
    }

    fun remainingTrialDays(context: Context): Int {
        ensureTrialInitialized(context)
        val start = prefs(context).getLong(KEY_TRIAL_START_MS, System.currentTimeMillis())
        val remainingMs = (TRIAL_DURATION_MS - (System.currentTimeMillis() - start)).coerceAtLeast(0L)
        return ((remainingMs + DAY_MS - 1) / DAY_MS).toInt()
    }

    fun hasAccess(context: Context): Boolean = isSubscribed(context) || isTrialActive(context)

    fun getPlanStatusLabel(context: Context): String {
        return when {
            isSubscribed(context) -> "Pro Active (₹20/year)"
            isTrialActive(context) -> "3-Day Free Trial • ${remainingTrialDays(context)}d left"
            else -> "Trial Expired • ₹20/year to unlock"
        }
    }

    fun isAodEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_AOD_ENABLED, true)
    fun setAodEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_AOD_ENABLED, value).apply()
    }

    fun isMonitorRunning(context: Context): Boolean = prefs(context).getBoolean(KEY_MONITOR_RUNNING, false)
    fun setMonitorRunning(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_MONITOR_RUNNING, value).apply()
    }

    fun isVipEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_VIP_ENABLED, true)
    fun setVipEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_VIP_ENABLED, value).apply()
    }

    fun isTotalSilentDnd(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TOTAL_SILENT_DND, false)
    fun setTotalSilentDnd(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_TOTAL_SILENT_DND, value).apply()
    }

    // false = Total Silent DND mutes even VIP calls; true = VIP calls still ring loudly via alarm audio
    fun isVipBypassTotalSilent(context: Context): Boolean =
        prefs(context).getBoolean(KEY_VIP_BYPASS_TOTAL_SILENT, false)
    fun setVipBypassTotalSilent(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_VIP_BYPASS_TOTAL_SILENT, value).apply()
    }

    fun isRepeatCallerEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_REPEAT_CALLER_ENABLED, true)
    fun setRepeatCallerEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_REPEAT_CALLER_ENABLED, value).apply()
    }

    fun getSavedPreviousFilter(context: Context): Int =
        prefs(context).getInt(KEY_PREV_FILTER, NO_SAVED_FILTER)
    fun setSavedPreviousFilter(context: Context, filter: Int) {
        prefs(context).edit().putInt(KEY_PREV_FILTER, filter).apply()
    }

    fun getSavedRingVolume(context: Context): Int =
        prefs(context).getInt(KEY_SAVED_RING_VOL, NO_SAVED_VOLUME)
    fun setSavedRingVolume(context: Context, volume: Int) {
        prefs(context).edit().putInt(KEY_SAVED_RING_VOL, volume).apply()
    }

    fun getSavedAlarmVolume(context: Context): Int =
        prefs(context).getInt(KEY_SAVED_ALARM_VOL, NO_SAVED_VOLUME)
    fun setSavedAlarmVolume(context: Context, volume: Int) {
        prefs(context).edit().putInt(KEY_SAVED_ALARM_VOL, volume).apply()
    }

    fun getVipContacts(context: Context): List<VipContact> {
        val raw = prefs(context).getString(KEY_VIP_CONTACTS, "[]") ?: "[]"
        val list = mutableListOf<VipContact>()
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val name = obj.optString("name").ifBlank { "VIP" }
                val phone = obj.optString("phone")
                if (phone.isNotBlank()) {
                    list.add(VipContact(name, phone))
                }
            }
        } catch (_: Exception) {
            return emptyList()
        }
        return list
    }

    fun addVipContact(context: Context, name: String, phone: String): Boolean {
        val normalizedNew = normalizePhone(phone)
        if (normalizedNew.length < 4) return false
        val current = getVipContacts(context).toMutableList()
        val exists = current.any { normalizePhone(it.phone) == normalizedNew }
        if (exists) return false
        current.add(VipContact(name.trim().ifBlank { phone.trim() }, phone.trim()))
        saveVipContacts(context, current)
        return true
    }

    fun removeVipContact(context: Context, phone: String) {
        val target = normalizePhone(phone)
        val filtered = getVipContacts(context).filterNot { normalizePhone(it.phone) == target }
        saveVipContacts(context, filtered)
    }

    private fun saveVipContacts(context: Context, contacts: List<VipContact>) {
        val array = JSONArray()
        for (c in contacts) {
            val obj = JSONObject()
            obj.put("name", c.name)
            obj.put("phone", c.phone)
            array.put(obj)
        }
        prefs(context).edit().putString(KEY_VIP_CONTACTS, array.toString()).apply()
    }

    fun findMatchingVip(context: Context, incomingNumber: String?): VipContact? {
        if (incomingNumber.isNullOrBlank()) return null
        val normIncoming = normalizePhone(incomingNumber)
        if (normIncoming.length < 4) return null
        return getVipContacts(context).firstOrNull {
            val normVip = normalizePhone(it.phone)
            normVip.length >= 4 && (normIncoming == normVip ||
                normIncoming.endsWith(normVip) ||
                normVip.endsWith(normIncoming))
        }
    }

    fun checkAndRecordRepeatCaller(context: Context, incomingNumber: String?): Boolean {
        if (incomingNumber.isNullOrBlank()) return false
        val normIncoming = normalizePhone(incomingNumber)
        if (normIncoming.length < 4) return false

        val p = prefs(context)
        val now = System.currentTimeMillis()
        val lastNumber = p.getString(KEY_LAST_CALL_NUMBER, null)
        val lastTime = p.getLong(KEY_LAST_CALL_TIME_MS, 0L)

        val isRepeat = lastNumber == normIncoming && (now - lastTime) in 1_500L..REPEAT_CALL_WINDOW_MS
        p.edit()
            .putString(KEY_LAST_CALL_NUMBER, normIncoming)
            .putLong(KEY_LAST_CALL_TIME_MS, now)
            .apply()
        return isRepeat
    }

    fun normalizePhone(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return if (digits.length > 10) digits.takeLast(10) else digits
    }
}
