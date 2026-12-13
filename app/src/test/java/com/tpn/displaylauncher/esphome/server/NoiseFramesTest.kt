package com.tpn.displaylauncher.esphome.server

import com.tpn.displaylauncher.esphome.noise.NoiseResponder
import com.tpn.displaylauncher.esphome.noise.NoiseTransport
import com.tpn.displaylauncher.esphome.noise.TestNoiseInitiator
import com.tpn.displaylauncher.esphome.protocol.ProtocolException
import java.io.ByteArrayInputStream
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The frames of the Noise handshake and of the encrypted connection, apart from any socket. */
class NoiseFramesTest {
    private val psk = ByteArray(32) { (it + 1).toByte() }

    /** The client's ciphers and the server's, from a finished handshake. */
    private fun ciphers(): Pair<NoiseTransport, NoiseTransport> {
        val initiator = TestNoiseInitiator(psk, ByteArray(0), ByteArray(32) { (0x40 + it).toByte() })
        val responder = NoiseResponder(psk, ByteArray(0)) { ByteArray(32) { (0x80 + it).toByte() } }
        responder.readMessage(initiator.writeMessage())
        initiator.readMessage(responder.writeMessage())
        return initiator.split() to responder.split()
    }

    private fun transportReading(bytes: ByteArray, server: NoiseTransport) =
        NoiseFrameTransport(ByteArrayInputStream(bytes), server)

    private fun clientFrame(client: NoiseTransport, type: Int, payload: ByteArray, extra: ByteArray = ByteArray(0)): ByteArray {
        val plain = byteArrayOf((type ushr 8).toByte(), type.toByte(), (payload.size ushr 8).toByte(), payload.size.toByte()) +
            payload + extra
        return NoiseFrames.frame(client.send.encrypt(plain))
    }

    private fun assertNotValid(block: () -> Unit) {
        try {
            block()
            fail("Expected a ProtocolException")
        } catch (e: ProtocolException) {
            // Expected.
        }
    }

    @Test
    fun `a frame is the indicator, the size and the body`() {
        assertArrayEquals(byteArrayOf(1, 0, 3, 7, 8, 9), NoiseFrames.frame(byteArrayOf(7, 8, 9)))
        assertArrayEquals(byteArrayOf(1, 0, 0), NoiseFrames.frame(ByteArray(0)))
        val big = NoiseFrames.frame(ByteArray(0x0102))
        assertEquals(listOf(1, 1, 2), big.take(3).map { it.toInt() })
        assertEquals(3 + 0x0102, big.size)
    }

