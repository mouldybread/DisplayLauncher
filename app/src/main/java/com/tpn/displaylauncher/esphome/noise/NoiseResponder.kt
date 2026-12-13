package com.tpn.displaylauncher.esphome.noise

import java.security.SecureRandom

/**
 * Why a handshake failed. The reason only picks the text of ESPHome's reject frame ([MAC_FAILURE]
 * is the one clients match to say "wrong key") and a word in the log; an exception never holds a
 * key, a message or a public key.
 */
class NoiseHandshakeException(val reason: Reason) : Exception(reason.name) {
    enum class Reason {
        /** The first message did not authenticate: the pre-shared key or the hello is not the one the client used. */
        MAC_FAILURE,

        /** A first message of the wrong size. */
        BAD_MESSAGE,

        /** The client's ephemeral key is a point of low order, so the shared secret would be all zero. */
        BAD_KEY_EXCHANGE
    }
}

/** One direction of an encrypted connection. The counter is the nonce, so no message can be repeated or skipped. */
class NoiseCipherState internal constructor(private val key: ByteArray) {
    private var counter = 0L

    @Synchronized
    fun encrypt(plaintext: ByteArray): ByteArray {
        check(counter != EXHAUSTED) { "The message counter is used up" }
        val out = ChaChaPoly.encrypt(key, counter, NO_DATA, plaintext)
        counter++
        return out
    }

    /** Throws [NoiseAuthenticationException] for a message that was changed, repeated, skipped or not meant for this key. */
    @Synchronized
    fun decrypt(data: ByteArray): ByteArray {
        check(counter != EXHAUSTED) { "The message counter is used up" }
        val out = ChaChaPoly.decrypt(key, counter, NO_DATA, data)
        counter++
        return out
    }

    private companion object {
        // 2^64 - 1 is reserved by the Noise framework.
        const val EXHAUSTED = -1L
        val NO_DATA = ByteArray(0)
    }
}

/** The two ciphers that a finished handshake gives the responder: [send] to the client, [receive] from it. */
class NoiseTransport internal constructor(val send: NoiseCipherState, val receive: NoiseCipherState)

/**
 * The responder side of `Noise_NNpsk0_25519_ChaChaPoly_SHA256`, the handshake of ESPHome's native
 * API (Noise Protocol Framework revision 34, with `psk0`):
 *
 * ```
 * NNpsk0:
 *   -> psk, e
 *   <- e, ee
 * ```
 *
 * It is sans I/O: the server passes in the bytes of the client's handshake message (without the
 * frame header and the status byte) and sends the bytes of the answer. The prologue is
 * `NoiseAPIInit`, the length of the client's hello frame in two bytes and the hello itself, as
 * ESPHome builds it, so a client that changes the hello fails the handshake.
 *
 * Both messages have an empty payload, so the first is 48 bytes (a public key and a tag) and so
 * is the second. The call order is [readMessage], [writeMessage], [split]; any other order is an
 * IllegalStateException. A handshake that fails ends for good: the key is wiped and every later
 * call is an IllegalStateException, so a failed object cannot be used to try again. [newEphemeral]
 * gives 32 random bytes for the ephemeral key; tests give fixed ones.
 */
class NoiseResponder(
    preSharedKey: ByteArray,
    hello: ByteArray,
    private val newEphemeral: () -> ByteArray = { randomBytes() }
) {
    private val psk: ByteArray = preSharedKey.copyOf()
    private var h: ByteArray = NoiseHash.sha256(PROTOCOL_NAME)
    private var ck: ByteArray = h
    private var key: ByteArray? = null
    private var counter = 0L
    private var remoteEphemeral: ByteArray? = null
    private var step = Step.READ

    private enum class Step { READ, WRITE, SPLIT, DONE, FAILED }

    init {
        require(psk.size == NoiseKey.BYTES) { "The key is ${NoiseKey.BYTES} bytes" }
        require(!X25519.isAllZero(psk)) { "The all-zero key is not a key" }
        require(hello.size <= 0xFFFF) { "The hello is too long" }
        val prologue = PROLOGUE_TEXT + byteArrayOf((hello.size ushr 8).toByte(), hello.size.toByte()) + hello
        mixHash(prologue)
    }

    /** Reads the client's message `psk, e`. */
    fun readMessage(message: ByteArray) {
        check(step == Step.READ) { "Not the time to read" }
        if (message.size != MESSAGE_BYTES) fail(NoiseHandshakeException.Reason.BAD_MESSAGE)
        mixKeyAndHash(psk)
        val re = message.copyOfRange(0, X25519.KEY_BYTES)
        mixHash(re)
        mixKey(re)
        try {
            decryptAndHash(message.copyOfRange(X25519.KEY_BYTES, MESSAGE_BYTES))
        } catch (e: NoiseAuthenticationException) {
            fail(NoiseHandshakeException.Reason.MAC_FAILURE)
        }
        remoteEphemeral = re
        step = Step.WRITE
    }

    /** Makes the answer `e, ee`. */
    fun writeMessage(): ByteArray {
        check(step == Step.WRITE) { "Not the time to write" }
        val re = checkNotNull(remoteEphemeral)
        val ephemeral = newEphemeral()
        try {
            require(ephemeral.size == X25519.KEY_BYTES) { "An ephemeral key is ${X25519.KEY_BYTES} bytes" }
            val publicKey = X25519.publicKey(ephemeral)
            mixHash(publicKey)
            mixKey(publicKey)
            val shared = X25519.scalarMult(ephemeral, re)
            if (X25519.isAllZero(shared)) fail(NoiseHandshakeException.Reason.BAD_KEY_EXCHANGE)
            mixKey(shared)
            val tag = encryptAndHash(NO_DATA)
            step = Step.SPLIT
            return publicKey + tag
        } finally {
            ephemeral.fill(0)
        }
    }

    /** The two ciphers, once both messages are done. The handshake state is wiped. */
    fun split(): NoiseTransport {
        check(step == Step.SPLIT) { "Not the time to split" }
        val keys = NoiseHash.hkdf(ck, NO_DATA, 2)
        // The first key is for the initiator's messages, the second for the responder's.
        val transport = NoiseTransport(send = NoiseCipherState(keys[1]), receive = NoiseCipherState(keys[0]))
        wipe()
        step = Step.DONE
        return transport
    }

    private fun fail(reason: NoiseHandshakeException.Reason): Nothing {
        wipe()
        step = Step.FAILED
        throw NoiseHandshakeException(reason)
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

    /** Throws [NoiseAuthenticationException] when [data] does not verify. */
    private fun decryptAndHash(data: ByteArray): ByteArray {
        val out = ChaChaPoly.decrypt(checkNotNull(key), counter, h, data)
        counter++
        mixHash(data)
        return out
    }

    private fun wipe() {
        psk.fill(0)
        ck.fill(0)
        key?.fill(0)
        key = null
        remoteEphemeral = null
    }

    companion object {
        /** A public key and the tag of an empty payload. */
        const val MESSAGE_BYTES = X25519.KEY_BYTES + ChaChaPoly.TAG_BYTES

        private val PROTOCOL_NAME = "Noise_NNpsk0_25519_ChaChaPoly_SHA256".toByteArray(Charsets.US_ASCII)
        private val PROLOGUE_TEXT = "NoiseAPIInit".toByteArray(Charsets.US_ASCII)
        private val NO_DATA = ByteArray(0)
        private val RANDOM = SecureRandom()

        private fun randomBytes(): ByteArray = ByteArray(X25519.KEY_BYTES).also { RANDOM.nextBytes(it) }
    }
}
