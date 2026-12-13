package com.tpn.displaylauncher.esphome.noise

/**
 * The client side of the handshake, for tests only: a second, separate piece of code that follows
 * the same specification as [NoiseResponder]. [NoiseTestInitiatorTest] pins it to values made by an
 * independent implementation, so the socket tests can use it as a client.
 */
class NoiseTestInitiator(
    private val psk: ByteArray,
    clientHello: ByteArray,
    private val ephemeralPrivateKey: ByteArray
) {
    private var hash: ByteArray = NoiseHash.sha256("Noise_NNpsk0_25519_ChaChaPoly_SHA256".toByteArray(Charsets.US_ASCII))
    private var chainingKey: ByteArray = hash
    private var key: ByteArray? = null
    private var nonce = 0L

    init {
        hash = NoiseHash.sha256(hash, NoiseResponder.prologue(clientHello))
    }

    /** The message for the server: the ephemeral public key and the tag of an empty payload. */
    fun firstMessage(): ByteArray {
        mixKeyAndHash(psk)
        val publicKey = X25519.publicKey(ephemeralPrivateKey)
        hash = NoiseHash.sha256(hash, publicKey)
        mixKey(publicKey)
        val tag = ChaChaPoly.encrypt(checkNotNull(key), nonce, hash, ByteArray(0))
        nonce++
        hash = NoiseHash.sha256(hash, tag)
        return publicKey + tag
    }

    /** Reads the server's answer. Null when it does not authenticate. */
    fun finish(answer: ByteArray): NoiseCiphers? {
        require(answer.size == NoiseResponder.RESPONDER_MESSAGE_BYTES) { "Bad answer size" }
        val remote = answer.copyOfRange(0, X25519.KEY_BYTES)
        hash = NoiseHash.sha256(hash, remote)
        mixKey(remote)
        mixKey(X25519.scalarMult(ephemeralPrivateKey, remote))
        val tag = answer.copyOfRange(X25519.KEY_BYTES, answer.size)
        ChaChaPoly.decrypt(checkNotNull(key), nonce, hash, tag) ?: return null
        nonce++
        hash = NoiseHash.sha256(hash, tag)
        val keys = NoiseHash.hkdf(chainingKey, ByteArray(0), 2)
        return NoiseCiphers(send = NoiseCipherState(keys[0]), receive = NoiseCipherState(keys[1]))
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
        hash = NoiseHash.sha256(hash, out[1])
        key = out[2]
        nonce = 0
    }
}
