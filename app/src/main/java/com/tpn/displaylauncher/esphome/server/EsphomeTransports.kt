package com.tpn.displaylauncher.esphome.server

import com.tpn.displaylauncher.esphome.noise.ChaChaPoly
import com.tpn.displaylauncher.esphome.noise.NoiseAuthenticationException
import com.tpn.displaylauncher.esphome.noise.NoiseTransport
import com.tpn.displaylauncher.esphome.protocol.Frame
import com.tpn.displaylauncher.esphome.protocol.PlainFrameReader
import com.tpn.displaylauncher.esphome.protocol.PlainFrames
import com.tpn.displaylauncher.esphome.protocol.ProtocolException
import java.io.InputStream

/**
 * Where the Noise key comes from. The server asks for it at the start of every handshake, so a
 * key that was just regenerated applies to the next connection. The server wipes the array it is
 * given after use, so return a fresh copy. Null means there is no key and encrypted clients are
 * closed. Never log what this returns.
 */
fun interface NoiseKeySource {
    fun key(): ByteArray?
}

/** Reads and writes the messages of one client, plaintext or encrypted. A client keeps one for its whole connection. */
internal interface FrameTransport {
    /** The next message, or null when the client ended the stream between two frames. Anything not valid is a [ProtocolException]. */
    fun read(): Frame?

    fun encode(type: Int, payload: ByteArray): ByteArray
}

internal class PlainTransport(input: InputStream) : FrameTransport {
    private val reader = PlainFrameReader(input)

    override fun read(): Frame? = reader.read()

    override fun encode(type: Int, payload: ByteArray): ByteArray = PlainFrames.encode(type, payload)
}

/**
 * The framing of the Noise handshake and of the encrypted connection (ESPHome 2026.11.3, see
 * docs/design/esphome-noise.md). Every frame is the indicator 0x01, a 16-bit big-endian size and
 * that many bytes. Handshake frames start with a status byte (0 for a message, 1 for a reject whose
 * rest is text). Data frames hold the encrypted type, length and payload, and end with the tag.
 */
internal object NoiseFrames {
    const val INDICATOR = 0x01
    const val HEADER_BYTES = 3

    /** ESPHome's limit (MAX_HANDSHAKE_SIZE) for the hello and for the handshake message. */
    const val MAX_HANDSHAKE_BYTES = 128

    /** The most this server reads in one encrypted frame. It is ours: every message a client sends is small. */
    const val MAX_READ_BODY_BYTES = 16 * 1024

    /** What the 16-bit size allows after the encrypted type and length, and the tag. */
    const val MAX_WRITE_PAYLOAD_BYTES = 0xFFFF - 4 - ChaChaPoly.TAG_BYTES

    const val STATUS_OK = 0
    const val STATUS_REJECT = 1

    // These texts are ESPHome's own. The first is the one clients match to report a wrong key.
    const val REJECT_MAC_FAILURE = "Handshake MAC failure"
    const val REJECT_HANDSHAKE_ERROR = "Handshake error"
    const val REJECT_BAD_INDICATOR = "Bad indicator byte"
    const val REJECT_BAD_PACKET_LEN = "Bad handshake packet len"
    const val REJECT_EMPTY = "Empty handshake message"
    const val REJECT_BAD_STATUS = "Bad handshake error byte"

    fun frame(body: ByteArray): ByteArray {
        require(body.size <= 0xFFFF) { "The frame body is too large" }
        val out = ByteArray(HEADER_BYTES + body.size)
        out[0] = INDICATOR.toByte()
        out[1] = (body.size ushr 8).toByte()
        out[2] = body.size.toByte()
        System.arraycopy(body, 0, out, HEADER_BYTES, body.size)
        return out
    }

    fun reject(text: String): ByteArray = frame(byteArrayOf(STATUS_REJECT.toByte()) + text.toByteArray(Charsets.US_ASCII))

    /** The server hello: the protocol (1), the node name and the MAC address as twelve lowercase hex digits, each ending with a zero. */
    fun serverHello(name: String, macAddress: String): ByteArray {
        val mac = macAddress.replace(":", "").lowercase()
        return frame(
            byteArrayOf(1) + name.toByteArray(Charsets.UTF_8) + byteArrayOf(0) +
                mac.toByteArray(Charsets.US_ASCII) + byteArrayOf(0)
        )
    }

    fun readFully(input: InputStream, size: Int): ByteArray {
        val buffer = ByteArray(size)
        var done = 0
        while (done < size) {
            val n = input.read(buffer, done, size - done)
            if (n < 0) throw ProtocolException("Frame is cut short")
            done += n
        }
        return buffer
    }

    fun readSize(input: InputStream): Int {
        val high = input.read()
        val low = input.read()
        if (high < 0 || low < 0) throw ProtocolException("Frame is cut short")
        return (high shl 8) or low
    }
}

/** A handshake frame that ESPHome answers with a reject: the text is sent to the client and the connection ends. */
internal class HandshakeRejected(val text: String) : Exception(text)

/**
 * Encrypted messages after a finished handshake. A frame that does not authenticate, repeats an
 * earlier one, is too large, or is too short for its own length is a [ProtocolException] with no
 * detail, and the server closes the connection.
 */
internal class NoiseFrameTransport(
    private val input: InputStream,
    private val cipher: NoiseTransport
) : FrameTransport {
    override fun read(): Frame? {
        val indicator = input.read()
        if (indicator == -1) return null
        if (indicator != NoiseFrames.INDICATOR) throw ProtocolException("Not an encrypted frame")
        val size = NoiseFrames.readSize(input)
        if (size > NoiseFrames.MAX_READ_BODY_BYTES) throw ProtocolException("Frame is too large")
        val body = NoiseFrames.readFully(input, size)
        val plain = try {
            cipher.receive.decrypt(body)
        } catch (e: NoiseAuthenticationException) {
            throw ProtocolException("Frame is not valid")
        }
        if (plain.size < 4) throw ProtocolException("Frame is too short")
        val type = ((plain[0].toInt() and 0xFF) shl 8) or (plain[1].toInt() and 0xFF)
        val length = ((plain[2].toInt() and 0xFF) shl 8) or (plain[3].toInt() and 0xFF)
        if (length > plain.size - 4) throw ProtocolException("Frame is too short")
        return Frame(type, plain.copyOfRange(4, 4 + length))
    }

    override fun encode(type: Int, payload: ByteArray): ByteArray {
        require(type in 0..0xFFFF) { "Bad message type $type" }
        require(payload.size <= NoiseFrames.MAX_WRITE_PAYLOAD_BYTES) { "Payload of ${payload.size} bytes is over the limit" }
        val plain = ByteArray(4 + payload.size)
        plain[0] = (type ushr 8).toByte()
        plain[1] = type.toByte()
        plain[2] = (payload.size ushr 8).toByte()
        plain[3] = payload.size.toByte()
        System.arraycopy(payload, 0, plain, 4, payload.size)
        return NoiseFrames.frame(cipher.send.encrypt(plain))
    }
}
