package com.tpn.displaylauncher.esphome.protocol

import java.io.ByteArrayInputStream
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FramesTest {
    /** A stream that gives one byte per read, the worst case for a reader that assumes more. */
    private class OneByteInput(private val data: ByteArray) : InputStream() {
        private var pos = 0
        override fun read(): Int = if (pos < data.size) data[pos++].toInt() and 0xFF else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val value = read()
            if (value == -1) return -1
            b[off] = value.toByte()
            return 1
        }
    }

    private fun readOne(vararg frame: Int): Frame? = PlainFrameReader(ByteArrayInputStream(bytes(*frame))).read()

    @Test
    fun `a frame is a zero, the size, the type and the payload`() {
        assertArrayEquals(bytes(0x00, 0x03, 0x02, 0x01, 0x02, 0x03), PlainFrames.encode(2, bytes(1, 2, 3)))
        assertArrayEquals(bytes(0x00, 0x00, 0x07), PlainFrames.encode(7, ByteArray(0)))
    }

    @Test
    fun `the size and the type are varints`() {
        val frame = PlainFrames.encode(150, ByteArray(300))
        assertEquals(0x00, frame[0].toInt())
        assertEquals(0xAC, frame[1].toInt() and 0xFF)
        assertEquals(0x02, frame[2].toInt())
        assertEquals(0x96, frame[3].toInt() and 0xFF)
        assertEquals(0x01, frame[4].toInt())
        assertEquals(5 + 300, frame.size)
    }

    @Test
    fun `a hello response has the frame header and payload shown in the design note`() {
        val payload = HelloResponse(name = "dl", serverInfo = "s").encode()
        assertArrayEquals(bytes(0x08, 0x01, 0x10, 0x13, 0x1A, 0x01, 0x73, 0x22, 0x02, 0x64, 0x6C), payload)
        val frame = PlainFrames.encode(MessageIds.HELLO_RESPONSE, payload)
        assertEquals(0x00, frame[0].toInt())
        assertEquals(0x0B, frame[1].toInt())
        assertEquals(0x02, frame[2].toInt())
    }

    @Test
    fun `a payload over the limit is not written`() {
        expectIllegalArgument { PlainFrames.encode(1, ByteArray(PlainFrames.MAX_PAYLOAD_BYTES + 1)) }
        expectIllegalArgument { PlainFrames.encode(-1, ByteArray(0)) }
        PlainFrames.encode(1, ByteArray(PlainFrames.MAX_PAYLOAD_BYTES))
    }

    @Test
    fun `frames are read one after another and the stream ends cleanly`() {
        val data = PlainFrames.encode(1, bytes(9, 8)) + PlainFrames.encode(7, ByteArray(0))
        val reader = PlainFrameReader(ByteArrayInputStream(data))
        val first = reader.read()
        assertNotNull(first)
        assertEquals(1, first!!.type)
        assertArrayEquals(bytes(9, 8), first.payload)
        val second = reader.read()
        assertEquals(7, second!!.type)
        assertEquals(0, second.payload.size)
        assertNull(reader.read())
    }

    @Test
    fun `a stream that gives one byte at a time is read correctly`() {
        val payload = ByteArray(300) { it.toByte() }
        val reader = PlainFrameReader(OneByteInput(PlainFrames.encode(150, payload)))
        val frame = reader.read()!!
        assertEquals(150, frame.type)
        assertArrayEquals(payload, frame.payload)
        assertNull(reader.read())
    }

    @Test
    fun `a frame of the largest size is read`() {
        val payload = ByteArray(PlainFrames.MAX_PAYLOAD_BYTES) { 1 }
        val frame = PlainFrameReader(ByteArrayInputStream(PlainFrames.encode(1, payload))).read()!!
        assertEquals(PlainFrames.MAX_PAYLOAD_BYTES, frame.payload.size)
    }

    @Test
    fun `an encrypted frame indicator is refused`() {
        expectProtocolError { readOne(0x01, 0x00, 0x00) }
    }

    @Test
    fun `a byte that is not a frame is refused`() {
        expectProtocolError { readOne(0x47) }
    }

    @Test
    fun `a frame cut short is refused`() {
        expectProtocolError { readOne(0x00) }
        expectProtocolError { readOne(0x00, 0x05) }
        expectProtocolError { readOne(0x00, 0x05, 0x01, 0xAA) }
        expectProtocolError { readOne(0x00, 0x80) }
    }

    @Test
    fun `a frame over the size limit is refused before its payload is read`() {
        // 65537 as a varint is 81 80 04. Only the header is supplied: the reader must refuse at once.
        expectProtocolError { readOne(0x00, 0x81, 0x80, 0x04, 0x01) }
        val small = PlainFrameReader(ByteArrayInputStream(bytes(0x00, 0x05, 0x01, 1, 2, 3, 4, 5)), 4)
        expectProtocolError { small.read() }
    }

    @Test
    fun `a header number that is too long or too big is refused`() {
        expectProtocolError { readOne(0x00, 0x80, 0x80, 0x80, 0x80, 0x80, 0x01, 0x01) }
        expectProtocolError { readOne(0x00, 0xFF, 0xFF, 0xFF, 0xFF, 0x1F, 0x01) }
        expectProtocolError { readOne(0x00, 0x00, 0xFF, 0xFF, 0xFF, 0xFF, 0x0F) }
    }
}
