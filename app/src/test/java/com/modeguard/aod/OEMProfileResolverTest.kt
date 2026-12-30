package com.modeguard.aod

import com.modeguard.aod.core.OEMProfileResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OEMProfileResolverTest {

    @Test
    fun `resolves major android OEM profiles accurately`() {
        assertEquals("xiaomi", OEMProfileResolver.resolve("Xiaomi", "Mi").oemKey)
        assertEquals("redmi", OEMProfileResolver.resolve("Xiaomi", "Redmi").oemKey)
        assertEquals("poco", OEMProfileResolver.resolve("Xiaomi", "POCO").oemKey)
        assertEquals("samsung", OEMProfileResolver.resolve("samsung", "samsung").oemKey)
        assertEquals("oppo", OEMProfileResolver.resolve("OPPO", "OPPO").oemKey)
        assertEquals("realme", OEMProfileResolver.resolve("realme", "realme").oemKey)
        assertEquals("vivo", OEMProfileResolver.resolve("vivo", "vivo").oemKey)
        assertEquals("oneplus", OEMProfileResolver.resolve("OnePlus", "OnePlus").oemKey)
        assertEquals("google", OEMProfileResolver.resolve("Google", "google").oemKey)
        assertFalse(OEMProfileResolver.resolve("Google", "google").aggressiveBatteryKiller)
        assertTrue(OEMProfileResolver.resolve("Xiaomi", "Redmi").aggressiveBatteryKiller)
    }

    @Test
    fun `parses remote config oem delay overrides safely`() {
        val json = """{"xiaomi": 220, "samsung": 180}"""
        assertEquals(220L, OEMProfileResolver.resolveLaunchDelayOverrideMs("xiaomi", json, 120L))
        assertEquals(180L, OEMProfileResolver.resolveLaunchDelayOverrideMs("samsung", json, 120L))
        assertEquals(120L, OEMProfileResolver.resolveLaunchDelayOverrideMs("google", json, 120L))
        assertEquals(120L, OEMProfileResolver.resolveLaunchDelayOverrideMs("xiaomi", "bad-json", 120L))
    }
}
