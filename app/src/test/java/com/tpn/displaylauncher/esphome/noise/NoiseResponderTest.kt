package com.tpn.displaylauncher.esphome.noise

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

/**
 * The vectors were made by an independent Noise implementation (Python, `cryptography` for
 * ChaCha20-Poly1305 and X25519, `hashlib` and `hmac`), written from the Noise specification with
 * fixed ephemeral keys. The client side of each vector (its message and its first transport
 * messages) comes from that implementation, not from this code.
 */
class NoiseResponderTest {
    private fun hex(text: String): ByteArray =
        ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private val psk = hex("0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20")
    private val ephemeral = ByteArray(32) { (0x80 + it).toByte() }
    private val serverPublic = "493e82fc74464a59268817623d2053c5eb8e2cc4a988b4fee179ec6b010d531d"

    private val emptyHello = ByteArray(0)
    private val emptyHelloMessage1 = hex(
        "79a631eede1bf9c98f12032cdeadd0e7a079398fc786b88cc846ec89af85a51a" +
            "9c4af141800644d3d49d1aa3744b28ae"
    )
    private val emptyHelloMessage2 =
        serverPublic + "43249e40904b91a4ea8ac011adff9205"

    private val longHello = hex("010203")
    private val longHelloMessage1 = hex(
        "79a631eede1bf9c98f12032cdeadd0e7a079398fc786b88cc846ec89af85a51a" +
            "1e2504eca27a978834d78feded531239"
    )
    private val longHelloMessage2 =
        serverPublic + "3488a1491aa22e8e8564dc84abfd0c23"

    private fun responder(hello: ByteArray = emptyHello, key: ByteArray = psk) =
        NoiseResponder(key, NoiseResponder.prologue(hello), ephemeral)

    private fun failureOf(block: () -> Unit): NoiseFailure {
        try {
            block()
        } catch (e: NoiseException) {
            return e.failure
        }
        fail("Expected a NoiseException")
        throw AssertionError()
    }

    private fun assertRefused(block: () -> Unit) {
        try {
            block()
        } catch (e: IllegalArgumentException) {
            return
        } catch (e: IllegalStateException) {
            return
        }
        fail("Expected IllegalArgumentException or IllegalStateException")
    }

    @Test
    fun `the prologue is NoiseAPIInit, the size of the hello and the hello`() {
        assertEquals("4e6f697365415049496e69740000", NoiseResponder.prologue(ByteArray(0)).toHex())
        assertEquals("4e6f697365415049496e697400030102030".dropLast(1) + "0010203", NoiseResponder.prologue(longHello).toHex())
    }

    @Test
    fun `the handshake with an empty hello gives the reference answer`() {
        val r = responder()
        r.readMessage(emptyHelloMessage1)
        assertEquals(emptyHelloMessage2, r.writeMessage().toHex())
    }

    @Test
    fun `the handshake with a hello that has content gives the reference answer`() {
        val r = responder(longHello)
        r.readMessage(longHelloMessage1)
        assertEquals(longHelloMessage2, r.writeMessage().toHex())
    }

    @Test
    fun `the transport reads what the client sends and answers with the counter running`() {
        val r = responder()
        r.readMessage(emptyHelloMessage1)
        r.writeMessage()
        val ciphers = r.split()
        assertArrayEquals(
            byteArrayOf(0, 7, 0, 0),
            ciphers.receive.decrypt(hex("a459f1d0efb73d055ecb653ec7288270ba2270e3"))
        )
        val plain = byteArrayOf(0, 8, 0, 0)
        assertEquals("e4fbb9db77b12e341c304aa1e51fb676748849db", ciphers.send.encrypt(plain).toHex())
        assertEquals("28145b5e2d3f7e8a0b4887580acef291ff0d793f", ciphers.send.encrypt(plain).toHex())
    }

