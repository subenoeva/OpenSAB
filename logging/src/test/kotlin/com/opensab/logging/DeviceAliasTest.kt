package com.opensab.logging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceAliasTest {

    @Test
    fun `one device keeps its alias whatever the case of its address`() {
        assertEquals(DeviceAlias.of("02:00:00:AB:CD:EF"), DeviceAlias.of("02:00:00:ab:cd:ef"))
    }

    @Test
    fun `two devices are told apart and neither is identified`() {
        val first = DeviceAlias.of("02:00:00:AB:CD:01")
        assertNotEquals(first, DeviceAlias.of("02:00:00:AB:CD:02"))
        assertTrue(first.matches(Regex("""device#\d+""")))
        assertFalse(first.contains("AB"))
    }

    @Test
    fun `no address is no device`() = assertEquals("unknown device", DeviceAlias.of(null))
}
