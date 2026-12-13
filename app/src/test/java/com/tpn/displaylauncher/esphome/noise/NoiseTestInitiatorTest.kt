package com.tpn.displaylauncher.esphome.noise

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The test client must agree with the reference vectors (made by an independent implementation). */
class NoiseTestInitiatorTest {
    private fun hex(text: String): ByteArray =
        ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private val psk = hex("0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20")
    private val ephemeral = ByteArray(32) { (0x40 + it).toByte() }
    private val serverPublic = "493e82fc74464a59268817623d2053c5eb8e2cc4a988b4fee179ec6b010d531d"

    @Test
    fun `the first message with an empty hello is the reference one`() {
        val client = NoiseTestInitiator(psk, ByteArray(0), ephemeral)
        assertEquals(
            "79a631eede1bf9c98f12032cdeadd0e7a079398fc786b88cc846ec89af85a51a" +
                "9c4af141800644d3d49d1aa3744b28ae",
            client.firstMessage().toHex()
        )
    }

    @Test
    fun `the first message with a hello that has content is the reference one`() {
        val client = NoiseTestInitiator(psk, hex("010203"), ephemeral)
        assertEquals(
            "79a631eede1bf9c98f12032cdeadd0e7a079398fc786b88cc846ec89af85a51a" +
                "1e2504eca27a978834d78feded531239",
            client.firstMessage().toHex()
        )
    }

    @Test
    fun `the client reads the reference answer and gets the reference transport`() {
        val client = NoiseTestInitiator(psk, ByteArray(0), ephemeral)
        client.firstMessage()
        val ciphers = checkNotNull(client.finish(hex(serverPublic + "43249e40904b91a4ea8ac011adff9205")))
        assertEquals(
            "a459f1d0efb73d055ecb653ec7288270ba2270e3",
            ciphers.send.encrypt(byteArrayOf(0, 7, 0, 0)).toHex()
        )
        assertArrayEquals(byteArrayOf(0, 8, 0, 0), ciphers.receive.decrypt(hex("e4fbb9db77b12e341c304aa1e51fb676748849db")))
        assertArrayEquals(byteArrayOf(0, 8, 0, 0), ciphers.receive.decrypt(hex("28145b5e2d3f7e8a0b4887580acef291ff0d793f")))
    }

    @Test
    fun `the client with a content hello reads that reference answer`() {
        val client = NoiseTestInitiator(psk, hex("010203"), ephemeral)
        client.firstMessage()
        assertNotNull(client.finish(hex(serverPublic + "3488a1491aa22e8e8564dc84abfd0c23")))
    }

    @Test
    fun `an answer for another hello does not authenticate`() {
        val client = NoiseTestInitiator(psk, ByteArray(0), ephemeral)
        client.firstMessage()
        assertNull(client.finish(hex(serverPublic + "3488a1491aa22e8e8564dc84abfd0c23")))
    }

    @Test
    fun `the client and the responder agree on a fresh handshake`() {
        val serverEphemeral = ByteArray(32) { (0x10 + it).toByte() }
        val hello = hex("aabb")
        val client = NoiseTestInitiator(psk, hello, ephemeral)
        val responder = NoiseResponder(psk, NoiseResponder.prologue(hello), serverEphemeral)
        responder.readMessage(client.firstMessage())
        val answer = responder.writeMessage()
        val clientCiphers = checkNotNull(client.finish(answer))
        val serverCiphers = responder.split()
        val up = byteArrayOf(1, 2, 3)
        assertArrayEquals(up, serverCiphers.receive.decrypt(clientCiphers.send.encrypt(up)))
        val down = byteArrayOf(4, 5, 6, 7)
        assertArrayEquals(down, clientCiphers.receive.decrypt(serverCiphers.send.encrypt(down)))
    }
}
