package com.tpn.displaylauncher.esphome.protocol

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** One message on the wire: its type id and its protobuf payload. */
class Frame(val type: Int, val payload: ByteArray)

/**
 * The plaintext frame of the ESPHome native API: a zero byte, the payload size as a varint (the
 * type is not part of it), the message type as a varint, then the payload.
 */
object PlainFrames {
    const val INDICATOR = 0

    /** No message this server reads or sends is near this size. The limit is ours, not ESPHome's. */
    const val MAX_PAYLOAD_BYTES = 64 * 1024

    fun encode(type: Int, payload: ByteArray): ByteArray {
        require(type >= 0) { "Bad message type $type" }
        require(payload.size <= MAX_PAYLOAD_BYTES) { "Payload of ${payload.size} bytes is over the limit" }
        val out = ByteArrayOutputStream(payload.size + 11)
        out.write(INDICATOR)
        Varint.write(out, payload.size.toLong())
        Varint.write(out, type.toLong())
        out.write(payload, 0, payload.size)
        return out.toByteArray()
    }
}

/**
 * Reads plaintext frames from a stream, blocking. The caller sets a socket read timeout. Anything
 * that is not a well-formed frame within the size limit is a [ProtocolException]; the payload is
 * not read until its size has passed the limit, so a peer cannot make this allocate more.
 */
class PlainFrameReader(
    private val input: InputStream,
    private val maxPayload: Int = PlainFrames.MAX_PAYLOAD_BYTES
) {
    /** The next frame, or null when the stream ended cleanly between two frames. */
    fun read(): Frame? {
        val first = input.read()
        if (first == -1) return null
        if (first != PlainFrames.INDICATOR) throw ProtocolException("Not a plaintext frame")
        val size = readHeaderNumber()
        val type = readHeaderNumber()
        if (size > maxPayload.toLong()) throw ProtocolException("Frame is too large")
        if (type > Int.MAX_VALUE.toLong()) throw ProtocolException("Unknown message type")
        val payload = ByteArray(size.toInt())
        readFully(payload)
        return Frame(type.toInt(), payload)
    }

    /** A varint of at most 32 bits, read byte by byte so a short read cannot lose data. */
    private fun readHeaderNumber(): Long {
        var result = 0L
        for (i in 0 until 5) {
            val b = input.read()
            if (b == -1) throw ProtocolException("Frame is cut short")
            result = result or ((b and 0x7F).toLong() shl (7 * i))
            if ((b and 0x80) == 0) {
                if (result > 0xFFFFFFFFL) throw ProtocolException("Frame number does not fit 32 bits")
                return result
            }
        }
        throw ProtocolException("Frame number is too long")
    }

    private fun readFully(buffer: ByteArray) {
        var done = 0
        while (done < buffer.size) {
            val n = input.read(buffer, done, buffer.size - done)
            if (n < 0) throw ProtocolException("Frame is cut short")
            done += n
        }
    }
}
