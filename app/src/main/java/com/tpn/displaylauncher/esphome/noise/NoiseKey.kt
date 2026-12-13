package com.tpn.displaylauncher.esphome.noise

import java.util.Base64
import java.util.Random

/**
 * The ESPHome Noise key: 32 random bytes, written as standard base64 (44 characters, with the
 * padding), which is the text a person types into Home Assistant. The all-zero key is never a
 * key: ESPHome keeps it for a device that has no key yet, so a server must not accept it. Nothing
 * here logs, and no error text holds a key.
 */
object NoiseKey {
    const val BYTES = 32

    /** 32 bytes from [random] that are not all zero. */
    fun generate(random: Random): ByteArray {
        while (true) {
            val key = ByteArray(BYTES)
            random.nextBytes(key)
            if (!X25519.isAllZero(key)) return key
        }
    }

    fun encode(key: ByteArray): String {
        require(key.size == BYTES) { "The key is $BYTES bytes" }
        return Base64.getEncoder().encodeToString(key)
    }

    /**
     * The key for [text], or null when it is not exactly the 44-character form of a key that is not
     * all zero: no spaces or line breaks, no URL-safe letters, no missing padding, no extra bits.
     */
    fun decode(text: String?): ByteArray? {
        if (text == null || text.length != 44) return null
        val key = try {
            Base64.getDecoder().decode(text)
        } catch (e: IllegalArgumentException) {
            return null
        }
        if (key.size != BYTES || X25519.isAllZero(key)) return null
        // A form that decodes to the same bytes but is not the canonical text is refused.
        if (encode(key) != text) return null
        return key
    }
}
