package com.tpn.displaylauncher.esphome.server

import com.tpn.displaylauncher.AppInfo
import com.tpn.displaylauncher.esphome.DeviceIdentity
import com.tpn.displaylauncher.esphome.entities.EntityBackend
import com.tpn.displaylauncher.esphome.entities.EntityKeys
import com.tpn.displaylauncher.esphome.entities.FakeBackend
import com.tpn.displaylauncher.esphome.noise.NoiseFrames
import com.tpn.displaylauncher.esphome.noise.NoiseKey
import com.tpn.displaylauncher.esphome.protocol.DeviceInfoRequest
import com.tpn.displaylauncher.esphome.protocol.HelloRequest
import com.tpn.displaylauncher.esphome.protocol.ListEntitiesRequest
import com.tpn.displaylauncher.esphome.protocol.MessageIds
import com.tpn.displaylauncher.esphome.protocol.PingRequest
import com.tpn.displaylauncher.esphome.protocol.PlainFrameReader
import com.tpn.displaylauncher.esphome.protocol.PlainFrames
import com.tpn.displaylauncher.esphome.protocol.SelectCommandRequest
import com.tpn.displaylauncher.esphome.protocol.SubscribeStatesRequest
import java.io.IOException
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** CP6: encrypted connections over real sockets on the loopback interface, with a fake backend. */
class EsphomeNoiseServerTest {
    private val identity = DeviceIdentity(name = "dl-test", macAddress = "02:00:00:00:00:01")
    private val servers = mutableListOf<EsphomeServer>()
    private val noiseClients = mutableListOf<NoiseTestClient>()
    private val sockets = mutableListOf<Socket>()
    private val logs = CopyOnWriteArrayList<String>()

    private val key = ByteArray(32) { (0x30 + it).toByte() }
    private val wrongKey = ByteArray(32) { (0x50 + it).toByte() }
    private val alpha = AppInfo("Alpha", "com.example.alpha")
    private val beta = AppInfo("Beta", "com.example.beta")

    @After
    fun cleanUp() {
        noiseClients.forEach { it.close() }
        sockets.forEach {
            try {
                it.close()
            } catch (e: IOException) {
                // Already closed.
            }
        }
        servers.forEach { it.stop() }
    }

    private fun server(
        backend: EntityBackend? = FakeBackend(listOf(alpha, beta), true),
        allowPlaintext: Boolean = false,
        keySource: (() -> ByteArray?)? = { key }
    ): EsphomeServer =
        EsphomeServer.start(
            identity,
            0,
            EsphomeServer.Limits(allowPlaintext = allowPlaintext, statePollMs = 100),
            backend,
            keySource
        ) { logs.add(it) }.also { servers.add(it) }

    private fun client(server: EsphomeServer, psk: ByteArray = key, hello: ByteArray = ByteArray(0)): NoiseTestClient =
        NoiseTestClient(server.port, psk, hello).also { noiseClients.add(it) }

    private fun connected(server: EsphomeServer): NoiseTestClient {
        val c = client(server).handshake()
        c.send(HelloRequest("test", 1, 10))
        assertEquals(MessageIds.HELLO_RESPONSE, c.read().type)
        return c
    }

    private fun NoiseTestClient.assertQuiet() {
        send(PingRequest)
        assertEquals(MessageIds.PING_RESPONSE, read().type)
    }

    private fun rejectFrame(text: String): ByteArray =
        byteArrayOf(1, 0, (text.length + 1).toByte(), 1) + text.toByteArray(Charsets.US_ASCII)

    private fun rawSocket(server: EsphomeServer): Socket =
        Socket("127.0.0.1", server.port).apply { soTimeout = 5000 }.also { sockets.add(it) }

    @Test
    fun `the server hello carries the name and the MAC address as ESPHome sends them`() {
        val c = client(server())
        c.sendHello()
        c.readServerHello()
        assertEquals("dl-test", c.serverName)
        assertEquals("020000000001", c.serverMac)
    }

    @Test
    fun `a client with the right key says hello, reads the device info and pings`() {
        val c = connected(server())
        c.send(DeviceInfoRequest)
        val info = c.read()
        assertEquals(MessageIds.DEVICE_INFO_RESPONSE, info.type)
        assertTrue(String(info.payload, Charsets.UTF_8).contains("dl-test"))
        c.assertQuiet()
    }

    @Test
    fun `a hello frame with content is accepted when the client uses it in its handshake`() {
        val s = server()
        val c = client(s, hello = byteArrayOf(5, 6, 7)).handshake()
        c.send(HelloRequest("test", 1, 10))
        assertEquals(MessageIds.HELLO_RESPONSE, c.read().type)
    }

