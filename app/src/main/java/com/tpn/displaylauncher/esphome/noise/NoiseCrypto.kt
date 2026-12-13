package com.tpn.displaylauncher.esphome.noise

import java.security.GeneralSecurityException
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * A message did not pass its authentication tag. It says nothing about why (a wrong key, a changed
 * message and a wrong counter look the same) and never holds a key, a message or a tag.
 */
class NoiseAuthenticationException : Exception("Authentication failed")

/**
 * ChaCha20-Poly1305 as the Noise framework uses it: a 32-byte key, and a nonce of 32 zero bits
 * followed by the 64-bit counter in little endian. The cipher is the platform's (Android from API
 * 28, so the minimum SDK of 29 has it); this class only builds the nonce and keeps the failures
 * apart. A new cipher object is made for every call, because the JDK refuses to use one key and
 * nonce twice on the same object.
 */
object ChaChaPoly {
    const val KEY_BYTES = 32
    const val TAG_BYTES = 16
    private const val NONCE_BYTES = 12

    // The JDK knows the first name; Android knows the second (and may know both).
    private val transformations = listOf("ChaCha20-Poly1305", "ChaCha20/Poly1305/NoPadding")

    private val transformation: String by lazy {
        transformations.firstOrNull { works(it) }
            ?: throw IllegalStateException("This platform has no ChaCha20-Poly1305")
    }

    private fun works(name: String): Boolean = try {
        val cipher = Cipher.getInstance(name)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(ByteArray(KEY_BYTES), "ChaCha20"), IvParameterSpec(ByteArray(NONCE_BYTES)))
        cipher.doFinal(ByteArray(0)).size == TAG_BYTES
    } catch (e: GeneralSecurityException) {
        false
    }

    /** The plaintext, then the 16-byte tag. [ad] is authenticated and not encrypted. */
    fun encrypt(key: ByteArray, counter: Long, ad: ByteArray, plaintext: ByteArray): ByteArray {
        val cipher = start(Cipher.ENCRYPT_MODE, key, counter, ad)
        return cipher.doFinal(plaintext)
    }

    /** Throws [NoiseAuthenticationException] when [data] (ciphertext and tag) does not verify. */
    fun decrypt(key: ByteArray, counter: Long, ad: ByteArray, data: ByteArray): ByteArray {
        if (data.size < TAG_BYTES) throw NoiseAuthenticationException()
        val cipher = start(Cipher.DECRYPT_MODE, key, counter, ad)
        return try {
            cipher.doFinal(data)
        } catch (e: GeneralSecurityException) {
            throw NoiseAuthenticationException()
        }
    }

    private fun start(mode: Int, key: ByteArray, counter: Long, ad: ByteArray): Cipher {
        require(key.size == KEY_BYTES) { "A ChaCha20-Poly1305 key is $KEY_BYTES bytes" }
        val cipher = Cipher.getInstance(transformation)
        cipher.init(mode, SecretKeySpec(key, "ChaCha20"), IvParameterSpec(nonce(counter)))
        if (ad.isNotEmpty()) cipher.updateAAD(ad)
        return cipher
    }

    internal fun nonce(counter: Long): ByteArray {
        val nonce = ByteArray(NONCE_BYTES)
        for (i in 0 until 8) nonce[4 + i] = (counter ushr (8 * i)).toByte()
        return nonce
    }
}

/** SHA-256, HMAC-SHA-256 and the HKDF of the Noise framework (section 4.3), all from the platform. */
object NoiseHash {
    const val HASH_BYTES = 32

    fun sha256(vararg parts: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        for (part in parts) digest.update(part)
        return digest.digest()
    }

    fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /** Two or three outputs of the Noise HKDF, from a 32-byte chaining key and any input. */
    fun hkdf(chainingKey: ByteArray, input: ByteArray, outputs: Int): List<ByteArray> {
        require(outputs == 2 || outputs == 3) { "HKDF gives two or three outputs" }
        require(chainingKey.size == HASH_BYTES) { "The chaining key is $HASH_BYTES bytes" }
        val temp = hmac(chainingKey, input)
        val first = hmac(temp, byteArrayOf(1))
        val second = hmac(temp, first + byteArrayOf(2))
        if (outputs == 2) return listOf(first, second)
        val third = hmac(temp, second + byteArrayOf(3))
        return listOf(first, second, third)
    }
}
