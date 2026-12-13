package com.tpn.displaylauncher.esphome.noise

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Every expected byte string was made by an independent implementation of the same handshake in
 * Python (the `cryptography` package for X25519 and ChaCha20-Poly1305, hashlib for SHA-256 and
 * HMAC), with fixed keys. It follows the Noise Protocol Framework text, so it shows that this code
 * and a second reading of the text agree; only the real aioesphomeapi client in the interop test
 * shows that ESPHome does.
 */
class NoiseResponderTest {
    private fun hex(text: String): ByteArray =
        ByteArray(text.length / 2) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private val psk = ByteArray(32) { (it + 1).toByte() }
    private val serverEphemeral = ByteArray(32) { (0x80 + it).toByte() }
    private val none = ByteArray(0)

    private val clientPublic = "79a631eede1bf9c98f12032cdeadd0e7a079398fc786b88cc846ec89af85a51a"
    private val serverPublic = "493e82fc74464a59268817623d2053c5eb8e2cc4a988b4fee179ec6b010d531d"
    private val message1 = hex(clientPublic + "9c4af141800644d3d49d1aa3744b28ae")
    private val message2 = serverPublic + "43249e40904b91a4ea8ac011adff9205"

    private fun responder(hello: ByteArray = none, key: ByteArray = psk) =
        NoiseResponder(key, hello) { serverEphemeral.copyOf() }

    private fun reasonOf(block: () -> Unit): NoiseHandshakeException.Reason {
        try {
            block()
        } catch (e: NoiseHandshakeException) {
            assertEquals(e.reason.name, e.message)
            assertNull(e.cause)
            return e.reason
        }
        fail("Expected the handshake to fail")
        throw AssertionError()
    }

    private fun refused(block: () -> Unit): Boolean {
        try {
            block()
        } catch (e: IllegalStateException) {
            return true
        } catch (e: IllegalArgumentException) {
            return true
        }
        return false
    }

    @Test
    fun `the answer to the reference first message is the reference answer`() {
        val r = responder()
        r.readMessage(message1)
        assertEquals(message2, toHex(r.writeMessage()))
    }

    @Test
    fun `a hello that is not empty is part of the handshake`() {
        val hello = byteArrayOf(1, 2, 3)
        val r = responder(hello)
        r.readMessage(hex(clientPublic + "1e2504eca27a978834d78feded531239"))
        assertEquals(serverPublic + "3488a1491aa22e8e8564dc84abfd0c23", toHex(r.writeMessage()))
    }

    @Test
    fun `the transport ciphers match the reference`() {
        val r = responder()
        r.readMessage(message1)
        r.writeMessage()
        val transport = r.split()

        assertEquals(
            "e4fbb9db77b12e341c304aa1e51fb676748849db",
            toHex(transport.send.encrypt(byteArrayOf(0, 8, 0, 0)))
        )
        assertEquals(
            "28145b5e2d3f7e8a0b4887580acef291ff0d793f",
            toHex(transport.send.encrypt(byteArrayOf(0, 8, 0, 0)))
        )
        assertArrayEquals(
            byteArrayOf(0, 7, 0, 0),
            transport.receive.decrypt(hex("a459f1d0efb73d055ecb653ec7288270ba2270e3"))
        )
    }

    @Test
    fun `a message cannot be replayed and a changed one is refused`() {
        val r = responder()
        r.readMessage(message1)
        r.writeMessage()
        val transport = r.split()
        val first = hex("a459f1d0efb73d055ecb653ec7288270ba2270e3")
        val changed = first.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        var refusedCount = 0
        try { transport.receive.decrypt(changed) } catch (e: NoiseAuthenticationException) { refusedCount++ }
        // A refused message does not use up the counter, so the real one still reads.
        assertArrayEquals(byteArrayOf(0, 7, 0, 0), transport.receive.decrypt(first))
        try { transport.receive.decrypt(first) } catch (e: NoiseAuthenticationException) { refusedCount++ }
        assertEquals(2, refusedCount)
    }

    @Test
    fun `a message of the other direction does not decrypt with the wrong cipher`() {
        val r = responder()
        r.readMessage(message1)
        r.writeMessage()
        val transport = r.split()
        try {
            transport.receive.decrypt(hex("e4fbb9db77b12e341c304aa1e51fb676748849db"))
            fail("A message of the other direction was accepted")
        } catch (e: NoiseAuthenticationException) {
            // Expected.
        }
    }

    @Test
    fun `a different key is a MAC failure`() {
        val other = psk.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertEquals(
            NoiseHandshakeException.Reason.MAC_FAILURE,
            reasonOf { responder(key = other).readMessage(message1) }
        )
    }

