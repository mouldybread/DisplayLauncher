package com.tpn.displaylauncher.esphome.noise

import java.util.Base64
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoiseKeyTest {
    private val key = ByteArray(32) { (it + 1).toByte() }
    private val text = NoiseKey.encode(key)

    @Test
    fun `a key is 44 characters of standard base64 and decodes back`() {
        assertEquals(44, text.length)
        assertTrue(text.endsWith("="))
        assertEquals("AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=", text)
        assertArrayEquals(key, NoiseKey.decode(text))
    }

    @Test
    fun `a generated key is 32 bytes and never all zero`() {
        val zeroThenSeven = object : Random() {
            var calls = 0
            override fun nextBytes(bytes: ByteArray) {
                if (calls++ == 0) bytes.fill(0) else bytes.fill(7)
            }
        }
        val generated = NoiseKey.generate(zeroThenSeven)
        assertEquals(32, generated.size)
        assertEquals(2, zeroThenSeven.calls)
        assertTrue(generated.all { it == 7.toByte() })
        assertFalse(NoiseKey.generate(Random(1)).all { it == 0.toByte() })
    }

    @Test
    fun `the all zero key is refused when read`() {
        assertNull(NoiseKey.decode(Base64.getEncoder().encodeToString(ByteArray(32))))
    }

    @Test
    fun `text that is not exactly a key is refused`() {
        assertNull(NoiseKey.decode(null))
        assertNull(NoiseKey.decode(""))
        assertNull(NoiseKey.decode(text.dropLast(1)))
        assertNull(NoiseKey.decode(text + "A"))
        assertNull(NoiseKey.decode(text.dropLast(1) + "!"))
        assertNull(NoiseKey.decode(" " + text.drop(1)))
        assertNull(NoiseKey.decode(text.dropLast(2) + "\n="))
    }

    @Test
    fun `text of 44 characters that decodes to another size is refused`() {
        // 33 bytes make 44 characters with no padding; 31 bytes make 44 with one.
        val thirtyThree = Base64.getEncoder().encodeToString(ByteArray(33) { 1 })
        val thirtyOne = Base64.getEncoder().encodeToString(ByteArray(31) { 1 })
        assertEquals(44, thirtyThree.length)
        assertEquals(44, thirtyOne.length)
        assertNull(NoiseKey.decode(thirtyThree))
        assertNull(NoiseKey.decode(thirtyOne))
    }

    @Test
    fun `the url safe alphabet and a missing padding are refused`() {
        val high = ByteArray(32) { 0xFB.toByte() }
        val standard = NoiseKey.encode(high)
        assertTrue(standard.contains('+') || standard.contains('/'))
        assertNotNull(NoiseKey.decode(standard))
        assertNull(NoiseKey.decode(standard.replace('+', '-').replace('/', '_')))
        assertNull(NoiseKey.decode(standard.dropLast(1)))
    }

    @Test
    fun `a form with extra bits that decodes to the same bytes is refused`() {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val value = alphabet.indexOf(text[42])
        assertEquals(0, value % 4)
        val variant = text.substring(0, 42) + alphabet[value + 1] + "="
        assertNull(NoiseKey.decode(variant))
    }

    @Test
    fun `a key of the wrong size is not encoded`() {
        var refused = 0
        try { NoiseKey.encode(ByteArray(31)) } catch (e: IllegalArgumentException) { refused++ }
        try { NoiseKey.encode(ByteArray(33)) } catch (e: IllegalArgumentException) { refused++ }
        assertEquals(2, refused)
    }
}
