package com.tpn.displaylauncher.esphome.noise

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/**
 * The expected values were made with an independent implementation of the same functions in Python
 * (the `cryptography` package and hashlib), not with this code.
 */
class NoiseCryptoTest {
    private fun hex(text: String): ByteArray =
        ByteArray(text.length / 2) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private val key = ByteArray(32) { it.toByte() }

    private fun assertRejected(block: () -> Unit) {
        try {
            block()
            fail("Expected the message to be refused")
        } catch (e: NoiseAuthenticationException) {
            assertEquals("Authentication failed", e.message)
        }
    }

    @Test
    fun `sha256 of the protocol name, in one part and in several`() {
        val name = "Noise_NNpsk0_25519_ChaChaPoly_SHA256".toByteArray(Charsets.US_ASCII)
        val expected = "f0b890826fb8e6584af6948d227169c381c9ed6a4c1c90df4b9ff454fa947f7b"
        assertEquals(expected, toHex(NoiseHash.sha256(name)))
        assertEquals(expected, toHex(NoiseHash.sha256(name.copyOfRange(0, 10), name.copyOfRange(10, name.size))))
    }

    @Test
    fun `hmac sha256`() {
        assertEquals(
            "f0133729c4163dede81e21cd47839256da58171238c8a0d874397c73b14e1e47",
            toHex(NoiseHash.hmac(key, "abc".toByteArray()))
        )
    }

    @Test
    fun `hkdf with two and three outputs, and with no input`() {
        val two = NoiseHash.hkdf(key, "input".toByteArray(), 2)
        assertEquals("6652e076ecbcbe76627293d67fcc22d29dee719f3c185066ea867eaf1e6f4c47", toHex(two[0]))
        assertEquals("5c709f4c8626825d850cc12e878c9ea7a08159016a009bc36b8109676b9c074b", toHex(two[1]))

        val three = NoiseHash.hkdf(key, "input".toByteArray(), 3)
        assertEquals(3, three.size)
        assertArrayEquals(two[0], three[0])
        assertArrayEquals(two[1], three[1])
        assertEquals("9d6f3254e354007293d243ca6c6ddb2d10b725c55285c73317b7d383e39fd488", toHex(three[2]))

        val empty = NoiseHash.hkdf(key, ByteArray(0), 2)
        assertEquals("1d7e0d6f1d9da2d68dabed53b5f88345f3fd01cb75411fbe5aa4293bd8f430d6", toHex(empty[0]))
        assertEquals("3ed9b8035bbf370b8cfef7ff15007de45488e18660c84e3d996e8e6c658fa7f8", toHex(empty[1]))
    }

    @Test
    fun `hkdf refuses other output counts and a short chaining key`() {
        var refused = 0
        try { NoiseHash.hkdf(key, ByteArray(0), 1) } catch (e: IllegalArgumentException) { refused++ }
        try { NoiseHash.hkdf(key, ByteArray(0), 4) } catch (e: IllegalArgumentException) { refused++ }
        try { NoiseHash.hkdf(ByteArray(16), ByteArray(0), 2) } catch (e: IllegalArgumentException) { refused++ }
        assertEquals(3, refused)
    }

    @Test
    fun `the nonce is four zero bytes and the counter in little endian`() {
        assertEquals("000000000000000000000000", toHex(ChaChaPoly.nonce(0)))
        assertEquals("000000000500000000000000", toHex(ChaChaPoly.nonce(5)))
        assertEquals("000000000807060504030201", toHex(ChaChaPoly.nonce(0x0102030405060708L)))
        assertEquals("0000000000000000000000ff".length, toHex(ChaChaPoly.nonce(-1)).length)
        assertEquals("0000000000000000ffffffffffffffff".substring(8), toHex(ChaChaPoly.nonce(-1)))
    }

