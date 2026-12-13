package com.tpn.displaylauncher.esphome.noise

/** Why a handshake failed. The server maps these to ESPHome's reject texts and says nothing more. */
enum class NoiseFailure {
    /** The first message did not authenticate: the key is wrong, or the hello was not what the client used. */
    MAC_FAILURE,

    /** A message of the wrong size. */
    BAD_MESSAGE,

    /** The client's ephemeral key is a point of small order, so the shared secret would be all zero. */
    BAD_KEY_EXCHANGE
}

/** The message is only the name of the failure: nothing a client sent and no key goes into it. */
class NoiseException(val failure: NoiseFailure) : Exception(failure.name)

/**
 * One direction of the transport after the handshake: a key and the counter of the next message.
 * The Noise specification (section 5.1) gives every message its own nonce, and the associated
 * data of a transport message is empty.
 */
class NoiseCipherState internal constructor(private val key: ByteArray) {
    private var counter = 0L

    fun encrypt(plaintext: ByteArray): ByteArray {
        check(counter != EXHAUSTED) { "The counter is used up" }
        val out = ChaChaPoly.encrypt(key, counter, NO_DATA, plaintext)
        counter++
        return out
    }

    /** The plaintext, or null when the message does not authenticate. A message that fails leaves the counter alone. */
    fun decrypt(ciphertext: ByteArray): ByteArray? {
        if (counter == EXHAUSTED) return null
        val out = ChaChaPoly.decrypt(key, counter, NO_DATA, ciphertext) ?: return null
        counter++
        return out
    }

    private companion object {
        val NO_DATA = ByteArray(0)

        /** 2^64 - 1 as a signed value; the specification reserves it. */
        const val EXHAUSTED = -1L
    }
}

class NoiseCiphers(val send: NoiseCipherState, val receive: NoiseCipherState)

/**
 * The responder side of `Noise_NNpsk0_25519_ChaChaPoly_SHA256`, the handshake of the ESPHome
 * native API (CP6 of #38). Written from the Noise specification (revision 34), and checked in
 * NoiseResponderTest against values made by an independent implementation. Only the real client
 * shows that ESPHome agrees (the interop job).
 *
 * ```
 * NNpsk0:
 *   -> psk, e
 *   <- e, ee
 * ```
 *
 * Use: [readMessage] with the client's message, then [writeMessage], then [split]. Any other order
 * is an IllegalStateException. A failed read ends the handshake; the object is not used again.
 * The ephemeral private key is given by the caller (random, used once), so tests can fix it.
 */
class NoiseResponder(psk: ByteArray, prologue: ByteArray, ephemeralPrivateKey: ByteArray) {
    private enum class Stage { READ, WRITE, SPLIT, DONE, FAILED }

    private val psk: ByteArray = psk.copyOf()
    private val ephemeralPrivateKey: ByteArray = ephemeralPrivateKey.copyOf()
    private var hash: ByteArray = NoiseHash.sha256(PROTOCOL_NAME)
    private var chainingKey: ByteArray = hash
    private var key: ByteArray? = null
    private var nonce = 0L
    private var remoteEphemeral: ByteArray? = null
    private var stage = Stage.READ

    init {
        require(psk.size == X25519.KEY_BYTES) { "A key is ${X25519.KEY_BYTES} bytes" }
        require(!X25519.isAllZero(psk)) { "The all-zero key is not a key" }
        require(ephemeralPrivateKey.size == X25519.KEY_BYTES) { "A private key is ${X25519.KEY_BYTES} bytes" }
        mixHash(prologue)
    }

    /** Reads the client's message: its ephemeral public key and the empty payload's tag. */
    fun readMessage(message: ByteArray) {
        check(stage == Stage.READ) { "Not the time to read" }
        if (message.size != INITIATOR_MESSAGE_BYTES) fail(NoiseFailure.BAD_MESSAGE)
        mixKeyAndHash(psk)
        val remote = message.copyOfRange(0, X25519.KEY_BYTES)
        mixHash(remote)
        mixKey(remote)
        decryptAndHash(message.copyOfRange(X25519.KEY_BYTES, message.size)) ?: fail(NoiseFailure.MAC_FAILURE)
        remoteEphemeral = remote
        stage = Stage.WRITE
    }

