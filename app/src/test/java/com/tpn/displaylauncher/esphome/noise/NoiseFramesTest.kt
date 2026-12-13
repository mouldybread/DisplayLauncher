package com.tpn.displaylauncher.esphome.noise

import java.io.ByteArrayInputStream
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class NoiseFramesTest {
    private fun reader(vararg bytes: Int) = NoiseFrameReader(ByteArrayInputStream(ByteArray(bytes.size) { bytes[it].toByte() }))

    private fun kindOf(block: () -> Unit): NoiseFrameException.Kind {
        try {
            block()
        } catch (e: NoiseFrameException) {
            return e.kind
        }
        fail("Expected a NoiseFrameException")
        throw AssertionError()
    }

    @Test
    fun `a frame is the indicator, the size and the body`() {
        assertArrayEquals(byteArrayOf(1, 0, 3, 7, 8, 9), NoiseFrames.frame(byteArrayOf(7, 8, 9)))
        assertArrayEquals(byteArrayOf(1, 0, 0), NoiseFrames.frame(ByteArray(0)))
        val big = NoiseFrames.frame(ByteArray(0x0102))
        assertEquals(1, big[0].toInt())
        assertEquals(1, big[1].toInt())
        assertEquals(2, big[2].toInt())
        assertEquals(3 + 0x0102, big.size)
    }

    @Test
    fun `a body over 65535 bytes cannot be framed`() {
        try {
            NoiseFrames.frame(ByteArray(0x10000))
            fail("Expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test
    fun `a frame is read back, and two frames in a row`() {
        val r = reader(1, 0, 2, 5, 6, 1, 0, 0, 1, 0, 1, 9)
        assertArrayEquals(byteArrayOf(5, 6), r.read(128))
        assertArrayEquals(ByteArray(0), r.read(128))
        assertArrayEquals(byteArrayOf(9), r.read(128))
        assertNull(r.read(128))
    }

    @Test
    fun `a stream that ends between frames is a clean end`() {
        assertNull(reader().read(128))
    }

    @Test
    fun `a frame that does not start with the indicator is refused`() {
        assertEquals(NoiseFrameException.Kind.BAD_INDICATOR, kindOf { reader(0, 0, 0).read(128) })
        assertEquals(NoiseFrameException.Kind.BAD_INDICATOR, kindOf { reader(2, 0, 0).read(128) })
    }

    @Test
    fun `a frame larger than the limit is refused before its body is read`() {
        assertEquals(NoiseFrameException.Kind.TOO_LARGE, kindOf { reader(1, 0, 129).read(128) })
        assertArrayEquals(ByteArray(128), reader(*(intArrayOf(1, 0, 128) + IntArray(128))).read(128))
        assertEquals(NoiseFrameException.Kind.TOO_LARGE, kindOf { reader(1, 0xFF, 0xFF).read(NoiseFrames.MAX_DATA_BYTES) })
    }

    @Test
    fun `a frame that is cut short is refused`() {
        assertEquals(NoiseFrameException.Kind.CUT_SHORT, kindOf { reader(1).read(128) })
        assertEquals(NoiseFrameException.Kind.CUT_SHORT, kindOf { reader(1, 0).read(128) })
        assertEquals(NoiseFrameException.Kind.CUT_SHORT, kindOf { reader(1, 0, 3, 1, 2).read(128) })
    }

    @Test
    fun `a frame that arrives one byte at a time is read whole`() {
        val bytes = byteArrayOf(1, 0, 4, 1, 2, 3, 4)
        val slow = object : InputStream() {
            private var position = 0
            override fun read(): Int = if (position < bytes.size) bytes[position++].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                val next = read()
                if (next == -1) return -1
                b[off] = next.toByte()
                return 1
            }
        }
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), NoiseFrameReader(slow).read(128))
    }

    @Test
    fun `the data limit holds a 32 KiB message with its header and tag`() {
        assertEquals(32 * 1024 + 4 + 16, NoiseFrames.MAX_DATA_BYTES)
        assertEquals(128, NoiseFrames.MAX_HANDSHAKE_BYTES)
    }
}
