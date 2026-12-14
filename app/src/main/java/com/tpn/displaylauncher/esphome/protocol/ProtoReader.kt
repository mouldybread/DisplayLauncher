package com.tpn.displaylauncher.esphome.protocol

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Reads one protobuf message that is already in memory (a frame is at most 64 KiB).
 *
 * Use it in a loop: call [nextField], read or [skip] the field by its [fieldNumber], and stop when
 * it returns false. Reading a known field with the wrong wire type is an error, not a skip. A
 * field number the caller does not know is skipped with [skip], as protobuf requires.
 */
class ProtoReader(private val data: ByteArray) {
    private var pos = 0

    var fieldNumber: Int = 0
        private set
    var wireType: Int = 0
        private set

    /** Moves to the next field. Returns false at the end of the message. */
    fun nextField(): Boolean {
        if (pos >= data.size) return false
        val tag = rawVarint()
        val number = tag ushr 3
        if (number < 1L || number > ProtoWriter.MAX_FIELD.toLong()) throw ProtocolException("Bad field number")
        fieldNumber = number.toInt()
        wireType = (tag and 7L).toInt()
        return true
    }

    /** An unsigned 32-bit number. Values above Int.MAX_VALUE come back negative, as in Java. */
    fun uint32(): Int {
        expect(Wire.VARINT)
        val value = rawVarint()
        if (value < 0L || value > 0xFFFFFFFFL) throw ProtocolException("Field $fieldNumber does not fit 32 bits")
        return value.toInt()
    }

    fun bool(): Boolean {
        expect(Wire.VARINT)
        return rawVarint() != 0L
    }

    /** Text, at most [maxBytes] bytes of valid UTF-8. */
    fun string(maxBytes: Int): String {
        val raw = lengthDelimited(maxBytes)
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(raw))
                .toString()
        } catch (e: CharacterCodingException) {
            throw ProtocolException("Field $fieldNumber is not valid UTF-8")
        }
    }

    fun bytes(maxBytes: Int): ByteArray = lengthDelimited(maxBytes)

    fun fixed32(): Int {
        expect(Wire.FIXED32)
        advance(4)
        var value = 0
        for (i in 0 until 4) value = value or ((data[pos - 4 + i].toInt() and 0xFF) shl (8 * i))
        return value
    }

    /** Skips the current field, whatever it holds. Groups are refused. */
    fun skip() {
        when (wireType) {
            Wire.VARINT -> rawVarint()
            Wire.FIXED64 -> advance(8L)
            Wire.LENGTH -> advance(rawVarint())
            Wire.FIXED32 -> advance(4L)
            else -> throw ProtocolException("Unsupported wire type $wireType")
        }
    }

    private fun lengthDelimited(maxBytes: Int): ByteArray {
        expect(Wire.LENGTH)
        val length = rawVarint()
        if (length < 0L || length > maxBytes.toLong()) throw ProtocolException("Field $fieldNumber is too long")
        advance(length)
        return data.copyOfRange(pos - length.toInt(), pos)
    }

    private fun expect(expected: Int) {
        if (wireType != expected) throw ProtocolException("Field $fieldNumber has the wrong type")
    }

    private fun advance(count: Long) {
        if (count < 0L || count > (data.size - pos).toLong()) throw ProtocolException("Message is cut short")
        pos += count.toInt()
    }

    private fun rawVarint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            if (pos >= data.size) throw ProtocolException("Number is cut short")
            val b = data[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
            if (shift >= 70) throw ProtocolException("Number is too long")
        }
    }
}
