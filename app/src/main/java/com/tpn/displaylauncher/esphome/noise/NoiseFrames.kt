package com.tpn.displaylauncher.esphome.noise

import java.io.InputStream

/**
 * The frame of the encrypted ESPHome native API (CP6 of #38): the indicator `0x01`, the size of the
 * body as two bytes (big endian), then the body. During the handshake the body is a status byte
 * and a Noise message (or, from the server, a reject text); afterwards it is an encrypted message.
 * The sizes are from esphome/components/noise/noise.h at the 2026.11.3 tag.
 */
object NoiseFrames {
    const val INDICATOR = 0x01
    const val HEADER_BYTES = 3

    /** ESPHome's MAX_HANDSHAKE_SIZE: the largest body a handshake frame may have. */
    const val MAX_HANDSHAKE_BYTES = 128

    /**
     * The largest body of a data frame: a message of at most 32 KiB, its four byte header and the
     * 16 byte tag. The limit is ours (the size field allows 65535); no message this server reads or
     * sends is near it.
     */
    const val MAX_DATA_BYTES = 32 * 1024 + 4 + ChaChaPoly.TAG_BYTES

    fun frame(body: ByteArray): ByteArray {
        require(body.size <= 0xFFFF) { "A frame body is at most 65535 bytes" }
        val out = ByteArray(HEADER_BYTES + body.size)
        out[0] = INDICATOR.toByte()
        out[1] = (body.size ushr 8).toByte()
        out[2] = body.size.toByte()
        System.arraycopy(body, 0, out, HEADER_BYTES, body.size)
        return out
    }
}

class NoiseFrameException(val kind: Kind) : Exception(kind.name) {
    enum class Kind { BAD_INDICATOR, TOO_LARGE, CUT_SHORT }
}

/**
 * Reads frames from a stream, blocking. The caller sets a socket read timeout. The body is not
 * read until its size has passed the limit, so a peer cannot make this allocate more.
 */
class NoiseFrameReader(private val input: InputStream) {
    /** The body of the next frame, or null when the stream ended cleanly between two frames. */
    fun read(maxBytes: Int): ByteArray? {
        val first = input.read()
        if (first == -1) return null
        if (first != NoiseFrames.INDICATOR) throw NoiseFrameException(NoiseFrameException.Kind.BAD_INDICATOR)
        val high = input.read()
        val low = input.read()
        if (high == -1 || low == -1) throw NoiseFrameException(NoiseFrameException.Kind.CUT_SHORT)
        val size = (high shl 8) or low
        if (size > maxBytes) throw NoiseFrameException(NoiseFrameException.Kind.TOO_LARGE)
        val body = ByteArray(size)
        var done = 0
        while (done < size) {
            val n = input.read(body, done, size - done)
            if (n < 0) throw NoiseFrameException(NoiseFrameException.Kind.CUT_SHORT)
            done += n
        }
        return body
    }
}
