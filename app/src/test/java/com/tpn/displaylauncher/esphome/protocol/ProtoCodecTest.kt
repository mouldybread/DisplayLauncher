package com.tpn.displaylauncher.esphome.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtoCodecTest {
    // The examples below are from the protobuf encoding guide: field 1 holding 150 is 08 96 01, and
    // field 2 holding the string "testing" is 12 07 74 65 73 74 69 6e 67.

    @Test
    fun `a number is written as a varint`() {
        assertArrayEquals(bytes(0x08, 0x96, 0x01), ProtoWriter().uint32(1, 150).toByteArray())
        assertArrayEquals(bytes(0x08, 0x01), ProtoWriter().uint32(1, 1).toByteArray())
        assertArrayEquals(bytes(0x08, 0x7F), ProtoWriter().uint32(1, 127).toByteArray())
        assertArrayEquals(bytes(0x08, 0x80, 0x01), ProtoWriter().uint32(1, 128).toByteArray())
        assertArrayEquals(bytes(0x08, 0xAC, 0x02), ProtoWriter().uint32(1, 300).toByteArray())
        assertArrayEquals(bytes(0x08, 0xFF, 0xFF, 0xFF, 0xFF, 0x0F), ProtoWriter().uint32(1, -1).toByteArray())
    }

    @Test
    fun `zero, false and empty text are left out`() {
        val written = ProtoWriter().uint32(1, 0).bool(2, false).string(3, "", 10).bytes(4, ByteArray(0), 10)
        assertEquals(0, written.toByteArray().size)
    }

    @Test
    fun `a string is written with its length`() {
        assertArrayEquals(
            bytes(0x12, 0x07, 0x74, 0x65, 0x73, 0x74, 0x69, 0x6e, 0x67),
            ProtoWriter().string(2, "testing", 100).toByteArray()
        )
    }

    @Test
    fun `a fixed32 is written low byte first and is kept when zero`() {
        assertArrayEquals(bytes(0x15, 0x04, 0x03, 0x02, 0x01), ProtoWriter().fixed32(2, 0x01020304).toByteArray())
        assertArrayEquals(bytes(0x15, 0x00, 0x00, 0x00, 0x00), ProtoWriter().fixed32(2, 0).toByteArray())
    }

    @Test
    fun `the writer refuses a value over its limit and a bad field number`() {
        expectIllegalArgument { ProtoWriter().string(1, "abcd", 3) }
        expectIllegalArgument { ProtoWriter().bytes(1, ByteArray(4), 3) }
        expectIllegalArgument { ProtoWriter().uint32(0, 1) }
    }

    @Test
    fun `the limit counts bytes, not characters`() {
        // "\u00e9" is two bytes.
        ProtoWriter().string(1, "\u00e9", 2)
        expectIllegalArgument { ProtoWriter().string(1, "\u00e9", 1) }
    }

    @Test
    fun `the reader reads what the guide shows`() {
        val reader = ProtoReader(bytes(0x08, 0x96, 0x01, 0x12, 0x07, 0x74, 0x65, 0x73, 0x74, 0x69, 0x6e, 0x67))
        assertTrue(reader.nextField())
        assertEquals(1, reader.fieldNumber)
        assertEquals(Wire.VARINT, reader.wireType)
        assertEquals(150, reader.uint32())
        assertTrue(reader.nextField())
        assertEquals(2, reader.fieldNumber)
        assertEquals(Wire.LENGTH, reader.wireType)
        assertEquals("testing", reader.string(100))
        assertFalse(reader.nextField())
    }

    @Test
    fun `numbers, flags, text and fixed32 survive a round trip`() {
        val payload = ProtoWriter()
            .uint32(1, -1)
            .bool(2, true)
            .string(3, "Caf\u00e9 \u2615", 100)
            .fixed32(4, 0x7EADBEEF)
            .bytes(5, bytes(1, 2, 3), 10)
            .toByteArray()
        val reader = ProtoReader(payload)
        assertTrue(reader.nextField()); assertEquals(-1, reader.uint32())
        assertTrue(reader.nextField()); assertTrue(reader.bool())
        assertTrue(reader.nextField()); assertEquals("Caf\u00e9 \u2615", reader.string(100))
        assertTrue(reader.nextField()); assertEquals(0x7EADBEEF, reader.fixed32())
        assertTrue(reader.nextField()); assertArrayEquals(bytes(1, 2, 3), reader.bytes(10))
        assertFalse(reader.nextField())
    }

    @Test
    fun `text that is not valid UTF-8 is refused`() {
        val reader = ProtoReader(bytes(0x0A, 0x02, 0xC3, 0x28))
        assertTrue(reader.nextField())
        expectProtocolError { reader.string(10) }
    }

    @Test
    fun `text over the limit is refused`() {
        val reader = ProtoReader(bytes(0x12, 0x07, 0x74, 0x65, 0x73, 0x74, 0x69, 0x6e, 0x67))
        assertTrue(reader.nextField())
        expectProtocolError { reader.string(6) }
    }

    @Test
    fun `a field that is cut short is refused`() {
        val number = ProtoReader(bytes(0x08, 0x96))
        assertTrue(number.nextField())
        expectProtocolError { number.uint32() }

        val text = ProtoReader(bytes(0x12, 0x07, 0x74))
        assertTrue(text.nextField())
        expectProtocolError { text.string(100) }

        val fixed = ProtoReader(bytes(0x15, 0x01, 0x02))
        assertTrue(fixed.nextField())
        expectProtocolError { fixed.fixed32() }

        expectProtocolError { ProtoReader(bytes(0x08, 0x96)).apply { nextField(); skip() } }
    }

    @Test
    fun `a number of more than ten bytes is refused`() {
        val payload = bytes(0x08, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x01)
        val reader = ProtoReader(payload)
        assertTrue(reader.nextField())
        expectProtocolError { reader.uint32() }
    }

    @Test
    fun `a number that does not fit 32 bits is refused`() {
        // 2^32 exactly.
        val reader = ProtoReader(bytes(0x08, 0x80, 0x80, 0x80, 0x80, 0x10))
        assertTrue(reader.nextField())
        expectProtocolError { reader.uint32() }
    }

    @Test
    fun `field number zero is refused`() {
        expectProtocolError { ProtoReader(bytes(0x00, 0x01)).nextField() }
    }

    @Test
    fun `a known field with the wrong type is refused`() {
        val reader = ProtoReader(bytes(0x12, 0x01, 0x41))
        assertTrue(reader.nextField())
        expectProtocolError { reader.uint32() }
        expectProtocolError { reader.fixed32() }
        expectProtocolError { reader.bool() }
    }

    @Test
    fun `unknown fields of every supported type are skipped`() {
        val payload = bytes(
            0x08, 0x01,
            0x11, 1, 2, 3, 4, 5, 6, 7, 8,
            0x1A, 0x02, 0xAA, 0xBB,
            0x25, 1, 2, 3, 4,
            0x28, 0x07
        )
        val reader = ProtoReader(payload)
        var last = 0
        while (reader.nextField()) {
            if (reader.fieldNumber == 5) last = reader.uint32() else reader.skip()
        }
        assertEquals(7, last)
    }

    @Test
    fun `groups are refused`() {
        val reader = ProtoReader(bytes(0x0B, 0x0C))
        assertTrue(reader.nextField())
        expectProtocolError { reader.skip() }
    }

    @Test
    fun `skipping past the end is refused`() {
        val reader = ProtoReader(bytes(0x0A, 0x05, 0x01))
        assertTrue(reader.nextField())
        expectProtocolError { reader.skip() }
    }
}
