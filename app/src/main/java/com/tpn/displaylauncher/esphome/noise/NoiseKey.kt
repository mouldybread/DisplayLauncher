package com.tpn.displaylauncher.esphome.noise

import java.util.Base64
import java.util.Random

/**
 * The ESPHome Noise key (CP6 of #38): 32 bytes, written as base64 (44 characters), as in the
 * `encryption: key:` line of an ESPHome file and in the box Home Assistant asks for. The all-zero
 * key is never a key: ESPHome keeps it for a device that has none yet (see esphome/components/
 * noise/noise.h), so this app never makes it and never accepts it.
 *
 * Nothing here logs. A key is passed around as bytes, and as text only where a person copies it.
 */
object NoiseKey {
    const val BYTES = 32

    /** A new random key. A key of all zero bytes is made again. */
    fun generate(random: Random): ByteArray {
        while (true) {
            val key = ByteArray(BYTES)
            random.nextBytes(key)
            if (!X25519.isAllZero(key)) return key
        }
    }

    fun encode(key: ByteArray): String {
        require(key.size == BYTES) { "A key is $BYTES bytes" }
        return Base64.getEncoder().encodeToString(key)
    }

    /** The key, or null when the text is not base64 of exactly 32 bytes that are not all zero. */
    fun decode(text: String?): ByteArray? {
        if (text == null || text.length != 44) return null
        val key = try {
            Base64.getDecoder().decode(text)
        } catch (e: IllegalArgumentException) {
            return null
        }
        if (key.size != BYTES || X25519.isAllZero(key)) return null
        if (Base64.getEncoder().encodeToString(key) != text) return null
        return key
    }
}
