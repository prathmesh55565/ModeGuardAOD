package com.modeguard.aod.data

import android.content.Context
import android.telephony.TelephonyManager
import com.google.i18n.phonenumbers.PhoneNumberUtil
import java.util.Locale

data class VipContact(
    val name: String,
    val phone: String,
    val phoneE164: String = PhoneUtils.toE164(phone, "IN"),
    val snoozeUntilMs: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis(),
    val deleted: Boolean = false
)

data class QuietHours(
    val enabled: Boolean = false,
    val startMinutes: Int = 23 * 60, // 23:00
    val endMinutes: Int = 7 * 60     // 07:00
)

data class SyncQueueItem(
    val entityType: String, // "settings" | "vip_upsert" | "vip_delete" | "device"
    val entityId: String,
    val version: Long,
    val updatedAt: Long,
    val payloadJson: String
)

object PhoneUtils {
    private val phoneUtil = PhoneNumberUtil.getInstance()

    fun detectDefaultRegion(context: Context): String {
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val sim = tm?.simCountryIso?.uppercase(Locale.US)
        if (!sim.isNullOrBlank() && sim.length == 2) return sim
        val network = tm?.networkCountryIso?.uppercase(Locale.US)
        if (!network.isNullOrBlank() && network.length == 2) return network
        val localeCountry = Locale.getDefault().country.uppercase(Locale.US)
        return if (localeCountry.length == 2) localeCountry else "IN"
    }

    /**
     * Converts raw phone input into canonical E.164 (e.g. "+919876543210").
     * Falls back cleanly to a normalized "+<digits>" / digits string if unparseable.
     */
    fun toE164(raw: String, defaultRegion: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return try {
            val parsed = phoneUtil.parse(trimmed, defaultRegion.uppercase(Locale.US))
            if (phoneUtil.isValidNumber(parsed) || phoneUtil.isPossibleNumber(parsed)) {
                phoneUtil.format(parsed, PhoneNumberUtil.PhoneNumberFormat.E164)
            } else {
                fallbackE164(trimmed)
            }
        } catch (_: Exception) {
            fallbackE164(trimmed)
        }
    }

    private fun fallbackE164(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        if (digits.isEmpty()) return ""
        return if (raw.startsWith("+") && digits.length in 7..15) "+$digits" else digits
    }

    fun normalize(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return if (digits.length > 10) digits.takeLast(10) else digits
    }

    fun matches(a: String?, b: String?, defaultRegion: String = "IN"): Boolean {
        if (a.isNullOrBlank() || b.isNullOrBlank()) return false
        val e164A = toE164(a, defaultRegion)
        val e164B = toE164(b, defaultRegion)
        if (e164A.startsWith("+") && e164B.startsWith("+") && e164A == e164B) {
            return true
        }
        val na = normalize(a)
        val nb = normalize(b)
        return na.length >= 4 && nb.length >= 4 && (na == nb || na.endsWith(nb) || nb.endsWith(na))
    }
}
