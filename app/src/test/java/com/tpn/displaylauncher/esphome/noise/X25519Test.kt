package com.tpn.displaylauncher.esphome.noise

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The vectors of RFC 7748 sections 5.2 and 6.1. */
class X25519Test {
    private fun hex(text: String): ByteArray =
        ByteArray(text.length / 2) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private val base = ByteArray(32).also { it[0] = 9 }

    @Test
    fun `the first vector of section 5 2`() {
        val out = X25519.scalarMult(
            hex("a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4"),
            hex("e6db6867583030db3594c1a424b15f7c726624ec26b3353b10a903a6d0ab1c4c")
        )
        assertEquals("c3da55379de9c6908e94ea4df28d084f32eccf03491c71f754b4075577a28552", toHex(out))
    }

    @Test
    fun `the second vector of section 5 2`() {
        val out = X25519.scalarMult(
            hex("4b66e9d4d1b4673c5ad22691957d6af5c11b6421e0ea01d42ca4169e7918ba0d"),
            hex("e5210f12786811d3f4b7959d0538ae2c31dbe7106fc03c3efc4cd549c715a493")
        )
        assertEquals("95cbde9476e8907d7aade45cb4b873f88b595a68799fa152e6f8f7647aac7957", toHex(out))
    }

    @Test
    fun `the iterated vector after one and after a thousand rounds`() {
        var k = base
        var u = base
        var afterOne = ""
        for (i in 1..1000) {
            val next = X25519.scalarMult(k, u)
            u = k
            k = next
            if (i == 1) afterOne = toHex(k)
        }
        assertEquals("422c8e7a6227d7bca1350b3e2bb7279f7897b87bb6854b783c60e80311ae3079", afterOne)
        assertEquals("684cf59ba83309552800ef566f2f4d3c1c3887c49360e3875f2eb94d99532c51", toHex(k))
    }

    @Test
    fun `the key exchange of section 6 1`() {
        val alicePrivate = hex("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
        val bobPrivate = hex("5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb")
        val alicePublic = X25519.publicKey(alicePrivate)
        val bobPublic = X25519.publicKey(bobPrivate)
        assertEquals("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a", toHex(alicePublic))
        assertEquals("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f", toHex(bobPublic))
        val expected = "4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742"
        assertEquals(expected, toHex(X25519.scalarMult(alicePrivate, bobPublic)))
        assertEquals(expected, toHex(X25519.scalarMult(bobPrivate, alicePublic)))
    }

    @Test
    fun `both sides of any key pair get the same secret`() {
        val a = ByteArray(32) { (it * 7 + 1).toByte() }
        val b = ByteArray(32) { (it * 13 + 5).toByte() }
        assertArrayEquals(
            X25519.scalarMult(a, X25519.publicKey(b)),
            X25519.scalarMult(b, X25519.publicKey(a))
        )
    }

    @Test
    fun `a point of low order gives all zeros`() {
        val scalar = ByteArray(32) { (it + 1).toByte() }
        val zeroPoint = ByteArray(32)
        val onePoint = ByteArray(32).also { it[0] = 1 }
        assertTrue(X25519.isAllZero(X25519.scalarMult(scalar, zeroPoint)))
        assertTrue(X25519.isAllZero(X25519.scalarMult(scalar, onePoint)))
        assertFalse(X25519.isAllZero(X25519.scalarMult(scalar, base)))
    }

    @Test
    fun `the top bit of the point is ignored`() {
        val scalar = ByteArray(32) { (it + 3).toByte() }
        val point = X25519.publicKey(ByteArray(32) { (it + 9).toByte() })
        val withTopBit = point.copyOf().also { it[31] = (it[31].toInt() or 0x80).toByte() }
        assertArrayEquals(X25519.scalarMult(scalar, point), X25519.scalarMult(scalar, withTopBit))
    }

    @Test
    fun `the input is not changed and a wrong size is refused`() {
        val scalar = ByteArray(32) { 0xFF.toByte() }
        val copy = scalar.copyOf()
        X25519.scalarMult(scalar, base)
        assertArrayEquals(copy, scalar)
        var refused = 0
        try { X25519.scalarMult(ByteArray(31), base) } catch (e: IllegalArgumentException) { refused++ }
        try { X25519.scalarMult(scalar, ByteArray(33)) } catch (e: IllegalArgumentException) { refused++ }
        assertEquals(2, refused)
    }

    @Test
    fun `all zero detection`() {
        assertTrue(X25519.isAllZero(ByteArray(32)))
        assertFalse(X25519.isAllZero(ByteArray(32).also { it[31] = 1 }))
        assertFalse(X25519.isAllZero(ByteArray(32).also { it[0] = 0x80.toByte() }))
    }
}
