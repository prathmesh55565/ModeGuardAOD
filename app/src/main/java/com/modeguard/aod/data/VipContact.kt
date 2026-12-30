package com.modeguard.aod.data

data class VipContact(
    val name: String,
    val phone: String
)

object PhoneUtils {
    fun normalize(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return if (digits.length > 10) digits.takeLast(10) else digits
    }

    fun matches(a: String?, b: String?): Boolean {
        if (a.isNullOrBlank() || b.isNullOrBlank()) return false
        val na = normalize(a)
        val nb = normalize(b)
        return na.length >= 4 && nb.length >= 4 && (na == nb || na.endsWith(nb) || nb.endsWith(na))
    }
}
