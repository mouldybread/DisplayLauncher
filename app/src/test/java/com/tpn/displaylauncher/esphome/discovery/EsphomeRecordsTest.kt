package com.tpn.displaylauncher.esphome.discovery

import com.tpn.displaylauncher.esphome.DeviceIdentity
import com.tpn.displaylauncher.esphome.EsphomeSettings
import com.tpn.displaylauncher.esphome.server.NoiseFrames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EsphomeRecordsTest {
    private val identity = DeviceIdentity(name = "display-launcher-1a2b", macAddress = "02:AB:CD:EF:01:23")

    private fun refused(block: () -> Unit): Boolean {
        try {
            block()
        } catch (e: IllegalArgumentException) {
            return true
        }
        return false
    }

    @Test
    fun `the record is the ESPHome service on port 6053 under the device name`() {
        val record = EsphomeRecords.build(identity, network = NetworkKind.WIFI)
        assertEquals("_esphomelib._tcp", record.serviceType)
        assertEquals(6053, record.port)
        assertEquals(EsphomeSettings.PORT, record.port)
        assertEquals("display-launcher-1a2b", record.serviceName)
    }

    @Test
    fun `the TXT records are the five, in ESPHome's order`() {
        val record = EsphomeRecords.build(identity, network = NetworkKind.WIFI)
        assertEquals(
            listOf(
                "friendly_name" to "Display Launcher",
                "version" to "2026.11.3",
                "mac" to "02abcdef0123",
                "network" to "wifi",
                "api_encryption" to "Noise_NNpsk0_25519_ChaChaPoly_SHA256"
            ),
            record.txt.toList()
        )
    }

    @Test
    fun `a device on ethernet says so, and a device on neither leaves the record out`() {
        assertEquals("ethernet", EsphomeRecords.build(identity, network = NetworkKind.ETHERNET).txt["network"])
        val unknown = EsphomeRecords.build(identity, network = null)
        assertFalse(unknown.txt.containsKey("network"))
        assertEquals(listOf("friendly_name", "version", "mac", "api_encryption"), unknown.txt.keys.toList())
    }

    @Test
    fun `nothing that describes an ESP build, and no key, is published`() {
        val txt = EsphomeRecords.build(identity, network = NetworkKind.WIFI).txt
        for (key in listOf(
            "platform", "board", "config_hash", "project_name", "project_version",
            "package_import_url", "ota_signed", "api_encryption_supported", "api_provisioning"
        )) {
            assertFalse("$key is published", txt.containsKey(key))
        }
    }

    @Test
    fun `the mac is the text of the server hello`() {
        val hello = NoiseFrames.serverHello(identity.name, identity.macAddress)
        // 01, size (2), protocol 01, then the name, a zero, the MAC, a zero.
        val parts = String(hello.copyOfRange(4, hello.size), Charsets.US_ASCII).split('\u0000')
        assertEquals(identity.name, parts[0])
        assertEquals(parts[1], EsphomeRecords.build(identity, network = null).txt["mac"])
        assertTrue(Regex("[0-9a-f]{12}").matches(parts[1]))
    }

    @Test
    fun `every key is printable ASCII without an equals sign and every pair fits`() {
        val record = EsphomeRecords.build(identity, network = NetworkKind.ETHERNET)
        for ((key, value) in record.txt) {
            assertTrue(key, key.isNotEmpty() && key.all { it in ' '..'~' && it != '=' })
            assertTrue(key, key.toByteArray().size + value.toByteArray().size < 255)
        }
    }

    @Test
    fun `a friendly name that is empty is left out and one that is too long is refused`() {
        assertFalse(EsphomeRecords.build(identity.copy(friendlyName = ""), network = null).txt.containsKey("friendly_name"))
        assertTrue(refused { EsphomeRecords.build(identity.copy(friendlyName = "x".repeat(300)), network = null) })
    }

    @Test
    fun `a name, a port or a MAC address that cannot be published is refused`() {
        assertTrue(refused { EsphomeRecords.build(identity.copy(name = ""), network = null) })
        assertTrue(refused { EsphomeRecords.build(identity.copy(name = "a".repeat(64)), network = null) })
        assertTrue(refused { EsphomeRecords.build(identity, port = 0, network = null) })
        assertTrue(refused { EsphomeRecords.build(identity, port = 65536, network = null) })
        assertTrue(refused { EsphomeRecords.build(identity.copy(macAddress = "02:AB:CD"), network = null) })
    }
}
