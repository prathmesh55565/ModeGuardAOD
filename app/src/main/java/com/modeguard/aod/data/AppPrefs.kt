package com.modeguard.aod.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Unified local persistence layer:
 * - Standard prefs hold non-sensitive operational flags & fast-path receiver config.
 * - EncryptedSharedPreferences holds server entitlement, auth anchors, and installation ID
 *   (with safe Keystore-failure fallback on broken OEM ROMs).
 * - Preserves full public API compatibility with existing UI classes.
 */
object AppPrefs {
    private const val PREFS_NAME = "modeguard_prefs"
    private const val SECURE_PREFS_NAME = "modeguard_secure_prefs"
    private const val LEGACY_PREFS_NAME = "modeguard_billing_prefs"
    private const val KEY_MIGRATED = "legacy_migrated_v2"
    const val SCHEMA_VERSION = 2

    private const val KEY_TRIAL_START_MS = "trial_start_ms"
    private const val KEY_IS_SUBSCRIBED = "is_subscribed"
    private const val KEY_INSTALLATION_ID = "installation_id"
    private const val KEY_SETTINGS_VERSION = "settings_version"
    private const val KEY_SETTINGS_UPDATED_AT = "settings_updated_at"

    private const val KEY_MONITOR_DESIRED = "monitor_desired"
    private const val KEY_AOD_DURATION_SEC = "aod_duration_sec"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_POCKET_MODE = "pocket_mode_enabled"
    private const val KEY_VIP_ENABLED = "vip_enabled"
    private const val KEY_TOTAL_SILENT_DND = "total_silent_dnd"
    private const val KEY_VIP_BYPASS_TOTAL_SILENT = "vip_bypass_total_silent"
    private const val KEY_REPEAT_CALLER_ENABLED = "repeat_caller_enabled"
    private const val KEY_REPEAT_WINDOW_SEC = "repeat_window_sec"
    private const val KEY_REPEAT_THRESHOLD = "repeat_threshold"
    private const val KEY_QUIET_HOURS_ENABLED = "quiet_hours_enabled"
    private const val KEY_QUIET_START_MIN = "quiet_start_min"
    private const val KEY_QUIET_END_MIN = "quiet_end_min"

    private const val KEY_VIP_CONTACTS = "vip_contacts_json"
    private const val KEY_SYNC_QUEUE = "offline_sync_queue_json"
    private const val KEY_CALL_HISTORY_JSON = "recent_calls_json"
    private const val KEY_RECENT_BREAKTHROUGHS_JSON = "recent_breakthroughs_json"
    private const val KEY_PREV_FILTER = "prev_interruption_filter"
    private const val KEY_SAVED_RING_VOL = "saved_ring_vol"
    private const val KEY_SAVED_ALARM_VOL = "saved_alarm_vol"

    // Encrypted entitlement keys
    private const val SEC_UID = "ent_uid"
    private const val SEC_PLAN_STATUS = "ent_plan_status"
    private const val SEC_TRIAL_CLAIMED_AT = "ent_trial_claimed_at"
    private const val SEC_TRIAL_ENDS_AT = "ent_trial_ends_at"
    private const val SEC_PLAN_EXPIRY_AT = "ent_plan_expiry_at"
    private const val SEC_PRODUCT_ID = "ent_product_id"
    private const val SEC_LAST_ORDER_ID = "ent_last_order_id"
    private const val SEC_SERVER_ISSUED_AT = "ent_server_issued_at"
    private const val SEC_ELAPSED_ANCHOR = "ent_elapsed_anchor"
    private const val SEC_SIGNATURE = "ent_signature"
    private const val SEC_LAST_SYNC_MS = "ent_last_sync_ms"

    // Diagnostics
    private const val KEY_LAST_TRIGGER_TIME_MS = "diag_last_trigger_ms"
    private const val KEY_LAST_TRIGGER_RESULT = "diag_last_trigger_result"
    private const val KEY_LAST_MODE_DIAGNOSTIC = "diag_last_mode_switch"
    private const val KEY_LAST_HEALTH_SUMMARY = "diag_last_health_summary"
    private const val KEY_LAST_VOIP_NOTE_MS = "diag_last_voip_note_ms"

    private const val DAY_MS = 24L * 60L * 60L * 1000L
    private const val TRIAL_DURATION_MS = 3L * DAY_MS
    const val NO_SAVED_FILTER = -1
    const val NO_SAVED_VOLUME = -1

