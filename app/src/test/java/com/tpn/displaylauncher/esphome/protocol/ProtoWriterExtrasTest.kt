package com.tpn.displaylauncher.esphome.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** The writer functions CP4 adds: element, sint32 and float. */
class ProtoWriterExtrasTest {
    @Test
    fun `an element is written even when it is empty, a bytes field is not`() {
        assertArrayEquals(bytes(0x12, 0x00), ProtoWriter().element(2, ByteArray(0), 10).toByteArray())
        assertEquals(0, ProtoWriter().bytes(2, ByteArray(0), 10).toByteArray().size)
        assertArrayEquals(bytes(0x12, 0x02, 0x01, 0x02), ProtoWriter().element(2, bytes(1, 2), 10).toByteArray())
    }

    @Test
    fun `two empty elements stay two elements`() {
        assertArrayEquals(
            bytes(0x12, 0x00, 0x12, 0x00),
            ProtoWriter().element(2, ByteArray(0), 10).element(2, ByteArray(0), 10).toByteArray()
        )
    }

    @Test
    fun `an element over its limit is refused`() {
        expectIllegalArgument { ProtoWriter().element(2, ByteArray(11), 10) }
        ProtoWriter().element(2, ByteArray(10), 10)
    }

    @Test
    fun `a sint32 is written in zigzag form and zero is left out`() {
        assertEquals(0, ProtoWriter().sint32(5, 0).toByteArray().size)
        assertArrayEquals(bytes(0x28, 0x01), ProtoWriter().sint32(5, -1).toByteArray())
        assertArrayEquals(bytes(0x28, 0x02), ProtoWriter().sint32(5, 1).toByteArray())
        assertArrayEquals(bytes(0x28, 0x04), ProtoWriter().sint32(5, 2).toByteArray())
        assertArrayEquals(bytes(0x28, 0x03), ProtoWriter().sint32(5, -2).toByteArray())
    }

    @Test
    fun `a float is written as four little endian bytes and positive zero is left out`() {
        assertEquals(0, ProtoWriter().float(3, 0f).toByteArray().size)
        assertArrayEquals(
            byteArrayOf(0x1D, 0x00, 0x00, 0x80.toByte(), 0x3F),
            ProtoWriter().float(3, 1.0f).toByteArray()
        )
        assertEquals(5, ProtoWriter().float(3, -0f).toByteArray().size)
    }
}
