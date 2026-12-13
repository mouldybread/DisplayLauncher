package com.tpn.displaylauncher.esphome.noise

import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class NoiseKeyTest {
    private val key = ByteArray(32) { (it + 1).toByte() }
    private val text = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA="

    @Test
    fun `a key is written as 44 characters of base64`() {
        assertEquals(text, NoiseKey.encode(key))
        assertEquals(44, NoiseKey.encode(key).length)
    }

    @Test
    fun `the text reads back as the same key`() {
        assertArrayEquals(key, NoiseKey.decode(text))
    }

    @Test
    fun `text that is not a key gives null`() {
        assertNull(NoiseKey.decode(null))
        assertNull(NoiseKey.decode(""))
        assertNull(NoiseKey.decode("not base64 at all, not base64 at all!!!!"))
        assertNull(NoiseKey.decode(text.dropLast(4)))
        assertNull(NoiseKey.decode(text + "AAAA"))
        assertNull(NoiseKey.decode(" " + text.drop(1)))
    }

    @Test
    fun `the all zero key is refused as text`() {
        val zero = "A".repeat(43) + "="
        assertEquals(44, zero.length)
        assertNull(NoiseKey.decode(zero))
    }

    @Test
    fun `base64 of the wrong number of bytes gives null`() {
        assertNull(NoiseKey.decode("AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyAh"))
        assertNull(NoiseKey.decode("AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHw==".padEnd(44, '=')))
    }

    @Test
    fun `text that decodes but is not the canonical form is refused`() {
        val loose = text.dropLast(2) + "B="
        assertEquals(44, loose.length)
        assertNull(NoiseKey.decode(loose))
    }

    @Test
    fun `a generated key is 32 bytes and not all zero`() {
        val generated = NoiseKey.generate(Random(1))
        assertEquals(32, generated.size)
        assertFalse(X25519.isAllZero(generated))
        assertNotNull(NoiseKey.decode(NoiseKey.encode(generated)))
    }

    @Test
    fun `a random source that gives zeros first is asked again`() {
        var calls = 0
        val random = object : Random() {
            override fun nextBytes(bytes: ByteArray) {
                calls++
                if (calls == 1) bytes.fill(0) else bytes.fill(7)
            }
        }
        assertArrayEquals(ByteArray(32) { 7 }, NoiseKey.generate(random))
        assertEquals(2, calls)
    }

    @Test
    fun `encoding a key of the wrong size is refused`() {
        try {
            NoiseKey.encode(ByteArray(31))
            fail("Expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            // Expected.
        }
    }
}