    @Volatile
    private var cachedSecurePrefs: SharedPreferences? = null

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).also { p ->
            if (!p.getBoolean(KEY_MIGRATED, false)) {
                migrateLegacyPrefs(context.applicationContext, p)
            }
        }

    fun securePrefs(context: Context): SharedPreferences {
        cachedSecurePrefs?.let { return it }
        synchronized(this) {
            cachedSecurePrefs?.let { return it }
            val appCtx = context.applicationContext
            val created = try {
                val masterKey = MasterKey.Builder(appCtx)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                EncryptedSharedPreferences.create(
                    appCtx,
                    SECURE_PREFS_NAME,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
            } catch (_: Exception) {
                // Fallback for devices with corrupted Keystore hardware modules.
                appCtx.getSharedPreferences("${SECURE_PREFS_NAME}_fallback", Context.MODE_PRIVATE)
            }
            cachedSecurePrefs = created
            return created
        }
    }

    private fun migrateLegacyPrefs(appCtx: Context, target: SharedPreferences) {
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

    // --- Stable Installation ID ---
    fun getInstallationId(context: Context): String {
        val sp = securePrefs(context)
        val existing = sp.getString(KEY_INSTALLATION_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val generated = UUID.randomUUID().toString()
        sp.edit().putString(KEY_INSTALLATION_ID, generated).apply()
        return generated
    }

    // --- Encrypted Server Entitlement Cache ---
    fun saveEntitlementSnapshot(context: Context, snapshot: EntitlementSnapshot) {
        val ed = securePrefs(context).edit()
            .putString(SEC_UID, snapshot.uid)
            .putString(SEC_PLAN_STATUS, snapshot.planStatus.wireValue)
            .putLong(SEC_SERVER_ISSUED_AT, snapshot.serverIssuedAtMs)
            .putLong(SEC_ELAPSED_ANCHOR, snapshot.elapsedRealtimeAnchorMs)
            .putLong(SEC_LAST_SYNC_MS, System.currentTimeMillis())

        if (snapshot.trialClaimedAtMs != null) ed.putLong(SEC_TRIAL_CLAIMED_AT, snapshot.trialClaimedAtMs)
        else ed.remove(SEC_TRIAL_CLAIMED_AT)
        if (snapshot.trialEndsAtMs != null) ed.putLong(SEC_TRIAL_ENDS_AT, snapshot.trialEndsAtMs)
        else ed.remove(SEC_TRIAL_ENDS_AT)
        if (snapshot.planExpiryAtMs != null) ed.putLong(SEC_PLAN_EXPIRY_AT, snapshot.planExpiryAtMs)
        else ed.remove(SEC_PLAN_EXPIRY_AT)
        if (snapshot.productId != null) ed.putString(SEC_PRODUCT_ID, snapshot.productId)
        else ed.remove(SEC_PRODUCT_ID)
        if (snapshot.lastOrderId != null) ed.putString(SEC_LAST_ORDER_ID, snapshot.lastOrderId)
        else ed.remove(SEC_LAST_ORDER_ID)
        if (snapshot.signature != null) ed.putString(SEC_SIGNATURE, snapshot.signature)
        else ed.remove(SEC_SIGNATURE)

        ed.apply()
    }

    fun getEntitlementSnapshot(context: Context): EntitlementSnapshot? {
        val sp = securePrefs(context)
        val uid = sp.getString(SEC_UID, null) ?: return null
        val issuedAt = sp.getLong(SEC_SERVER_ISSUED_AT, 0L)
        if (issuedAt <= 0L) return null
        return EntitlementSnapshot(
            uid = uid,
            planStatus = PlanStatus.fromWire(sp.getString(SEC_PLAN_STATUS, null)),
            trialClaimedAtMs = if (sp.contains(SEC_TRIAL_CLAIMED_AT)) sp.getLong(SEC_TRIAL_CLAIMED_AT, 0L) else null,
            trialEndsAtMs = if (sp.contains(SEC_TRIAL_ENDS_AT)) sp.getLong(SEC_TRIAL_ENDS_AT, 0L) else null,
            planExpiryAtMs = if (sp.contains(SEC_PLAN_EXPIRY_AT)) sp.getLong(SEC_PLAN_EXPIRY_AT, 0L) else null,
            productId = sp.getString(SEC_PRODUCT_ID, null),
            lastOrderId = sp.getString(SEC_LAST_ORDER_ID, null),
            serverIssuedAtMs = issuedAt,
            elapsedRealtimeAnchorMs = sp.getLong(SEC_ELAPSED_ANCHOR, 0L),
            signature = sp.getString(SEC_SIGNATURE, null)
        )
    }

    fun clearEntitlementSnapshot(context: Context) {
        securePrefs(context).edit()
            .remove(SEC_UID)
            .remove(SEC_PLAN_STATUS)
            .remove(SEC_TRIAL_CLAIMED_AT)
            .remove(SEC_TRIAL_ENDS_AT)
            .remove(SEC_PLAN_EXPIRY_AT)
            .remove(SEC_PRODUCT_ID)
            .remove(SEC_LAST_ORDER_ID)
            .remove(SEC_SERVER_ISSUED_AT)
            .remove(SEC_ELAPSED_ANCHOR)
            .remove(SEC_SIGNATURE)
            .remove(SEC_LAST_SYNC_MS)
            .apply()
    }

    fun getLastEntitlementSyncMs(context: Context): Long =
        securePrefs(context).getLong(SEC_LAST_SYNC_MS, 0L)

    // --- Backwards-Compatible Trial & Billing API (delegates to server snapshot when present) ---
    fun ensureTrialInitialized(context: Context) {
        // Only initialize local anchor when Firebase backend is not yet configured.
        val sp = securePrefs(context)
        if (!sp.contains(KEY_TRIAL_START_MS)) {
            sp.edit().putLong(KEY_TRIAL_START_MS, System.currentTimeMillis()).apply()
        }
    }

    fun isSubscribed(context: Context): Boolean {
        val snap = getEntitlementSnapshot(context)
        if (snap != null) {
            return snap.planStatus == PlanStatus.ACTIVE || snap.planStatus == PlanStatus.GRACE
        }
        return securePrefs(context).getBoolean(KEY_IS_SUBSCRIBED, false)
    }

    fun setSubscribed(context: Context, value: Boolean) {
        securePrefs(context).edit().putBoolean(KEY_IS_SUBSCRIBED, value).apply()
    }

    fun isTrialActive(context: Context): Boolean {
        val snap = getEntitlementSnapshot(context)
        if (snap != null) {
            val eval = EntitlementEvaluator.evaluate(
                snapshot = snap,
                currentWallMs = System.currentTimeMillis(),
                currentElapsedMs = android.os.SystemClock.elapsedRealtime()
            )
            return eval.effectiveStatus == PlanStatus.TRIAL && eval.hasAccess
        }
        ensureTrialInitialized(context)
        val start = securePrefs(context).getLong(KEY_TRIAL_START_MS, System.currentTimeMillis())
        val now = System.currentTimeMillis()
        if (now < start) return false
        return (now - start) < TRIAL_DURATION_MS
    }

    fun remainingTrialDays(context: Context): Int {
        val snap = getEntitlementSnapshot(context)
        val now = System.currentTimeMillis()
        if (snap != null && snap.trialEndsAtMs != null) {
            val remainingMs = (snap.trialEndsAtMs - now).coerceAtLeast(0L)
            return ((remainingMs + DAY_MS - 1) / DAY_MS).toInt()
        }
        ensureTrialInitialized(context)
        val start = securePrefs(context).getLong(KEY_TRIAL_START_MS, now)
        if (now < start) return 0
        val remainingMs = (TRIAL_DURATION_MS - (now - start)).coerceAtLeast(0L)
        return ((remainingMs + DAY_MS - 1) / DAY_MS).toInt()
    }

    fun hasAccess(context: Context): Boolean {
        val snap = getEntitlementSnapshot(context)
        if (snap != null) {
            return EntitlementEvaluator.evaluate(
                snapshot = snap,
                currentWallMs = System.currentTimeMillis(),
                currentElapsedMs = android.os.SystemClock.elapsedRealtime()
            ).hasAccess
        }
        return isSubscribed(context) || isTrialActive(context)
    }

    // --- Settings + Sync Versioning ---
    fun getSettingsVersion(context: Context): Long = prefs(context).getLong(KEY_SETTINGS_VERSION, 1L)
    fun getSettingsUpdatedAt(context: Context): Long = prefs(context).getLong(KEY_SETTINGS_UPDATED_AT, 0L)

    private fun bumpSettingsMutation(context: Context) {
        val now = System.currentTimeMillis()
        val nextVer = getSettingsVersion(context) + 1L
        prefs(context).edit()
            .putLong(KEY_SETTINGS_VERSION, nextVer)
            .putLong(KEY_SETTINGS_UPDATED_AT, now)
            .apply()
        enqueueSyncItem(context, "settings", "main", nextVer, now, buildSettingsJson(context, nextVer, now).toString())
    }

    fun buildSettingsJson(context: Context, version: Long = getSettingsVersion(context), updatedAt: Long = getSettingsUpdatedAt(context)): JSONObject {
        val qh = getQuietHours(context)
        return JSONObject()
            .put("themeMode", getThemeMode(context))
            .put("aodEnabled", isMonitorDesired(context))
            .put("aodDurationSec", getAodDurationSec(context))
            .put("allowVipInDnd", isVipBypassTotalSilent(context))
            .put("vipAlarmOverride", isVipEnabled(context))
            .put("repeatCallerEnabled", isRepeatCallerEnabled(context))
            .put("repeatWindowSec", getRepeatWindowSec(context))
            .put("repeatThreshold", getRepeatThreshold(context))
            .put(
                "quietHours",
                JSONObject()
                    .put("enabled", qh.enabled)
                    .put("startMinutes", qh.startMinutes)
                    .put("endMinutes", qh.endMinutes)
            )
            .put("schemaVersion", SCHEMA_VERSION)
            .put("version", version)
            .put("updatedAt", updatedAt)
    }

    fun applyRemoteSettings(context: Context, remote: Map<String, Any?>, remoteUpdatedAtMs: Long) {
        if (remoteUpdatedAtMs <= getSettingsUpdatedAt(context)) return
        val ed = prefs(context).edit()
        (remote["themeMode"] as? String)?.let { ed.putString(KEY_THEME_MODE, it) }
        (remote["aodEnabled"] as? Boolean)?.let { ed.putBoolean(KEY_MONITOR_DESIRED, it) }
        (remote["aodDurationSec"] as? Number)?.let { ed.putInt(KEY_AOD_DURATION_SEC, it.toInt()) }
        (remote["allowVipInDnd"] as? Boolean)?.let { ed.putBoolean(KEY_VIP_BYPASS_TOTAL_SILENT, it) }
        (remote["vipAlarmOverride"] as? Boolean)?.let { ed.putBoolean(KEY_VIP_ENABLED, it) }
        (remote["repeatCallerEnabled"] as? Boolean)?.let { ed.putBoolean(KEY_REPEAT_CALLER_ENABLED, it) }
        (remote["repeatWindowSec"] as? Number)?.let { ed.putInt(KEY_REPEAT_WINDOW_SEC, it.toInt()) }
        (remote["repeatThreshold"] as? Number)?.let { ed.putInt(KEY_REPEAT_THRESHOLD, it.toInt()) }
        val qh = remote["quietHours"] as? Map<*, *>
        if (qh != null) {
            (qh["enabled"] as? Boolean)?.let { ed.putBoolean(KEY_QUIET_HOURS_ENABLED, it) }
            (qh["startMinutes"] as? Number)?.let { ed.putInt(KEY_QUIET_START_MIN, it.toInt()) }
            (qh["endMinutes"] as? Number)?.let { ed.putInt(KEY_QUIET_END_MIN, it.toInt()) }
        }
        ed.putLong(KEY_SETTINGS_UPDATED_AT, remoteUpdatedAtMs).apply()
    }

    fun getThemeMode(context: Context): String = prefs(context).getString(KEY_THEME_MODE, "oled_dark") ?: "oled_dark"
    fun setThemeMode(context: Context, mode: String) {
        prefs(context).edit().putString(KEY_THEME_MODE, mode).apply()
        bumpSettingsMutation(context)
    }

    fun getAodDurationSec(context: Context): Int = prefs(context).getInt(KEY_AOD_DURATION_SEC, 10)
    fun setAodDurationSec(context: Context, seconds: Int) {
        prefs(context).edit().putInt(KEY_AOD_DURATION_SEC, seconds.coerceIn(3, 60)).apply()
        bumpSettingsMutation(context)
    }

    fun isMonitorDesired(context: Context): Boolean = prefs(context).getBoolean(KEY_MONITOR_DESIRED, false)
    fun setMonitorDesired(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_MONITOR_DESIRED, value).apply()
        bumpSettingsMutation(context)
    }

    fun isPocketModeEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_POCKET_MODE, false)
    fun setPocketModeEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_POCKET_MODE, value).apply()
    }

    fun isVipEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_VIP_ENABLED, true)
    fun setVipEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_VIP_ENABLED, value).apply()
        bumpSettingsMutation(context)
    }

    fun isTotalSilentDnd(context: Context): Boolean = prefs(context).getBoolean(KEY_TOTAL_SILENT_DND, false)
    fun setTotalSilentDnd(context: Context, value: Boolean) {
        if (isTotalSilentDnd(context) == value) return
        prefs(context).edit().putBoolean(KEY_TOTAL_SILENT_DND, value).apply()
    }

    fun isVipBypassTotalSilent(context: Context): Boolean =
        prefs(context).getBoolean(KEY_VIP_BYPASS_TOTAL_SILENT, false)
    fun setVipBypassTotalSilent(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_VIP_BYPASS_TOTAL_SILENT, value).apply()
        bumpSettingsMutation(context)
    }

    fun isRepeatCallerEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_REPEAT_CALLER_ENABLED, true)
    fun setRepeatCallerEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_REPEAT_CALLER_ENABLED, value).apply()
        bumpSettingsMutation(context)
    }

    fun getRepeatWindowSec(context: Context): Int = prefs(context).getInt(KEY_REPEAT_WINDOW_SEC, 180)
    fun getRepeatThreshold(context: Context): Int = prefs(context).getInt(KEY_REPEAT_THRESHOLD, 2)

    fun getQuietHours(context: Context): QuietHours = QuietHours(
        enabled = prefs(context).getBoolean(KEY_QUIET_HOURS_ENABLED, false),
        startMinutes = prefs(context).getInt(KEY_QUIET_START_MIN, 23 * 60),
        endMinutes = prefs(context).getInt(KEY_QUIET_END_MIN, 7 * 60)
    )

    fun setQuietHours(context: Context, quietHours: QuietHours) {
        prefs(context).edit()
            .putBoolean(KEY_QUIET_HOURS_ENABLED, quietHours.enabled)
            .putInt(KEY_QUIET_START_MIN, quietHours.startMinutes.coerceIn(0, 1439))
            .putInt(KEY_QUIET_END_MIN, quietHours.endMinutes.coerceIn(0, 1439))
            .apply()
        bumpSettingsMutation(context)
    }

    // --- Saved Audio / Filter States ---
    fun getSavedPreviousFilter(context: Context): Int = prefs(context).getInt(KEY_PREV_FILTER, NO_SAVED_FILTER)
    fun setSavedPreviousFilter(context: Context, filter: Int) {
        if (getSavedPreviousFilter(context) == filter) return
        prefs(context).edit().putInt(KEY_PREV_FILTER, filter).apply()
    }

    fun getSavedRingVolume(context: Context): Int = prefs(context).getInt(KEY_SAVED_RING_VOL, NO_SAVED_VOLUME)
    fun setSavedRingVolume(context: Context, volume: Int) {
        prefs(context).edit().putInt(KEY_SAVED_RING_VOL, volume).apply()
    }

    fun getSavedAlarmVolume(context: Context): Int = prefs(context).getInt(KEY_SAVED_ALARM_VOL, NO_SAVED_VOLUME)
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

    fun getLastTriggerTimeMs(context: Context): Long = prefs(context).getLong(KEY_LAST_TRIGGER_TIME_MS, 0L)
    fun getLastTriggerResult(context: Context): String =
        prefs(context).getString(KEY_LAST_TRIGGER_RESULT, "No triggers yet") ?: "No triggers yet"

    fun recordModeSwitchDiagnostic(context: Context, result: String) {
        prefs(context).edit()
            .putString(KEY_LAST_MODE_DIAGNOSTIC, result)
            .apply()
    }

    fun getLastModeSwitchDiagnostic(context: Context): String =
        prefs(context).getString(KEY_LAST_MODE_DIAGNOSTIC, "") ?: ""

    fun setLastHealthSummary(context: Context, summary: String) {
        prefs(context).edit().putString(KEY_LAST_HEALTH_SUMMARY, summary).apply()
    }
    fun getLastHealthSummary(context: Context): String =
        prefs(context).getString(KEY_LAST_HEALTH_SUMMARY, "Unknown") ?: "Unknown"

    fun recordVoipBoundaryNote(context: Context) {
        prefs(context).edit().putLong(KEY_LAST_VOIP_NOTE_MS, System.currentTimeMillis()).apply()
    }

    // --- VIP Contacts (E.164 normalized + queued for Firestore sync) ---
    fun getVipContacts(context: Context): List<VipContact> {
        val raw = prefs(context).getString(KEY_VIP_CONTACTS, "[]") ?: "[]"
        val region = PhoneUtils.detectDefaultRegion(context)
        return try {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    if (obj.optBoolean("deleted", false)) continue
                    val phone = obj.optString("phone")
                    if (phone.isNotBlank()) {
                        val e164 = obj.optString("phoneE164").ifBlank { PhoneUtils.toE164(phone, region) }
                        add(
                            VipContact(
                                name = obj.optString("name").ifBlank { phone },
                                phone = phone,
                                phoneE164 = e164,
                                snoozeUntilMs = obj.optLong("snoozeUntilMs", 0L),
                                updatedAt = obj.optLong("updatedAt", 0L)
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addVipContact(context: Context, name: String, phone: String): Boolean {
        val region = PhoneUtils.detectDefaultRegion(context)
        val e164 = PhoneUtils.toE164(phone, region)
        val norm = PhoneUtils.normalize(phone)
        if (norm.length < 4) return false

        val current = getVipContacts(context).toMutableList()
        if (current.any { PhoneUtils.matches(it.phoneE164, e164, region) }) return false

        val now = System.currentTimeMillis()
        val contact = VipContact(
            name = name.trim().ifBlank { phone.trim() },
            phone = phone.trim(),
            phoneE164 = e164,
            snoozeUntilMs = 0L,
            updatedAt = now
        )
        current.add(contact)
        saveVipContacts(context, current)

        val contactId = e164.ifBlank { norm }
        val payload = JSONObject()
            .put("displayName", contact.name)
            .put("phoneE164", contact.phoneE164)
            .put("snoozeUntilMs", contact.snoozeUntilMs)
            .put("updatedAt", now)
            .toString()
        enqueueSyncItem(context, "vip_upsert", contactId, now, now, payload)
        return true
    }

    fun removeVipContact(context: Context, phone: String) {
        val region = PhoneUtils.detectDefaultRegion(context)
        val e164 = PhoneUtils.toE164(phone, region)
        val remaining = getVipContacts(context).filterNot { PhoneUtils.matches(it.phone, phone, region) }
        saveVipContacts(context, remaining)

        val now = System.currentTimeMillis()
        val contactId = e164.ifBlank { PhoneUtils.normalize(phone) }
        enqueueSyncItem(context, "vip_delete", contactId, now, now, "{}")
    }

    fun replaceVipContactsFromRemote(context: Context, remoteContacts: List<VipContact>) {
        saveVipContacts(context, remoteContacts.filterNot { it.deleted })
    }

    private fun saveVipContacts(context: Context, contacts: List<VipContact>) {
        val array = JSONArray()
        contacts.forEach { c ->
            array.put(
                JSONObject()
                    .put("name", c.name)
                    .put("phone", c.phone)
                    .put("phoneE164", c.phoneE164)
                    .put("snoozeUntilMs", c.snoozeUntilMs)
                    .put("updatedAt", c.updatedAt)
                    .put("deleted", c.deleted)
            )
        }
        prefs(context).edit().putString(KEY_VIP_CONTACTS, array.toString()).apply()
    }

    fun findMatchingVip(context: Context, incomingNumber: String?): VipContact? {
        if (incomingNumber.isNullOrBlank()) return null
        val region = PhoneUtils.detectDefaultRegion(context)
        return getVipContacts(context).firstOrNull { PhoneUtils.matches(incomingNumber, it.phoneE164, region) }
    }

    // --- Sliding-Window Repeat Caller History (supports configurable threshold & window) ---
    fun getRecentCallsMap(context: Context): MutableMap<String, MutableList<Long>> {
        val raw = prefs(context).getString(KEY_CALL_HISTORY_JSON, "{}") ?: "{}"
        val map = mutableMapOf<String, MutableList<Long>>()
        try {
            val obj = JSONObject(raw)
            obj.keys().forEach { key ->
                val arr = obj.optJSONArray(key) ?: return@forEach
                val times = mutableListOf<Long>()
                for (i in 0 until arr.length()) times.add(arr.optLong(i))
                map[key] = times
            }
        } catch (_: Exception) {
        }
        return map
    }

    fun saveRecentCallsMap(
        context: Context,
        map: Map<String, List<Long>>,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = 15L * 60L * 1000L,
        maxNumbers: Int = 50
    ) {
        val pruned = map.entries
            .map { (key, list) ->
                key to list.filter { ts -> ts in (nowMs - maxAgeMs)..nowMs }.takeLast(10)
            }
            .filter { it.second.isNotEmpty() }
            .sortedByDescending { it.second.maxOrNull() ?: 0L }
            .take(maxNumbers)

        val obj = JSONObject()
        pruned.forEach { (key, list) ->
            val arr = JSONArray()
            list.forEach { arr.put(it) }
            obj.put(key, arr)
        }
        prefs(context).edit().putString(KEY_CALL_HISTORY_JSON, obj.toString()).apply()
    }

    // --- Recent Actual Breakthroughs (VIP & repeat-caller alerts only, capped at 20) ---
    data class BreakthroughEntry(
        val label: String,
        val phoneE164: String,
        val timestampMs: Long,
        val reason: String
    )

    fun recordBreakthrough(
        context: Context,
        label: String,
        phoneE164: String,
        timestampMs: Long = System.currentTimeMillis(),
        reason: String
    ) {
        val existing = getRecentBreakthroughs(context).toMutableList()
        existing.add(0, BreakthroughEntry(label, phoneE164, timestampMs, reason))
        val trimmed = existing.take(20)
        val arr = JSONArray()
        trimmed.forEach { entry ->
            arr.put(
                JSONObject()
                    .put("label", entry.label)
                    .put("phoneE164", entry.phoneE164)
                    .put("timestampMs", entry.timestampMs)
                    .put("reason", entry.reason)
            )
        }
        prefs(context).edit().putString(KEY_RECENT_BREAKTHROUGHS_JSON, arr.toString()).apply()
    }

    fun getRecentBreakthroughs(context: Context): List<BreakthroughEntry> {
        val raw = prefs(context).getString(KEY_RECENT_BREAKTHROUGHS_JSON, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val ts = o.optLong("timestampMs", 0L)
                    if (ts <= 0L) continue
                    add(
                        BreakthroughEntry(
                            label = o.optString("label").ifBlank { o.optString("phoneE164") },
                            phoneE164 = o.optString("phoneE164"),
                            timestampMs = ts,
                            reason = o.optString("reason")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    // --- Offline-First Sync Queue (Last-Write-Wins by updatedAt) ---
    fun enqueueSyncItem(
        context: Context,
        entityType: String,
        entityId: String,
        version: Long,
        updatedAt: Long,
        payloadJson: String
    ) {
        val queue = getSyncQueue(context).toMutableList()
        // Coalesce pending mutations for the same (entityType, entityId) keeping latest updatedAt.
        queue.removeAll { it.entityId == entityId && (it.entityType == entityType || (entityType.startsWith("vip_") && it.entityType.startsWith("vip_"))) }
        queue.add(SyncQueueItem(entityType, entityId, version, updatedAt, payloadJson))
        saveSyncQueue(context, queue)

        // Trigger an immediate connected sync when Firebase is configured (no-op if WorkManager unavailable).
        try {
            if (com.google.firebase.FirebaseApp.getApps(context.applicationContext).isNotEmpty()) {
                com.modeguard.aod.service.SyncWorker.enqueueImmediateSync(context.applicationContext)
            }
        } catch (_: Exception) {
        }
    }

    fun getSyncQueue(context: Context): List<SyncQueueItem> {
        val raw = prefs(context).getString(KEY_SYNC_QUEUE, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        SyncQueueItem(
                            entityType = o.optString("entityType"),
                            entityId = o.optString("entityId"),
                            version = o.optLong("version", 1L),
                            updatedAt = o.optLong("updatedAt", 0L),
                            payloadJson = o.optString("payloadJson", "{}")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveSyncQueue(context: Context, items: List<SyncQueueItem>) {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(
                JSONObject()
                    .put("entityType", item.entityType)
                    .put("entityId", item.entityId)
                    .put("version", item.version)
                    .put("updatedAt", item.updatedAt)
                    .put("payloadJson", item.payloadJson)
            )
        }
        prefs(context).edit().putString(KEY_SYNC_QUEUE, arr.toString()).apply()
    }

    fun clearAllUserDataLocal(context: Context) {
        prefs(context).edit().clear().putBoolean(KEY_MIGRATED, true).apply()
        securePrefs(context).edit().clear().apply()
    }
}