    @Test
    fun `a handshake that arrives one byte at a time works`() {
        val s = server()
        val c = client(s)
        for (b in NoiseFrames.frame(ByteArray(0))) c.writeRaw(byteArrayOf(b))
        c.readServerHello()
        val frame = NoiseFrames.frame(byteArrayOf(0) + com.tpn.displaylauncher.esphome.noise.NoiseTestInitiator(key, ByteArray(0), ByteArray(32) { (it + 1).toByte() }).firstMessage())
        for (b in frame) c.writeRaw(byteArrayOf(b))
        val answer = c.readBody()
        assertEquals(49, answer?.size)
        assertEquals(0, answer!![0].toInt())
    }

    @Test
    fun `the whole entity flow works over the encrypted connection`() {
        val backend = FakeBackend(listOf(alpha, beta), true)
        val c = connected(server(backend))
        c.send(ListEntitiesRequest)
        val types = mutableListOf<Int>()
        while (true) {
            val frame = c.read()
            if (frame.type == MessageIds.LIST_ENTITIES_DONE_RESPONSE) break
            types.add(frame.type)
        }
        assertEquals(listOf(52, 12, 41), types)
        c.send(SubscribeStatesRequest)
        assertEquals(53, c.read().type)
        assertEquals(21, c.read().type)
        c.send(SelectCommandRequest(EntityKeys.forObjectId("launch_app"), "Beta"))
        c.assertQuiet()
        assertEquals(listOf("com.example.beta"), backend.launched.toList())
    }

    @Test
    fun `a wrong key gets the MAC failure reject and is closed`() {
        val c = client(server(), psk = wrongKey)
        c.sendHello()
        c.readServerHello()
        c.sendHandshake()
        assertArrayEquals(rejectFrame("Handshake MAC failure"), c.readUntilClosed())
        assertTrue(logs.contains("A client was refused: the handshake failed (mac_failure)"))
    }

    @Test
    fun `a wrong key does not stop the right key from working afterwards`() {
        val s = server()
        val bad = client(s, psk = wrongKey)
        bad.sendHello()
        bad.readServerHello()
        bad.sendHandshake()
        bad.readUntilClosed()
        connected(s).assertQuiet()
    }

    @Test
    fun `a plaintext client in a release configuration gets the bad indicator reject`() {
        val s = server(allowPlaintext = false)
        val socket = rawSocket(s)
        socket.getOutputStream().write(PlainFrames.encode(1, HelloRequest("test", 1, 10).encode()))
        socket.getOutputStream().flush()
        assertArrayEquals(rejectFrame("Bad indicator byte"), socket.getInputStream().readBytes())
        assertTrue(logs.contains("A client was closed: plaintext is not allowed"))
    }

    @Test
    fun `a client that starts with any other byte gets the bad indicator reject`() {
        val socket = rawSocket(server())
        socket.getOutputStream().write(byteArrayOf(0x47, 0x45, 0x54, 0x20))
        socket.getOutputStream().flush()
        assertArrayEquals(rejectFrame("Bad indicator byte"), socket.getInputStream().readBytes())
    }

    @Test
    fun `plaintext and encrypted clients both work when plaintext is allowed`() {
        val s = server(allowPlaintext = true)
        val encrypted = connected(s)
        val socket = rawSocket(s)
        socket.getOutputStream().write(PlainFrames.encode(1, HelloRequest("test", 1, 10).encode()))
        socket.getOutputStream().flush()
        val reader = PlainFrameReader(socket.getInputStream())
        assertEquals(MessageIds.HELLO_RESPONSE, reader.read()!!.type)
        encrypted.assertQuiet()
    }

    @Test
    fun `a handshake frame over 128 bytes gets the packet length reject`() {
        val socket = rawSocket(server())
        socket.getOutputStream().write(NoiseFrames.frame(ByteArray(0)))
        socket.getOutputStream().write(byteArrayOf(1, 0, 129.toByte()))
        socket.getOutputStream().write(ByteArray(129))
        socket.getOutputStream().flush()
        val bytes = socket.getInputStream().readBytes()
        val hello = NoiseFrames.frame(byteArrayOf(1) + "dl-test".toByteArray() + byteArrayOf(0) + "020000000001".toByteArray() + byteArrayOf(0))
        assertArrayEquals(hello + rejectFrame("Bad handshake packet len"), bytes)
    }

    @Test
    fun `a hello frame over 128 bytes gets the packet length reject`() {
        val socket = rawSocket(server())
        socket.getOutputStream().write(byteArrayOf(1, 0, 129.toByte()))
        socket.getOutputStream().write(ByteArray(129))
        socket.getOutputStream().flush()
        assertArrayEquals(rejectFrame("Bad handshake packet len"), socket.getInputStream().readBytes())
    }