    @Test
    fun `a different hello is a MAC failure, both ways`() {
        val withHello = hex(clientPublic + "1e2504eca27a978834d78feded531239")
        assertEquals(
            NoiseHandshakeException.Reason.MAC_FAILURE,
            reasonOf { responder(byteArrayOf(1, 2, 3)).readMessage(message1) }
        )
        assertEquals(
            NoiseHandshakeException.Reason.MAC_FAILURE,
            reasonOf { responder(none).readMessage(withHello) }
        )
    }

    @Test
    fun `a changed byte anywhere in the first message is a MAC failure`() {
        for (index in listOf(0, 1, 15, 31, 32, 33, 47)) {
            val changed = message1.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            assertEquals(
                "byte $index",
                NoiseHandshakeException.Reason.MAC_FAILURE,
                reasonOf { responder().readMessage(changed) }
            )
        }
    }

    @Test
    fun `a first message of the wrong length is a bad message`() {
        for (size in listOf(0, 1, 32, 47, 49, 64, 128, 1000)) {
            assertEquals(
                "size $size",
                NoiseHandshakeException.Reason.BAD_MESSAGE,
                reasonOf { responder().readMessage(ByteArray(size)) }
            )
        }
    }

    @Test
    fun `a public key of low order is refused when the answer is made, even with a right tag`() {
        val zero = hex(
            "0000000000000000000000000000000000000000000000000000000000000000eb53c7e9c4f836e8f59b342d435c84d8"
        )
        val one = hex(
            "0100000000000000000000000000000000000000000000000000000000000000360cd022ea203bfe686d0c88d8602626"
        )
        for (message in listOf(zero, one)) {
            val r = responder()
            r.readMessage(message)
            assertEquals(NoiseHandshakeException.Reason.BAD_KEY_EXCHANGE, reasonOf { r.writeMessage() })
        }
    }

    @Test
    fun `a handshake that failed cannot go on`() {
        val afterMac = responder(key = ByteArray(32) { 9 })
        reasonOf { afterMac.readMessage(message1) }
        assertTrue(refused { afterMac.readMessage(message1) })
        assertTrue(refused { afterMac.writeMessage() })
        assertTrue(refused { afterMac.split() })

        val afterLength = responder()
        reasonOf { afterLength.readMessage(ByteArray(3)) }
        assertTrue(refused { afterLength.readMessage(message1) })

        val afterExchange = responder()
        afterExchange.readMessage(
            hex("0000000000000000000000000000000000000000000000000000000000000000eb53c7e9c4f836e8f59b342d435c84d8")
        )
        reasonOf { afterExchange.writeMessage() }
        assertTrue(refused { afterExchange.writeMessage() })
        assertTrue(refused { afterExchange.split() })
    }

    @Test
    fun `the calls must come in order and only once`() {
        val early = responder()
        assertTrue(refused { early.writeMessage() })
        assertTrue(refused { early.split() })
        early.readMessage(message1)
        assertTrue(refused { early.readMessage(message1) })
        assertTrue(refused { early.split() })
        early.writeMessage()
        assertTrue(refused { early.writeMessage() })
        early.split()
        assertTrue(refused { early.split() })
    }

    @Test
    fun `the key must be 32 bytes and not all zero`() {
        assertTrue(refused { NoiseResponder(ByteArray(32), none) })
        assertTrue(refused { NoiseResponder(ByteArray(31) { 1 }, none) })
        assertTrue(refused { NoiseResponder(ByteArray(33) { 1 }, none) })
    }

    @Test
    fun `the key given is copied and the ephemeral key is wiped`() {
        val mine = psk.copyOf()
        val ephemeral = serverEphemeral.copyOf()
        val r = NoiseResponder(mine, none) { ephemeral }
        mine.fill(0)
        r.readMessage(message1)
        assertEquals(message2, toHex(r.writeMessage()))
        assertTrue(ephemeral.all { it == 0.toByte() })
    }

    @Test
    fun `a wrong ephemeral key size is refused`() {
        val r = NoiseResponder(psk, none) { ByteArray(31) }
        r.readMessage(message1)
        assertTrue(refused { r.writeMessage() })
    }

    @Test
    fun `the default ephemeral key is random`() {
        val first = NoiseResponder(psk, none).also { it.readMessage(message1) }.writeMessage()
        val second = NoiseResponder(psk, none).also { it.readMessage(message1) }.writeMessage()
        assertEquals(NoiseResponder.MESSAGE_BYTES, first.size)
        assertTrue(!first.contentEquals(second))
    }
}
