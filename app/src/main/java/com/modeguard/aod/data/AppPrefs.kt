package com.modeguard.aod.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object AppPrefs {
    private const val PREFS_NAME = "modeguard_prefs"
    private const val LEGACY_PREFS_NAME = "modeguard_billing_prefs"
    private const val KEY_MIGRATED = "legacy_migrated_v2"

    private const val KEY_TRIAL_START_MS = "trial_start_ms"
    private const val KEY_IS_SUBSCRIBED = "is_subscribed"

    private const val KEY_MONITOR_DESIRED = "monitor_desired"
    private const val KEY_POCKET_MODE = "pocket_mode_enabled"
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

    // Diagnostics
    private const val KEY_LAST_TRIGGER_TIME_MS = "diag_last_trigger_ms"
    private const val KEY_LAST_TRIGGER_RESULT = "diag_last_trigger_result"

    private const val DAY_MS = 24L * 60L * 60L * 1000L
    private const val TRIAL_DURATION_MS = 3L * DAY_MS
    private const val REPEAT_CALL_WINDOW_MS = 3L * 60L * 1000L
    const val NO_SAVED_FILTER = -1
    const val NO_SAVED_VOLUME = -1

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).also { p ->
            if (!p.getBoolean(KEY_MIGRATED, false)) {
                migrateLegacyPrefs(context.applicationContext, p)
            }
        }

    private fun migrateLegacyPrefs(appCtx: Context, target: android.content.SharedPreferences) {
        val legacy = appCtx.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        val editor = target.edit()
        if (legacy.all.isNotEmpty()) {
            legacy.all.forEach { (key, value) ->
                when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is String -> editor.putString(key, value)
                    is Float -> editor.putFloat(key, value)
                }
            }
            if (legacy.contains("aod_enabled")) {
                editor.putBoolean(KEY_MONITOR_DESIRED, legacy.getBoolean("aod_enabled", true))
            }
        }
        editor.putBoolean(KEY_MIGRATED, true).apply()
    }

    // --- Trial & Billing ---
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
        val now = System.currentTimeMillis()
        // Reject obvious clock rollback attempts relative to stored start time.
        if (now < start) return false
        return (now - start) < TRIAL_DURATION_MS
    }

    fun remainingTrialDays(context: Context): Int {
        ensureTrialInitialized(context)
        val start = prefs(context).getLong(KEY_TRIAL_START_MS, System.currentTimeMillis())
        val now = System.currentTimeMillis()
        if (now < start) return 0
        val remainingMs = (TRIAL_DURATION_MS - (now - start)).coerceAtLeast(0L)
        return ((remainingMs + DAY_MS - 1) / DAY_MS).toInt()
    }

    fun hasAccess(context: Context): Boolean = isSubscribed(context) || isTrialActive(context)

    // --- AOD Monitor ---
    fun isMonitorDesired(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MONITOR_DESIRED, false)
    fun setMonitorDesired(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_MONITOR_DESIRED, value).apply()
    }

    fun isPocketModeEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_POCKET_MODE, false)
    fun setPocketModeEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_POCKET_MODE, value).apply()
    }

    // --- VIP & Total Silent DND ---
    fun isVipEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_VIP_ENABLED, true)
    fun setVipEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_VIP_ENABLED, value).apply()
    }

    fun isTotalSilentDnd(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TOTAL_SILENT_DND, false)
    fun setTotalSilentDnd(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_TOTAL_SILENT_DND, value).apply()
    }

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

    // --- Saved Audio / Filter States ---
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

    // --- Diagnostics ---
    fun recordTrigger(context: Context, result: String) {
        prefs(context).edit()
            .putLong(KEY_LAST_TRIGGER_TIME_MS, System.currentTimeMillis())
            .putString(KEY_LAST_TRIGGER_RESULT, result)
            .apply()
    }

    fun getLastTriggerTimeMs(context: Context): Long =
        prefs(context).getLong(KEY_LAST_TRIGGER_TIME_MS, 0L)

    fun getLastTriggerResult(context: Context): String =
        prefs(context).getString(KEY_LAST_TRIGGER_RESULT, "No triggers yet") ?: "No triggers yet"

    // --- VIP Contacts ---
    fun getVipContacts(context: Context): List<VipContact> {
        val raw = prefs(context).getString(KEY_VIP_CONTACTS, "[]") ?: "[]"
        return try {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val phone = obj.optString("phone")
                    if (phone.isNotBlank()) {
                        add(VipContact(obj.optString("name").ifBlank { phone }, phone))
                    }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addVipContact(context: Context, name: String, phone: String): Boolean {
        val norm = PhoneUtils.normalize(phone)
        if (norm.length < 4) return false
        val current = getVipContacts(context).toMutableList()
        if (current.any { PhoneUtils.normalize(it.phone) == norm }) return false
        current.add(VipContact(name.trim().ifBlank { phone.trim() }, phone.trim()))
        saveVipContacts(context, current)
        return true
    }

    fun removeVipContact(context: Context, phone: String) {
        val target = PhoneUtils.normalize(phone)
        saveVipContacts(context, getVipContacts(context).filterNot { PhoneUtils.normalize(it.phone) == target })
    }

    private fun saveVipContacts(context: Context, contacts: List<VipContact>) {
        val array = JSONArray()
        contacts.forEach { c ->
            array.put(JSONObject().put("name", c.name).put("phone", c.phone))
        }
        prefs(context).edit().putString(KEY_VIP_CONTACTS, array.toString()).apply()
    }

    fun findMatchingVip(context: Context, incomingNumber: String?): VipContact? {
        if (incomingNumber.isNullOrBlank()) return null
        return getVipContacts(context).firstOrNull { PhoneUtils.matches(incomingNumber, it.phone) }
    }

    fun checkAndRecordRepeatCaller(context: Context, incomingNumber: String?): Boolean {
        if (incomingNumber.isNullOrBlank()) return false
        val norm = PhoneUtils.normalize(incomingNumber)
        if (norm.length < 4) return false

        val p = prefs(context)
        val now = System.currentTimeMillis()
        val lastNumber = p.getString(KEY_LAST_CALL_NUMBER, null)
        val lastTime = p.getLong(KEY_LAST_CALL_TIME_MS, 0L)

        val isRepeat = lastNumber == norm && (now - lastTime) in 1_500L..REPEAT_CALL_WINDOW_MS
        p.edit()
            .putString(KEY_LAST_CALL_NUMBER, norm)
            .putLong(KEY_LAST_CALL_TIME_MS, now)
            .apply()
        return isRepeat
    }
}