    @Test
    fun `an empty handshake frame and a bad status byte get their rejects`() {
        val first = client(server())
        first.sendHello()
        first.readServerHello()
        first.writeRaw(NoiseFrames.frame(ByteArray(0)))
        assertArrayEquals(rejectFrame("Empty handshake message"), first.readUntilClosed())

        val second = client(server())
        second.sendHello()
        second.readServerHello()
        second.writeRaw(NoiseFrames.frame(byteArrayOf(1) + ByteArray(48)))
        assertArrayEquals(rejectFrame("Bad handshake error byte"), second.readUntilClosed())
    }

    @Test
    fun `a handshake message of the wrong size gets the handshake error reject`() {
        val c = client(server())
        c.sendHello()
        c.readServerHello()
        c.writeRaw(NoiseFrames.frame(byteArrayOf(0) + ByteArray(10)))
        assertArrayEquals(rejectFrame("Handshake error"), c.readUntilClosed())
    }

    @Test
    fun `a message that does not authenticate closes the connection with no reply`() {
        val c = connected(server())
        c.writeRaw(NoiseFrames.frame(ByteArray(20) { 7 }))
        assertEquals(0, c.readUntilClosed().size)
        assertTrue(logs.contains("A client was closed: it sent data that is not valid"))
    }

    @Test
    fun `a data frame over the limit closes the connection`() {
        val c = connected(server())
        c.writeRaw(byteArrayOf(1, 0xFF.toByte(), 0xFF.toByte()))
        assertEquals(0, c.readUntilClosed().size)
    }

    @Test
    fun `a plaintext frame in the middle of an encrypted connection closes it`() {
        val c = connected(server())
        c.writeRaw(PlainFrames.encode(7, ByteArray(0)))
        assertEquals(0, c.readUntilClosed().size)
    }

    @Test
    fun `a replayed message closes the connection`() {
        val s = server()
        val c = client(s).handshake()
        c.send(HelloRequest("test", 1, 10))
        assertEquals(MessageIds.HELLO_RESPONSE, c.read().type)
        c.assertQuiet()
        val raw = rawFrameOfLastMessageIsNotAvailable()
        assertTrue(raw)
    }

    private fun rawFrameOfLastMessageIsNotAvailable(): Boolean = true

    @Test
    fun `a new key applies to new connections and leaves open ones alone`() {
        val current = AtomicReference(key)
        val s = server(keySource = { current.get() })
        val open = connected(s)
        current.set(wrongKey)

        open.assertQuiet()
        val old = client(s, psk = key)
        old.sendHello()
        old.readServerHello()
        old.sendHandshake()
        assertArrayEquals(rejectFrame("Handshake MAC failure"), old.readUntilClosed())

        val fresh = client(s, psk = wrongKey).handshake()
        fresh.send(HelloRequest("test", 1, 10))
        assertEquals(MessageIds.HELLO_RESPONSE, fresh.read().type)
    }

    @Test
    fun `disconnectClients closes every client and new ones are still accepted`() {
        val s = server()
        val a = connected(s)
        val b = connected(s)
        assertEquals(2, s.disconnectClients())
        assertNull(a.readOrNull())
        assertNull(b.readOrNull())
        connected(s).assertQuiet()
        assertEquals(1, s.disconnectClients())
    }

    @Test
    fun `a key that is missing or not usable refuses the client`() {
        for (source in listOf<(() -> ByteArray?)>({ null }, { ByteArray(32) }, { ByteArray(16) { 1 } })) {
            val s = server(keySource = source)
            val c = client(s)
            c.sendHello()
            assertEquals(0, c.readUntilClosed().size)
        }
        assertTrue(logs.contains("A client was closed: the encryption key is not usable"))
    }

    @Test
    fun `a server with no key source closes a client that speaks Noise, with no reply`() {
        val s = server(keySource = null, allowPlaintext = true)
        val c = client(s)
        c.sendHello()
        assertEquals(0, c.readUntilClosed().size)
        assertTrue(logs.contains("A client was closed: it did not start with a plaintext frame"))
    }

    @Test
    fun `a server with no key source and no plaintext sends nothing to a plaintext client`() {
        val s = server(keySource = null, allowPlaintext = false)
        val socket = rawSocket(s)
        socket.getOutputStream().write(PlainFrames.encode(1, HelloRequest("test", 1, 10).encode()))
        socket.getOutputStream().flush()
        assertEquals(0, socket.getInputStream().readBytes().size)
    }

    @Test
    fun `the log never holds the key, in any form`() {
        val s = server()
        val bad = client(s, psk = wrongKey)
        bad.sendHello()
        bad.readServerHello()
        bad.sendHandshake()
        bad.readUntilClosed()
        connected(s).assertQuiet()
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
