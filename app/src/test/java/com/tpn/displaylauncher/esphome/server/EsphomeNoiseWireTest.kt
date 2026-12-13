package com.tpn.displaylauncher.esphome.server

import com.tpn.displaylauncher.esphome.DeviceIdentity
import com.tpn.displaylauncher.esphome.noise.NoiseKey
import com.tpn.displaylauncher.esphome.noise.TestNoiseInitiator
import com.tpn.displaylauncher.esphome.protocol.HelloRequest
import com.tpn.displaylauncher.esphome.protocol.PlainFrames
import java.io.DataInputStream
import java.io.IOException
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What goes over the wire during a refused or odd handshake, compared byte for byte with what
 * ESPHome sends (the frames are written out here by hand, not built with the server's own code).
 */
class EsphomeNoiseWireTest {
    private val identity = DeviceIdentity(name = "dl-test", macAddress = "02:00:00:00:00:01")
    private val servers = mutableListOf<EsphomeServer>()
    private val sockets = mutableListOf<Socket>()
    private val logs = CopyOnWriteArrayList<String>()

    private val key = ByteArray(32) { (0x30 + it).toByte() }
    private val wrongKey = ByteArray(32) { (0x50 + it).toByte() }
    private val releaseLimits = EsphomeServer.Limits(allowPlaintext = false)

    @After
    fun cleanUp() {
        sockets.forEach {
            try {
                it.close()
            } catch (e: IOException) {
                // Already closed.
            }
        }
        servers.forEach { it.stop() }
    }

    private fun server(source: NoiseKeySource? = NoiseKeySource { key.copyOf() }): EsphomeServer =
        EsphomeServer.start(identity, 0, releaseLimits, null, source) { logs.add(it) }.also { servers.add(it) }

    private fun open(server: EsphomeServer): Socket =
        Socket("127.0.0.1", server.port).apply { soTimeout = 5000 }.also { sockets.add(it) }

    private fun Socket.write(bytes: ByteArray) {
        getOutputStream().write(bytes)
        getOutputStream().flush()
    }

    /** Everything the server sends until it closes the connection. */
    private fun Socket.readAll(): ByteArray = getInputStream().readBytes()

    private fun reject(text: String): ByteArray =
        byteArrayOf(1, 0, (text.length + 1).toByte(), 1) + text.toByteArray(Charsets.US_ASCII)

    // 01, size 22, protocol 01, "dl-test", 00, "020000000001", 00
    private val serverHello: ByteArray =
        byteArrayOf(1, 0, 22, 1) + "dl-test".toByteArray() + byteArrayOf(0) +
            "020000000001".toByteArray() + byteArrayOf(0)

    private val emptyHello = byteArrayOf(1, 0, 0)

    @Test
    fun `the server hello is the frame ESPHome sends`() {
        val socket = open(server())
        socket.write(emptyHello)
        val input = DataInputStream(socket.getInputStream())
        val bytes = ByteArray(serverHello.size)
        input.readFully(bytes)
        assertArrayEquals(serverHello, bytes)
    }

    @Test
    fun `a plaintext client in a release configuration gets the bad indicator reject and nothing else`() {
        val socket = open(server())
        socket.write(PlainFrames.encode(1, HelloRequest("test", 1, 10).encode()))
        assertArrayEquals(reject("Bad indicator byte"), socket.readAll())
    }

    @Test
    fun `a client that starts with any other byte gets the bad indicator reject`() {
        for (first in listOf(0x47, 0x02, 0x80, 0xFF)) {
            val socket = open(server())
            socket.write(byteArrayOf(first.toByte(), 0x45, 0x54, 0x20))
            assertArrayEquals("first byte $first", reject("Bad indicator byte"), socket.readAll())
        }
        assertTrue(logs.contains("A client was closed: it did not start with a plaintext frame"))
    }

    @Test
    fun `with no key source nothing at all is sent to a client that speaks the wrong protocol`() {
        val srv = server(source = null)
        val plain = open(srv)
        plain.write(PlainFrames.encode(1, HelloRequest("test", 1, 10).encode()))
        assertEquals(0, plain.readAll().size)

        val noise = open(srv)
        noise.write(emptyHello)
        assertEquals(0, noise.readAll().size)

        val other = open(srv)
        other.write(byteArrayOf(0x47, 0x45, 0x54))
        assertEquals(0, other.readAll().size)
    }

    @Test
    fun `a hello over 128 bytes gets the packet length reject before any hello of ours`() {
        val socket = open(server())
        socket.write(byteArrayOf(1, 0, 129.toByte()) + ByteArray(129))
        assertArrayEquals(reject("Bad handshake packet len"), socket.readAll())
    }

    @Test
    fun `a handshake frame over 128 bytes gets our hello and then the packet length reject`() {
        val socket = open(server())
        socket.write(emptyHello)
        socket.write(byteArrayOf(1, 0, 129.toByte()) + ByteArray(129))
        assertArrayEquals(serverHello + reject("Bad handshake packet len"), socket.readAll())
    }

    @Test
    fun `an empty handshake frame, a bad status byte and a bad indicator get their rejects`() {
        val cases = listOf(
            byteArrayOf(1, 0, 0) to "Empty handshake message",
            (byteArrayOf(1, 0, 49, 1) + ByteArray(48)) to "Bad handshake error byte",
            byteArrayOf(0, 0, 1, 0) to "Bad indicator byte"
        )
        for ((frame, text) in cases) {
            val socket = open(server())
            socket.write(emptyHello)
            socket.write(frame)
            assertArrayEquals(text, serverHello + reject(text), socket.readAll())
        }
    }

    @Test
    fun `a handshake message of the wrong size gets the handshake error reject`() {
        val socket = open(server())
        socket.write(emptyHello)
        socket.write(byteArrayOf(1, 0, 11, 0) + ByteArray(10))
        assertArrayEquals(serverHello + reject("Handshake error"), socket.readAll())
        assertTrue(logs.contains("A client was closed: its handshake failed (bad_message)"))
    }

    @Test
    fun `a wrong key gets the MAC failure reject and nothing else`() {
        val socket = open(server())
        socket.write(emptyHello)
        socket.write(byteArrayOf(1, 0, 49, 0) + TestNoiseInitiator(wrongKey, ByteArray(0), ByteArray(32) { (it + 1).toByte() }).writeMessage())
        assertArrayEquals(serverHello + reject("Handshake MAC failure"), socket.readAll())
        assertTrue(logs.contains("A client was closed: its handshake failed (mac_failure)"))
    }

    @Test
    fun `a handshake that arrives one byte at a time works`() {
        val socket = open(server())
        for (b in emptyHello) socket.write(byteArrayOf(b))
        val input = DataInputStream(socket.getInputStream())
        val hello = ByteArray(serverHello.size)
        input.readFully(hello)
        assertArrayEquals(serverHello, hello)

        val frame = byteArrayOf(1, 0, 49, 0) + TestNoiseInitiator(key, ByteArray(0), ByteArray(32) { (it + 1).toByte() }).writeMessage()
        for (b in frame) socket.write(byteArrayOf(b))
        val answer = ByteArray(52)
        input.readFully(answer)
        assertEquals(1, answer[0].toInt())
        assertEquals(49, answer[2].toInt())
        assertEquals(0, answer[3].toInt())
    }

    @Test
    fun `a key that is not usable closes the client with no answer`() {
        val cases = listOf<Pair<NoiseKeySource, String>>(
            NoiseKeySource { null } to "A client was closed: there is no key",
            NoiseKeySource { ByteArray(32) } to "A client was closed: the encryption key is not usable",
            NoiseKeySource { ByteArray(16) { 1 } } to "A client was closed: the encryption key is not usable"
        )
        for ((source, line) in cases) {
            val socket = open(server(source))
            socket.write(emptyHello)
            assertEquals(line, 0, socket.readAll().size)
            assertTrue(line, logs.contains(line))
        }
    }

    @Test
    fun `the log never holds the key in any form`() {
        val srv = server()
        val bad = open(srv)
        bad.write(emptyHello)
        bad.write(byteArrayOf(1, 0, 49, 0) + TestNoiseInitiator(wrongKey, ByteArray(0), ByteArray(32) { (it + 1).toByte() }).writeMessage())
        bad.readAll()
        val good = open(srv)
        good.write(emptyHello)
        good.write(byteArrayOf(1, 0, 49, 0) + TestNoiseInitiator(key, ByteArray(0), ByteArray(32) { (it + 1).toByte() }).writeMessage())
        DataInputStream(good.getInputStream()).readFully(ByteArray(serverHello.size + 52))

        val forms = listOf(
            NoiseKey.encode(key),
            NoiseKey.encode(wrongKey),
            key.joinToString("") { "%02x".format(it) },
            wrongKey.joinToString("") { "%02x".format(it) },
            key.joinToString(","),
            key.contentToString()
        )
        for (line in logs) for (form in forms) assertTrue("$line holds a key", !line.contains(form))
    }
}
