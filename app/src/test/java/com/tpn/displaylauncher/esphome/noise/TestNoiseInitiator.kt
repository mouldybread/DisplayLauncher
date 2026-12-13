package com.tpn.displaylauncher.esphome.noise

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The initiator side of the handshake, for tests only: the real initiator is Home Assistant's
 * client. It is written from the same text as [NoiseResponder] and checked against the bytes the
 * independent Python reference made (see [NoiseInitiatorTest]), so a socket test that runs both
 * is not just the responder talking to a copy of itself.
 */
internal class TestNoiseInitiator(
    psk: ByteArray,
    hello: ByteArray,
    private val ephemeral: ByteArray
) {
    private val psk: ByteArray = psk.copyOf()
    private var h: ByteArray = NoiseHash.sha256(NAME)
    private var ck: ByteArray = h
    private var key: ByteArray? = null
    private var counter = 0L
    private val publicKey: ByteArray = X25519.publicKey(ephemeral)

    init {
        mixHash(PROLOGUE + byteArrayOf((hello.size ushr 8).toByte(), hello.size.toByte()) + hello)
    }

    /** `psk, e`: the public key and the tag of an empty payload. */
    fun writeMessage(): ByteArray {
        mixKeyAndHash(psk)
        mixHash(publicKey)
        mixKey(publicKey)
        return publicKey + encryptAndHash(ByteArray(0))
    }

    /** `e, ee`. */
    fun readMessage(message: ByteArray) {
        require(message.size == 48) { "A handshake message is 48 bytes" }
        val re = message.copyOfRange(0, 32)
        mixHash(re)
        mixKey(re)
        mixKey(X25519.scalarMult(ephemeral, re))
        decryptAndHash(message.copyOfRange(32, 48))
    }

    /** [NoiseTransport.send] is the initiator's direction, [NoiseTransport.receive] the responder's. */
    fun split(): NoiseTransport {
        val keys = NoiseHash.hkdf(ck, ByteArray(0), 2)
        return NoiseTransport(send = NoiseCipherState(keys[0]), receive = NoiseCipherState(keys[1]))
    }

    private fun mixHash(data: ByteArray) {
        h = NoiseHash.sha256(h, data)
    }

    private fun mixKey(input: ByteArray) {
        val out = NoiseHash.hkdf(ck, input, 2)
        ck = out[0]
        key = out[1]
        counter = 0
    }

    private fun mixKeyAndHash(input: ByteArray) {
        val out = NoiseHash.hkdf(ck, input, 3)
        ck = out[0]
        mixHash(out[1])
        key = out[2]
        counter = 0
    }

    private fun encryptAndHash(plaintext: ByteArray): ByteArray {
        val out = ChaChaPoly.encrypt(checkNotNull(key), counter, h, plaintext)
        counter++
        mixHash(out)
        return out
    }

    private fun decryptAndHash(data: ByteArray) {
        ChaChaPoly.decrypt(checkNotNull(key), counter, h, data)
        counter++
        mixHash(data)
    }

    private companion object {
        val NAME = "Noise_NNpsk0_25519_ChaChaPoly_SHA256".toByteArray(Charsets.US_ASCII)
        val PROLOGUE = "NoiseAPIInit".toByteArray(Charsets.US_ASCII)
    }
}

class NoiseInitiatorTest {
    private fun hex(text: String): ByteArray =
        ByteArray(text.length / 2) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private val psk = ByteArray(32) { (it + 1).toByte() }
    private val clientEphemeral = ByteArray(32) { (0x40 + it).toByte() }
    private val serverEphemeral = ByteArray(32) { (0x80 + it).toByte() }

    @Test
    fun `the initiator makes the first message of the reference`() {
        val message = TestNoiseInitiator(psk, ByteArray(0), clientEphemeral).writeMessage()
        assertEquals(
            "79a631eede1bf9c98f12032cdeadd0e7a079398fc786b88cc846ec89af85a51a9c4af141800644d3d49d1aa3744b28ae",
            toHex(message)
        )
        val withHello = TestNoiseInitiator(psk, byteArrayOf(1, 2, 3), clientEphemeral).writeMessage()
        assertEquals(
            "79a631eede1bf9c98f12032cdeadd0e7a079398fc786b88cc846ec89af85a51a1e2504eca27a978834d78feded531239",
            toHex(withHello)
        )
    }

    @Test
    fun `the initiator reads the reference answer and gets the reference ciphers`() {
        val initiator = TestNoiseInitiator(psk, ByteArray(0), clientEphemeral)
        initiator.writeMessage()
        initiator.readMessage(
            hex("493e82fc74464a59268817623d2053c5eb8e2cc4a988b4fee179ec6b010d531d43249e40904b91a4ea8ac011adff9205")
        )
        val transport = initiator.split()
        assertEquals(
            "a459f1d0efb73d055ecb653ec7288270ba2270e3",
            toHex(transport.send.encrypt(byteArrayOf(0, 7, 0, 0)))
        )
        assertArrayEquals(
            byteArrayOf(0, 8, 0, 0),
            transport.receive.decrypt(hex("e4fbb9db77b12e341c304aa1e51fb676748849db"))
        )
    }

    @Test
    fun `an initiator and a responder with the same key talk to each other`() {
        val hello = byteArrayOf(9, 8, 7)
        val initiator = TestNoiseInitiator(psk, hello, clientEphemeral)
        val responder = NoiseResponder(psk, hello) { serverEphemeral.copyOf() }
        responder.readMessage(initiator.writeMessage())
        initiator.readMessage(responder.writeMessage())
        val client = initiator.split()
        val server = responder.split()
        assertArrayEquals(byteArrayOf(1, 2), server.receive.decrypt(client.send.encrypt(byteArrayOf(1, 2))))
        assertArrayEquals(byteArrayOf(3), client.receive.decrypt(server.send.encrypt(byteArrayOf(3))))
    }
}
