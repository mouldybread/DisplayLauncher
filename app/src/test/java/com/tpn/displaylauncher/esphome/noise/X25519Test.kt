package com.tpn.displaylauncher.esphome.noise

import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The vectors are the ones in RFC 7748, sections 5.2 and 6.1. */
class X25519Test {
    private fun hex(text: String): ByteArray =
        ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private val basePoint = ByteArray(32).also { it[0] = 9 }

    private fun assertRefused(block: () -> Unit) {
        try {
            block()
        } catch (e: IllegalArgumentException) {
            return
        }
        fail("Expected IllegalArgumentException")
    }

    @Test
    fun `the first vector of RFC 7748 section 5 2`() {
        val out = X25519.scalarMult(
            hex("a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4"),
            hex("e6db6867583030db3594c1a424b15f7c726624ec26b3353b10a903a6d0ab1c4c")
        )
        assertEquals("c3da55379de9c6908e94ea4df28d084f32eccf03491c71f754b4075577a28552", out.toHex())
    }

    @Test
    fun `the second vector of RFC 7748 section 5 2`() {
        val out = X25519.scalarMult(
            hex("4b66e9d4d1b4673c5ad22691957d6af5c11b6421e0ea01d42ca4169e7918ba0d"),
            hex("e5210f12786811d3f4b7959d0538ae2c31dbe7106fc03c3efc4cd549c715a493")
        )
        assertEquals("95cbde9476e8907d7aade45cb4b873f88b595a68799fa152e6f8f7647aac7957", out.toHex())
    }

    @Test
    fun `the iterated vector after one and after a thousand rounds`() {
        var k = basePoint.copyOf()
        var u = basePoint.copyOf()
        for (round in 1..1000) {
            val next = X25519.scalarMult(k, u)
            u = k
            k = next
            if (round == 1) {
                assertEquals("422c8e7a6227d7bca1350b3e2bb7279f7897b87bb6854b783c60e80311ae3079", k.toHex())
            }
        }
        assertEquals("684cf59ba83309552800ef566f2f4d3c1c3887c49360e3875f2eb94d99532c51", k.toHex())
    }

    @Test
    fun `the key exchange of RFC 7748 section 6 1`() {
        val alicePrivate = hex("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
        val bobPrivate = hex("5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb")
        val alicePublic = X25519.publicKey(alicePrivate)
        val bobPublic = X25519.publicKey(bobPrivate)
        assertEquals("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a", alicePublic.toHex())
        assertEquals("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f", bobPublic.toHex())
        val expected = "4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742"
        assertEquals(expected, X25519.scalarMult(alicePrivate, bobPublic).toHex())
        assertEquals(expected, X25519.scalarMult(bobPrivate, alicePublic).toHex())
    }

    @Test
    fun `two random pairs agree on the secret`() {
        val random = Random(7)
        repeat(5) {
            val a = X25519.generatePrivateKey(random)
            val b = X25519.generatePrivateKey(random)
            val secret = X25519.scalarMult(a, X25519.publicKey(b))
            assertArrayEquals(secret, X25519.scalarMult(b, X25519.publicKey(a)))
            assertFalse(X25519.isAllZero(secret))
        }
    }

    @Test
    fun `the top bit of the point is ignored`() {
        val scalar = hex("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
        val point = hex("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f")
        val flipped = point.copyOf().also { it[31] = (it[31].toInt() or 0x80).toByte() }
        assertArrayEquals(X25519.scalarMult(scalar, point), X25519.scalarMult(scalar, flipped))
    }

    @Test
    fun `the clamped bits of the scalar do not change the answer`() {
        val point = hex("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f")
        val scalar = hex("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
        val other = scalar.copyOf().also {
            it[0] = (it[0].toInt() or 0x07).toByte()
            it[31] = (it[31].toInt() or 0x80).toByte()
        }
        assertArrayEquals(X25519.scalarMult(scalar, point), X25519.scalarMult(other, point))
    }

    @Test
    fun `a point of small order gives all zero bytes, which isAllZero reports`() {
        val scalar = ByteArray(32) { (it + 1).toByte() }
        val zero = ByteArray(32)
        val one = ByteArray(32).also { it[0] = 1 }
        assertTrue(X25519.isAllZero(X25519.scalarMult(scalar, zero)))
        assertTrue(X25519.isAllZero(X25519.scalarMult(scalar, one)))
        assertFalse(X25519.isAllZero(X25519.scalarMult(scalar, basePoint)))
        assertNotEquals(0, X25519.publicKey(scalar).count { it.toInt() != 0 })
    }

    @Test
    fun `a key or point of the wrong size is refused`() {
        assertRefused { X25519.scalarMult(ByteArray(31), basePoint) }
        assertRefused { X25519.scalarMult(ByteArray(32), ByteArray(33)) }
        assertRefused { X25519.publicKey(ByteArray(0)) }
    }
}