    /** The answer: this side's ephemeral public key and the empty payload's tag. */
    fun writeMessage(): ByteArray {
        check(stage == Stage.WRITE) { "Not the time to write" }
        val publicKey = X25519.publicKey(ephemeralPrivateKey)
        mixHash(publicKey)
        mixKey(publicKey)
        val shared = X25519.scalarMult(ephemeralPrivateKey, checkNotNull(remoteEphemeral))
        if (X25519.isAllZero(shared)) fail(NoiseFailure.BAD_KEY_EXCHANGE)
        mixKey(shared)
        val tag = encryptAndHash(ByteArray(0))
        stage = Stage.SPLIT
        return publicKey + tag
    }

    /** The two directions of the transport. The first key is the client's, so it is the one this side reads with. */
    fun split(): NoiseCiphers {
        check(stage == Stage.SPLIT) { "Not the time to split" }
        val keys = NoiseHash.hkdf(chainingKey, ByteArray(0), 2)
        stage = Stage.DONE
        psk.fill(0)
        ephemeralPrivateKey.fill(0)
        key?.fill(0)
        chainingKey.fill(0)
        return NoiseCiphers(send = NoiseCipherState(keys[1]), receive = NoiseCipherState(keys[0]))
    }

    private fun fail(failure: NoiseFailure): Nothing {
        stage = Stage.FAILED
        psk.fill(0)
        ephemeralPrivateKey.fill(0)
        throw NoiseException(failure)
    }

    private fun mixHash(data: ByteArray) {
        hash = NoiseHash.sha256(hash, data)
    }

    private fun mixKey(inputKeyMaterial: ByteArray) {
        val out = NoiseHash.hkdf(chainingKey, inputKeyMaterial, 2)
        chainingKey = out[0]
        key = out[1]
        nonce = 0
    }

    private fun mixKeyAndHash(inputKeyMaterial: ByteArray) {
        val out = NoiseHash.hkdf(chainingKey, inputKeyMaterial, 3)
        chainingKey = out[0]
        mixHash(out[1])
        key = out[2]
        nonce = 0
    }

    private fun encryptAndHash(plaintext: ByteArray): ByteArray {
        val ciphertext = ChaChaPoly.encrypt(checkNotNull(key), nonce, hash, plaintext)
        nonce++
        mixHash(ciphertext)
        return ciphertext
    }

    private fun decryptAndHash(ciphertext: ByteArray): ByteArray? {
        val plaintext = ChaChaPoly.decrypt(checkNotNull(key), nonce, hash, ciphertext) ?: return null
        nonce++
        mixHash(ciphertext)
        return plaintext
    }

    companion object {
        private val PROTOCOL_NAME = "Noise_NNpsk0_25519_ChaChaPoly_SHA256".toByteArray(Charsets.US_ASCII)
        private val PROLOGUE_PREFIX = "NoiseAPIInit".toByteArray(Charsets.US_ASCII)

        /** The client's ephemeral public key and the tag of an empty payload. */
        const val INITIATOR_MESSAGE_BYTES = X25519.KEY_BYTES + ChaChaPoly.TAG_BYTES

        /** The same for the answer. */
        const val RESPONDER_MESSAGE_BYTES = X25519.KEY_BYTES + ChaChaPoly.TAG_BYTES

        /**
         * What ESPHome uses as the prologue: `NoiseAPIInit`, then the size of the client's hello
         * frame as two bytes, big endian, then that frame's body. Both sides must agree on it, or the
         * first message does not authenticate.
         */
        fun prologue(clientHello: ByteArray): ByteArray {
            require(clientHello.size <= 0xFFFF) { "The hello is too large" }
            val size = byteArrayOf((clientHello.size ushr 8).toByte(), clientHello.size.toByte())
            return PROLOGUE_PREFIX + size + clientHello
        }
    }
}