    @Test
    fun `a body over 65535 bytes cannot be framed`() {
        assertEquals(3 + 0xFFFF, NoiseFrames.frame(ByteArray(0xFFFF)).size)
        try {
            NoiseFrames.frame(ByteArray(0x10000))
            fail("Expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test
    fun `a reject is the status byte one and the text`() {
        assertArrayEquals(
            byteArrayOf(1, 0, 4, 1, 'a'.code.toByte(), 'b'.code.toByte(), 'c'.code.toByte()),
            NoiseFrames.reject("abc")
        )
        assertEquals("Handshake MAC failure", NoiseFrames.REJECT_MAC_FAILURE)
    }

    @Test
    fun `the server hello has the protocol, the name and the MAC as twelve lowercase digits`() {
        val hello = NoiseFrames.serverHello("dl-test", "02:AB:CD:EF:01:23")
        assertArrayEquals(
            byteArrayOf(1, 0, 22, 1) + "dl-test".toByteArray() + byteArrayOf(0) + "02abcdef0123".toByteArray() + byteArrayOf(0),
            hello
        )
    }

    @Test
    fun `a size is read from two bytes and a cut short one is refused`() {
        assertEquals(0x0102, NoiseFrames.readSize(ByteArrayInputStream(byteArrayOf(1, 2))))
        assertEquals(0xFFFF, NoiseFrames.readSize(ByteArrayInputStream(byteArrayOf(-1, -1))))
        assertNotValid { NoiseFrames.readSize(ByteArrayInputStream(byteArrayOf(1))) }
        assertNotValid { NoiseFrames.readSize(ByteArrayInputStream(ByteArray(0))) }
    }

    @Test
    fun `bytes are read whole from a stream that gives one at a time, and a short one is refused`() {
        val data = byteArrayOf(1, 2, 3, 4)
        val slow = object : InputStream() {
            private var position = 0
            override fun read(): Int = if (position < data.size) data[position++].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                val next = read()
                if (next == -1) return -1
                b[off] = next.toByte()
                return 1
            }
        }
        assertArrayEquals(data, NoiseFrames.readFully(slow, 4))
        assertNotValid { NoiseFrames.readFully(ByteArrayInputStream(byteArrayOf(1, 2)), 3) }
        assertEquals(0, NoiseFrames.readFully(ByteArrayInputStream(ByteArray(0)), 0).size)
    }

    @Test
    fun `the limits are ESPHome's for the handshake and ours for data`() {
        assertEquals(128, NoiseFrames.MAX_HANDSHAKE_BYTES)
        assertEquals(16 * 1024, NoiseFrames.MAX_READ_BODY_BYTES)
        assertEquals(0xFFFF - 4 - 16, NoiseFrames.MAX_WRITE_PAYLOAD_BYTES)
    }

    @Test
    fun `an encrypted message from the client is read, and two in a row`() {
        val (client, server) = ciphers()
        val bytes = clientFrame(client, 7, ByteArray(0)) + clientFrame(client, 11, byteArrayOf(5, 6, 7))
        val transport = transportReading(bytes, server)
        val first = transport.read()!!
        assertEquals(7, first.type)
        assertEquals(0, first.payload.size)
        val second = transport.read()!!
        assertEquals(11, second.type)
        assertArrayEquals(byteArrayOf(5, 6, 7), second.payload)
        assertNull(transport.read())
    }

    @Test
    fun `bytes after the payload inside the message are ignored, as ESPHome does`() {
        val (client, server) = ciphers()
        val frame = clientFrame(client, 9, byteArrayOf(1, 2), extra = byteArrayOf(9, 9, 9))
        val message = transportReading(frame, server).read()!!
        assertEquals(9, message.type)
        assertArrayEquals(byteArrayOf(1, 2), message.payload)
    }

    @Test
    fun `a message the server encodes decrypts on the client`() {
        val (client, server) = ciphers()
        val transport = transportReading(ByteArray(0), server)
        val out = transport.encode(10, byteArrayOf(4, 5, 6))
        assertEquals(1, out[0].toInt())
        val size = ((out[1].toInt() and 0xFF) shl 8) or (out[2].toInt() and 0xFF)
        assertEquals(out.size - 3, size)
        val plain = client.receive.decrypt(out.copyOfRange(3, out.size))
        assertArrayEquals(byteArrayOf(0, 10, 0, 3, 4, 5, 6), plain)
    }

    @Test
    fun `the largest payload fits and one more does not, and a type must fit 16 bits`() {
        val (client, server) = ciphers()
        val transport = transportReading(ByteArray(0), server)
        val largest = transport.encode(1, ByteArray(NoiseFrames.MAX_WRITE_PAYLOAD_BYTES))
        assertEquals(3 + 0xFFFF, largest.size)
        assertEquals(NoiseFrames.MAX_WRITE_PAYLOAD_BYTES + 4, client.receive.decrypt(largest.copyOfRange(3, largest.size)).size)
        var refused = 0
        try { transport.encode(1, ByteArray(NoiseFrames.MAX_WRITE_PAYLOAD_BYTES + 1)) } catch (e: IllegalArgumentException) { refused++ }
        try { transport.encode(0x10000, ByteArray(0)) } catch (e: IllegalArgumentException) { refused++ }
        try { transport.encode(-1, ByteArray(0)) } catch (e: IllegalArgumentException) { refused++ }
        assertEquals(3, refused)
    }

    @Test
    fun `a frame that does not start with the indicator is refused`() {
        val (_, server) = ciphers()
        assertNotValid { transportReading(byteArrayOf(0, 0, 0), server).read() }
        assertNotValid { transportReading(byteArrayOf(2, 0, 0), server).read() }
    }

    @Test
    fun `a frame over the limit is refused before its body is read`() {
        val (_, server) = ciphers()
        val over = NoiseFrames.MAX_READ_BODY_BYTES + 1
        assertNotValid { transportReading(byteArrayOf(1, (over ushr 8).toByte(), over.toByte()), server).read() }
        assertNotValid { transportReading(byteArrayOf(1, -1, -1), server).read() }
    }

    @Test
    fun `a frame that is cut short is refused`() {
        val (client, server) = ciphers()
        val frame = clientFrame(client, 7, ByteArray(0))
        assertNotValid { transportReading(frame.copyOf(2), server).read() }
        assertNotValid { transportReading(frame.copyOf(frame.size - 1), server).read() }
    }

    @Test
    fun `a changed or repeated message is refused`() {
        val (client, server) = ciphers()
        val frame = clientFrame(client, 7, ByteArray(0))
        val changed = frame.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertNotValid { transportReading(changed, server).read() }

        val (client2, server2) = ciphers()
        val once = clientFrame(client2, 7, ByteArray(0))
        val transport = transportReading(once + once, server2)
        assertEquals(7, transport.read()!!.type)
        assertNotValid { transport.read() }
    }

    @Test
    fun `a message shorter than its header, or shorter than its own length, is refused`() {
        val (client, server) = ciphers()
        val short = NoiseFrames.frame(client.send.encrypt(byteArrayOf(0, 7)))
        assertNotValid { transportReading(short, server).read() }

        val (client2, server2) = ciphers()
        val inconsistent = NoiseFrames.frame(client2.send.encrypt(byteArrayOf(0, 7, 0, 9, 1)))
        assertNotValid { transportReading(inconsistent, server2).read() }
    }

    @Test
    fun `an empty stream is a clean end`() {
        val (_, server) = ciphers()
        assertNull(transportReading(ByteArray(0), server).read())
        assertTrue(NoiseFrames.HEADER_BYTES == 3)
    }
}
