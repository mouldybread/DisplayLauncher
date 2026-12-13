package com.tpn.displaylauncher.esphome.noise

import java.security.GeneralSecurityException
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * SHA-256, HMAC-SHA-256 and the HKDF of the Noise specification (section 4.3), from the platform.
 * See docs/design/esphome-noise.md.
 */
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

    /** Noise HKDF: two or three outputs of 32 bytes from a chaining key and some input key material. */
    fun hkdf(chainingKey: ByteArray, inputKeyMaterial: ByteArray, outputs: Int): List<ByteArray> {
        require(outputs == 2 || outputs == 3) { "HKDF gives two or three outputs" }
        val temp = hmac(chainingKey, inputKeyMaterial)
        val first = hmac(temp, byteArrayOf(1))
        val second = hmac(temp, first + byteArrayOf(2))
        if (outputs == 2) return listOf(first, second)
        return listOf(first, second, hmac(temp, second + byteArrayOf(3)))
    }
}

/**
 * ChaCha20-Poly1305 as the Noise specification uses it (section 5.1): a 32-byte key, a 12-byte
 * nonce of four zero bytes and the 64-bit counter in little endian, the associated data, and a
 * 16-byte tag after the ciphertext. The cipher is the platform's: the JDK knows it as
 * `ChaCha20-Poly1305` and Android (from API 28) as `ChaCha20/Poly1305/NoPadding`.
 *
 * A new cipher object is made for every call. The JDK refuses to encrypt twice with one key and
 * nonce on the same object, and a counter that was reused would be a bug worth stopping at.
 */
object ChaChaPoly {
    const val KEY_BYTES = 32
    const val TAG_BYTES = 16

    private val TRANSFORMATIONS = listOf("ChaCha20-Poly1305", "ChaCha20/Poly1305/NoPadding")

    @Volatile
    private var transformation: String? = null

    fun encrypt(key: ByteArray, counter: Long, associatedData: ByteArray, plaintext: ByteArray): ByteArray {
        require(key.size == KEY_BYTES) { "A key is $KEY_BYTES bytes" }
        val cipher = newCipher(Cipher.ENCRYPT_MODE, key, counter)
        if (associatedData.isNotEmpty()) cipher.updateAAD(associatedData)
        return cipher.doFinal(plaintext)
    }

    /** The plaintext, or null when the tag does not match or the input is too short. */
    fun decrypt(key: ByteArray, counter: Long, associatedData: ByteArray, ciphertext: ByteArray): ByteArray? {
        require(key.size == KEY_BYTES) { "A key is $KEY_BYTES bytes" }
        if (ciphertext.size < TAG_BYTES) return null
        return try {
            val cipher = newCipher(Cipher.DECRYPT_MODE, key, counter)
            if (associatedData.isNotEmpty()) cipher.updateAAD(associatedData)
            cipher.doFinal(ciphertext)
        } catch (e: GeneralSecurityException) {
            null
        }
    }

    private fun nonce(counter: Long): ByteArray {
        val nonce = ByteArray(12)
        for (i in 0 until 8) nonce[4 + i] = (counter ushr (8 * i)).toByte()
        return nonce
    }

    private fun newCipher(mode: Int, key: ByteArray, counter: Long): Cipher {
        val spec = IvParameterSpec(nonce(counter))
        val secret = SecretKeySpec(key, "ChaCha20")
        val known = transformation
        if (known != null) {
            return Cipher.getInstance(known).also { it.init(mode, secret, spec) }
        }
        var failure: GeneralSecurityException? = null
        for (candidate in TRANSFORMATIONS) {
            try {
                val cipher = Cipher.getInstance(candidate)
                cipher.init(mode, secret, spec)
                transformation = candidate
                return cipher
            } catch (e: GeneralSecurityException) {
                failure = e
            }
        }
        throw IllegalStateException("The platform has no ChaCha20-Poly1305", failure)
    }
}
