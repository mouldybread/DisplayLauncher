package com.tpn.displaylauncher.esphome.noise

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

/**
 * The expected values were made with an independent implementation (Python, `hashlib`, `hmac` and
 * the `cryptography` package), not with this code.
 */
class NoiseCryptoTest {
    private fun hex(text: String): ByteArray =
        ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private val key = ByteArray(32) { it.toByte() }

    private fun assertRefused(block: () -> Unit) {
        try {
            block()
        } catch (e: IllegalArgumentException) {
            return
        }
        fail("Expected IllegalArgumentException")
    }

    @Test
    fun `sha256 of the protocol name`() {
        val name = "Noise_NNpsk0_25519_ChaChaPoly_SHA256".toByteArray(Charsets.US_ASCII)
        assertEquals(36, name.size)
        assertEquals(
            "f0b890826fb8e6584af6948d227169c381c9ed6a4c1c90df4b9ff454fa947f7b",
            NoiseHash.sha256(name).toHex()
        )
        assertArrayEquals(NoiseHash.sha256(name), NoiseHash.sha256(name.copyOf(10), name.copyOfRange(10, 36)))
    }

    @Test
    fun `hmac sha256`() {
        assertEquals(
            "f0133729c4163dede81e21cd47839256da58171238c8a0d874397c73b14e1e47",
            NoiseHash.hmac(key, "abc".toByteArray()).toHex()
        )
    }

    @Test
    fun `hkdf with two and with three outputs`() {
        val two = NoiseHash.hkdf(key, "input".toByteArray(), 2)
        assertEquals(
            listOf(
                "6652e076ecbcbe76627293d67fcc22d29dee719f3c185066ea867eaf1e6f4c47",
                "5c709f4c8626825d850cc12e878c9ea7a08159016a009bc36b8109676b9c074b"
            ),
            two.map { it.toHex() }
        )
        val three = NoiseHash.hkdf(key, "input".toByteArray(), 3)
        assertEquals(
            listOf(
                "6652e076ecbcbe76627293d67fcc22d29dee719f3c185066ea867eaf1e6f4c47",
                "5c709f4c8626825d850cc12e878c9ea7a08159016a009bc36b8109676b9c074b",
                "9d6f3254e354007293d243ca6c6ddb2d10b725c55285c73317b7d383e39fd488"
            ),
            three.map { it.toHex() }
        )
    }

    @Test
    fun `hkdf with empty input, as the final split uses it`() {
        assertEquals(
            listOf(
                "1d7e0d6f1d9da2d68dabed53b5f88345f3fd01cb75411fbe5aa4293bd8f430d6",
                "3ed9b8035bbf370b8cfef7ff15007de45488e18660c84e3d996e8e6c658fa7f8"
            ),
            NoiseHash.hkdf(key, ByteArray(0), 2).map { it.toHex() }
        )
    }

    @Test
    fun `hkdf refuses any other number of outputs`() {
        assertRefused { NoiseHash.hkdf(key, ByteArray(0), 1) }
        assertRefused { NoiseHash.hkdf(key, ByteArray(0), 4) }
    }

    @Test
    fun `chacha20 poly1305 with a counter and associated data`() {
        val out = ChaChaPoly.encrypt(key, 5, "ad".toByteArray(), "hello".toByteArray())
        assertEquals("4b6dfa662aab79ce885b296a395ad49284a09f72da", out.toHex())
    }

    @Test
    fun `the counter is little endian after four zero bytes`() {
        val out = ChaChaPoly.encrypt(key, 0x0102030405060708L, ByteArray(0), "hello".toByteArray())
        assertEquals("982cc188c4c7aa0b60353523981e36e763e2b1d869", out.toHex())
    }

    @Test
    fun `decrypting gives back the plaintext`() {
        val data = hex("4b6dfa662aab79ce885b296a395ad49284a09f72da")
        assertArrayEquals("hello".toByteArray(), ChaChaPoly.decrypt(key, 5, "ad".toByteArray(), data))
        val empty = ChaChaPoly.encrypt(key, 9, ByteArray(0), ByteArray(0))
        assertEquals(16, empty.size)
        assertNotNull(ChaChaPoly.decrypt(key, 9, ByteArray(0), empty))
    }

    @Test
    fun `a wrong key, counter, associated data, tag or length gives null`() {
        val data = hex("4b6dfa662aab79ce885b296a395ad49284a09f72da")
        val ad = "ad".toByteArray()
        assertNull(ChaChaPoly.decrypt(ByteArray(32), 5, ad, data))
        assertNull(ChaChaPoly.decrypt(key, 6, ad, data))
        assertNull(ChaChaPoly.decrypt(key, 5, "AD".toByteArray(), data))
        assertNull(ChaChaPoly.decrypt(key, 5, ByteArray(0), data))
        assertNull(ChaChaPoly.decrypt(key, 5, ad, data.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }))
        assertNull(ChaChaPoly.decrypt(key, 5, ad, data.copyOf().also { it[20] = (it[20].toInt() xor 1).toByte() }))
        assertNull(ChaChaPoly.decrypt(key, 5, ad, data.copyOf(15)))
        assertNull(ChaChaPoly.decrypt(key, 5, ad, ByteArray(0)))
    }

    @Test
    fun `the same key and counter can be used again on a new call`() {
        val first = ChaChaPoly.encrypt(key, 1, ByteArray(0), "x".toByteArray())
        val second = ChaChaPoly.encrypt(key, 1, ByteArray(0), "x".toByteArray())
        assertArrayEquals(first, second)
    }

    @Test
    fun `a key of the wrong size is refused`() {
        assertRefused { ChaChaPoly.encrypt(ByteArray(31), 0, ByteArray(0), ByteArray(0)) }
        assertRefused { ChaChaPoly.decrypt(ByteArray(33), 0, ByteArray(0), ByteArray(16)) }
    }
}