    @Test
    fun `a transport message is read once, a replay and a tampered message are not`() {
        val r = responder()
        r.readMessage(emptyHelloMessage1)
        r.writeMessage()
        val ciphers = r.split()
        val message = hex("a459f1d0efb73d055ecb653ec7288270ba2270e3")
        val tampered = message.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertNull(ciphers.receive.decrypt(tampered))
        assertArrayEquals(byteArrayOf(0, 7, 0, 0), ciphers.receive.decrypt(message))
        assertNull(ciphers.receive.decrypt(message))
    }

    @Test
    fun `a wrong key fails with a MAC failure`() {
        val wrong = psk.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        val r = responder(key = wrong)
        assertEquals(NoiseFailure.MAC_FAILURE, failureOf { r.readMessage(emptyHelloMessage1) })
    }

    @Test
    fun `a hello that is not the one the client used fails with a MAC failure`() {
        val r = responder(longHello)
        assertEquals(NoiseFailure.MAC_FAILURE, failureOf { r.readMessage(emptyHelloMessage1) })
        val s = responder(emptyHello)
        assertEquals(NoiseFailure.MAC_FAILURE, failureOf { s.readMessage(longHelloMessage1) })
    }

    @Test
    fun `a message that was changed fails with a MAC failure`() {
        for (index in listOf(0, 31, 32, 47)) {
            val message = emptyHelloMessage1.copyOf().also { it[index] = (it[index].toInt() xor 0x01).toByte() }
            val r = responder()
            assertEquals("byte $index", NoiseFailure.MAC_FAILURE, failureOf { r.readMessage(message) })
        }
    }

    @Test
    fun `a message of the wrong size is a bad message`() {
        for (size in listOf(0, 1, 32, 47, 49, 64, 128)) {
            val r = responder()
            assertEquals("size $size", NoiseFailure.BAD_MESSAGE, failureOf { r.readMessage(ByteArray(size)) })
        }
    }

    @Test
    fun `an ephemeral key of small order is refused even when the tag is right`() {
        val zero = hex(
            "0000000000000000000000000000000000000000000000000000000000000000" +
                "eb53c7e9c4f836e8f59b342d435c84d8"
        )
        val one = hex(
            "0100000000000000000000000000000000000000000000000000000000000000" +
                "360cd022ea203bfe686d0c88d8602626"
        )
        for (message in listOf(zero, one)) {
            val r = responder()
            r.readMessage(message)
            assertEquals(NoiseFailure.BAD_KEY_EXCHANGE, failureOf { r.writeMessage() })
        }
    }

    @Test
    fun `the steps must come in order, and a failed handshake cannot go on`() {
        assertRefused { responder().writeMessage() }
        assertRefused { responder().split() }
        val r = responder()
        r.readMessage(emptyHelloMessage1)
        assertRefused { r.readMessage(emptyHelloMessage1) }
        assertRefused { r.split() }
        r.writeMessage()
        assertRefused { r.writeMessage() }
        r.split()
        assertRefused { r.split() }

        val failed = responder(key = ByteArray(32) { 9 })
        failureOf { failed.readMessage(emptyHelloMessage1) }
        assertRefused { failed.readMessage(emptyHelloMessage1) }
        assertRefused { failed.writeMessage() }
    }

    @Test
    fun `a key or an ephemeral key of the wrong size, or the all zero key, is refused`() {
        val prologue = NoiseResponder.prologue(emptyHello)
        assertRefused { NoiseResponder(ByteArray(31) { 1 }, prologue, ephemeral) }
        assertRefused { NoiseResponder(psk, prologue, ByteArray(31)) }
        assertRefused { NoiseResponder(ByteArray(32), prologue, ephemeral) }
    }

    @Test
    fun `the exception names the failure and holds nothing else`() {
        val wrong = ByteArray(32) { 5 }
        val r = responder(key = wrong)
        try {
            r.readMessage(emptyHelloMessage1)
            fail("Expected a failure")
        } catch (e: NoiseException) {
            assertEquals("MAC_FAILURE", e.message)
            assertNull(e.cause)
        }
    }
}