    @Test
    fun `encryption gives the known ciphertext and tag`() {
        val withAd = ChaChaPoly.encrypt(key, 5, "ad".toByteArray(), "hello".toByteArray())
        assertEquals("4b6dfa662aab79ce885b296a395ad49284a09f72da", toHex(withAd))
        val bigCounter = ChaChaPoly.encrypt(key, 0x0102030405060708L, ByteArray(0), "hello".toByteArray())
        assertEquals("982cc188c4c7aa0b60353523981e36e763e2b1d869", toHex(bigCounter))
    }

    @Test
    fun `a transport message of the reference handshake`() {
        val c1 = hex("f0da280bd0899fda68610095f82a07d85b69c207438576ad745e21d36bc00da9")
        val c2 = hex("65cad8392be80152ebb1a2a87192099afd2c35bc45cc9519946ceb71afb44fcc")
        assertEquals(
            "a459f1d0efb73d055ecb653ec7288270ba2270e3",
            toHex(ChaChaPoly.encrypt(c1, 0, ByteArray(0), byteArrayOf(0, 7, 0, 0)))
        )
        assertEquals(
            "e4fbb9db77b12e341c304aa1e51fb676748849db",
            toHex(ChaChaPoly.encrypt(c2, 0, ByteArray(0), byteArrayOf(0, 8, 0, 0)))
        )
        assertEquals(
            "28145b5e2d3f7e8a0b4887580acef291ff0d793f",
            toHex(ChaChaPoly.encrypt(c2, 1, ByteArray(0), byteArrayOf(0, 8, 0, 0)))
        )
    }

    @Test
    fun `decryption reverses encryption`() {
        val data = ChaChaPoly.encrypt(key, 9, "ad".toByteArray(), "payload".toByteArray())
        assertArrayEquals("payload".toByteArray(), ChaChaPoly.decrypt(key, 9, "ad".toByteArray(), data))
        val empty = ChaChaPoly.encrypt(key, 0, ByteArray(0), ByteArray(0))
        assertEquals(ChaChaPoly.TAG_BYTES, empty.size)
        assertEquals(0, ChaChaPoly.decrypt(key, 0, ByteArray(0), empty).size)
    }

    @Test
    fun `a changed message, key, counter or associated data is refused`() {
        val data = ChaChaPoly.encrypt(key, 9, "ad".toByteArray(), "payload".toByteArray())
        val flipped = data.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        val flippedTag = data.copyOf().also { it[data.size - 1] = (it[data.size - 1].toInt() xor 1).toByte() }
        val otherKey = ByteArray(32) { (it + 1).toByte() }
        assertRejected { ChaChaPoly.decrypt(key, 9, "ad".toByteArray(), flipped) }
        assertRejected { ChaChaPoly.decrypt(key, 9, "ad".toByteArray(), flippedTag) }
        assertRejected { ChaChaPoly.decrypt(otherKey, 9, "ad".toByteArray(), data) }
        assertRejected { ChaChaPoly.decrypt(key, 10, "ad".toByteArray(), data) }
        assertRejected { ChaChaPoly.decrypt(key, 9, "AD".toByteArray(), data) }
        assertRejected { ChaChaPoly.decrypt(key, 9, ByteArray(0), data) }
    }

    @Test
    fun `input shorter than a tag is refused`() {
        assertRejected { ChaChaPoly.decrypt(key, 0, ByteArray(0), ByteArray(0)) }
        assertRejected { ChaChaPoly.decrypt(key, 0, ByteArray(0), ByteArray(15)) }
    }

    @Test
    fun `a key of the wrong size is refused`() {
        var refused = 0
        try { ChaChaPoly.encrypt(ByteArray(31), 0, ByteArray(0), ByteArray(0)) } catch (e: IllegalArgumentException) { refused++ }
        try { ChaChaPoly.decrypt(ByteArray(33), 0, ByteArray(0), ByteArray(16)) } catch (e: IllegalArgumentException) { refused++ }
        assertEquals(2, refused)
    }
}
