package com.tpn.displaylauncher.esphome.protocol

import java.io.ByteArrayOutputStream

/** Wire types of the protobuf encoding. Groups (3 and 4) are not supported. */
object Wire {
    const val VARINT = 0
    const val FIXED64 = 1
    const val LENGTH = 2
    const val START_GROUP = 3
    const val END_GROUP = 4
    const val FIXED32 = 5
}

/**
 * Writes one protobuf message. Like proto3, a zero number, a false flag and an empty string are
 * left out. Every string and byte field has a size limit that the caller names, and a value over
 * it is a programming error (IllegalArgumentException), never silently cut.
 */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun uint32(field: Int, value: Int): ProtoWriter {
        if (value != 0) {
            tag(field, Wire.VARINT)
            Varint.write(out, value.toLong() and 0xFFFFFFFFL)
        }
        return this
    }

    /** A signed 32-bit number in zigzag form (sint32). Zero is left out. */
    fun sint32(field: Int, value: Int): ProtoWriter = uint32(field, (value shl 1) xor (value shr 31))

    fun bool(field: Int, value: Boolean): ProtoWriter {
        if (value) {
            tag(field, Wire.VARINT)
            Varint.write(out, 1L)
        }
        return this
    }

    fun string(field: Int, value: String, maxBytes: Int): ProtoWriter {
        if (value.isEmpty()) return this
        return bytes(field, value.toByteArray(Charsets.UTF_8), maxBytes)
    }

    fun bytes(field: Int, value: ByteArray, maxBytes: Int): ProtoWriter {
        if (value.isEmpty()) return this
        return element(field, value, maxBytes)
    }

    /**
     * One element of a repeated message field. Unlike [bytes] it is written when it is empty,
     * because an empty element still takes its place in the list (a service argument whose value is
     * zero, false or empty text has no fields on the wire).
     */
    fun element(field: Int, value: ByteArray, maxBytes: Int): ProtoWriter {
        require(value.size <= maxBytes) { "Field $field is ${value.size} bytes, the limit is $maxBytes" }
        tag(field, Wire.LENGTH)
        Varint.write(out, value.size.toLong())
        out.write(value, 0, value.size)
        return this
    }

    /** Always written, even when zero: ESPHome entity keys are fixed32 values. */
    fun fixed32(field: Int, value: Int): ProtoWriter {
        tag(field, Wire.FIXED32)
        for (i in 0 until 4) out.write((value ushr (8 * i)) and 0xFF)
        return this
    }

    /** A 32-bit float. Positive zero is left out, as in proto3. */
    fun float(field: Int, value: Float): ProtoWriter {
        val bits = value.toRawBits()
        if (bits != 0) fixed32(field, bits)
        return this
    }

    fun toByteArray(): ByteArray = out.toByteArray()

    private fun tag(field: Int, wireType: Int) {
        require(field in 1..MAX_FIELD) { "Bad field number $field" }
        Varint.write(out, ((field.toLong() shl 3) or wireType.toLong()))
    }

    companion object {
        const val MAX_FIELD = 536_870_911
    }
}
