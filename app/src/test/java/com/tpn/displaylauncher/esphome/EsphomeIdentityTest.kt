package com.tpn.displaylauncher.esphome

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EsphomeIdentityTest {
    private class MapStore(val values: MutableMap<String, String> = mutableMapOf()) : TextStore {
        override fun getString(key: String): String? = values[key]
        override fun putString(key: String, value: String) {
            values[key] = value
        }
    }

    @Test
    fun `the name and the MAC address are made once and kept`() {
        val map = MapStore()
        val first = EsphomeIdentityStore(map, Random(1)).identity()
        val second = EsphomeIdentityStore(map, Random(2)).identity()
        assertEquals(first, second)
        assertEquals(first.name, map.values[EsphomeIdentityStore.KEY_NAME])
        assertEquals(first.macAddress, map.values[EsphomeIdentityStore.KEY_MAC])
    }

    @Test
    fun `the name is a valid ESPHome device name`() {
        val name = EsphomeIdentityStore(MapStore(), Random(3)).identity().name
        assertTrue(name, Regex("display-launcher-[0-9a-f]{4}").matches(name))
        assertTrue(name.length <= 31)
    }

    @Test
    fun `the MAC address is locally administered and not multicast`() {
        for (seed in 1L..50L) {
            val mac = EsphomeIdentityStore(MapStore(), Random(seed)).identity().macAddress
            assertTrue(mac, Regex("[0-9A-F]{2}(:[0-9A-F]{2}){5}").matches(mac))
            val firstByte = mac.substring(0, 2).toInt(16)
            assertEquals(mac, 2, firstByte and 0x03)
        }
    }

    @Test
    fun `a stored value that is not in the right form is replaced`() {
        val map = MapStore(
            mutableMapOf(
                EsphomeIdentityStore.KEY_NAME to "Not A Name",
                EsphomeIdentityStore.KEY_MAC to "aa:bb:cc:dd:ee:ff"
            )
        )
        val identity = EsphomeIdentityStore(map, Random(4)).identity()
        assertNotEquals("Not A Name", identity.name)
        assertNotEquals("aa:bb:cc:dd:ee:ff", identity.macAddress)
        assertEquals(identity.name, map.values[EsphomeIdentityStore.KEY_NAME])
        assertEquals(identity.macAddress, map.values[EsphomeIdentityStore.KEY_MAC])
    }

    @Test
    fun `the identity does not claim to be an ESP`() {
        val identity = EsphomeIdentityStore(MapStore(), Random(5)).identity()
        assertEquals("2026.11.3", identity.esphomeVersion)
        assertEquals("Android app", identity.model)
        assertEquals("Display Launcher", identity.manufacturer)
        assertEquals("Display Launcher", identity.friendlyName)
    }
}
