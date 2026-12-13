package com.tpn.displaylauncher.esphome.server

import com.tpn.displaylauncher.esphome.noise.NoiseCiphers
import com.tpn.displaylauncher.esphome.noise.NoiseFrameException
import com.tpn.displaylauncher.esphome.noise.NoiseFrameReader
import com.tpn.displaylauncher.esphome.noise.NoiseFrames
import com.tpn.displaylauncher.esphome.protocol.Frame
import com.tpn.displaylauncher.esphome.protocol.PlainFrameReader
import com.tpn.displaylauncher.esphome.protocol.PlainFrames
import com.tpn.displaylauncher.esphome.protocol.ProtocolException
import java.io.InputStream

/**
 * How one connection turns bytes into messages and back: plaintext (debug builds and tests) or
 * Noise. The server does not care which. [encode] must be called with the session's lock held,
 * because the Noise transport counts its messages.
 */
internal interface FrameTransport {
    /** The next message, or null at a clean end. A frame that is not valid is a ProtocolException. */
    fun read(): Frame?

    fun encode(type: Int, payload: ByteArray): ByteArray
}

internal class PlainTransport(input: InputStream) : FrameTransport {
    private val reader = PlainFrameReader(input)

    override fun read(): Frame? = reader.read()

    override fun encode(type: Int, payload: ByteArray): ByteArray = PlainFrames.encode(type, payload)
}

/**
 * The data phase of a Noise connection. A message is its type (two bytes) and the payload size
 * (two bytes), both big endian, then the payload, all encrypted in one piece. A payload size
 * larger than what was decrypted is not valid; bytes after the payload are ignored, as ESPHome does.
 */
internal class NoiseDataTransport(
    private val frames: NoiseFrameReader,
    private val ciphers: NoiseCiphers
) : FrameTransport {

    override fun read(): Frame? {
        val body = try {
            frames.read(NoiseFrames.MAX_DATA_BYTES)
        } catch (e: NoiseFrameException) {
            throw ProtocolException("Not a valid encrypted frame")
        } ?: return null
        val plain = ciphers.receive.decrypt(body) ?: throw ProtocolException("An encrypted frame did not authenticate")
        if (plain.size < HEADER_BYTES) throw ProtocolException("An encrypted message is too short")
        val type = ((plain[0].toInt() and 0xFF) shl 8) or (plain[1].toInt() and 0xFF)
        val length = ((plain[2].toInt() and 0xFF) shl 8) or (plain[3].toInt() and 0xFF)
        if (length > plain.size - HEADER_BYTES) throw ProtocolException("An encrypted message is cut short")
        return Frame(type, plain.copyOfRange(HEADER_BYTES, HEADER_BYTES + length))
    }

    override fun encode(type: Int, payload: ByteArray): ByteArray {
        require(type in 0..0xFFFF) { "Bad message type $type" }
        require(payload.size <= 0xFFFF) { "Payload of ${payload.size} bytes is over the limit" }
        require(HEADER_BYTES + payload.size + com.tpn.displaylauncher.esphome.noise.ChaChaPoly.TAG_BYTES <= NoiseFrames.MAX_DATA_BYTES) {
            "Payload of ${payload.size} bytes is over the limit"
        }
        val plain = ByteArray(HEADER_BYTES + payload.size)
        plain[0] = (type ushr 8).toByte()
        plain[1] = type.toByte()
        plain[2] = (payload.size ushr 8).toByte()
        plain[3] = payload.size.toByte()
        System.arraycopy(payload, 0, plain, HEADER_BYTES, payload.size)
        return NoiseFrames.frame(ciphers.send.encrypt(plain))
    }

    private companion object {
        const val HEADER_BYTES = 4
    }
}
