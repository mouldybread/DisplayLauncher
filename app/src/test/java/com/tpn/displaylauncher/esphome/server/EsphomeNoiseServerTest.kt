package com.tpn.displaylauncher.esphome.server

import com.tpn.displaylauncher.AppInfo
import com.tpn.displaylauncher.esphome.DeviceIdentity
import com.tpn.displaylauncher.esphome.entities.EntityBackend
import com.tpn.displaylauncher.esphome.entities.EntityKeys
import com.tpn.displaylauncher.esphome.entities.FakeBackend
import com.tpn.displaylauncher.esphome.entities.ServiceKeys
import com.tpn.displaylauncher.esphome.noise.NoiseKey
import com.tpn.displaylauncher.esphome.noise.NoiseTransport
import com.tpn.displaylauncher.esphome.noise.TestNoiseInitiator
import com.tpn.displaylauncher.esphome.protocol.DeviceInfoRequest
import com.tpn.displaylauncher.esphome.protocol.ExecuteServiceArgument
import com.tpn.displaylauncher.esphome.protocol.ExecuteServiceRequest
import com.tpn.displaylauncher.esphome.protocol.Frame
import com.tpn.displaylauncher.esphome.protocol.HelloRequest
import com.tpn.displaylauncher.esphome.protocol.ListEntitiesRequest
import com.tpn.displaylauncher.esphome.protocol.Message
import com.tpn.displaylauncher.esphome.protocol.MessageIds
import com.tpn.displaylauncher.esphome.protocol.PingRequest
import com.tpn.displaylauncher.esphome.protocol.PlainFrameReader
import com.tpn.displaylauncher.esphome.protocol.PlainFrames
import com.tpn.displaylauncher.esphome.protocol.SelectCommandRequest
import com.tpn.displaylauncher.esphome.protocol.SubscribeStatesRequest
import java.io.DataInputStream
import java.io.IOException
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Encrypted connections over real sockets on the loopback interface, with a fake backend. The
 * client is [TestNoiseInitiator], which the reference vectors check (NoiseInitiatorTest).
 */
class EsphomeNoiseServerTest {
    private val identity = DeviceIdentity(name = "dl-test", macAddress = "02:00:00:00:00:01")
    private val servers = mutableListOf<EsphomeServer>()
    private val sockets = mutableListOf<Socket>()
    private val logs = CopyOnWriteArrayList<String>()

    private val key = ByteArray(32) { (it + 1).toByte() }
    private val otherKey = ByteArray(32) { (it + 2).toByte() }
    private val alpha = AppInfo("Alpha", "com.example.alpha")
    private val beta = AppInfo("Beta", "com.example.beta")

    private val releaseLimits = EsphomeServer.Limits(statePollMs = 50, appCheckMs = 50, closeIntervalMs = 100, allowPlaintext = false)
    private val debugLimits = releaseLimits.copy(allowPlaintext = true)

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

    private fun server(
        backend: EntityBackend? = null,
        limits: EsphomeServer.Limits = releaseLimits,
        source: NoiseKeySource? = NoiseKeySource { key.copyOf() }
    ): EsphomeServer =
        EsphomeServer.start(identity, 0, limits, backend, source) { logs.add(it) }.also { servers.add(it) }

    private fun open(server: EsphomeServer): Socket =
        Socket("127.0.0.1", server.port).apply { soTimeout = 5000 }.also { sockets.add(it) }

    /** One frame body, or null when the server closed the connection. */
    private fun readFrame(input: DataInputStream): ByteArray? {
        try {
            val first = input.read()
            if (first == -1) return null
            assertEquals(1, first)
            val size = (input.read() shl 8) or input.read()
            return ByteArray(size).also { input.readFully(it) }
        } catch (e: SocketException) {
            return null
        }
    }

    private fun rejectText(body: ByteArray?): String {
        assertTrue("No reject frame", body != null && body.isNotEmpty())
        assertEquals(1, body!![0].toInt())
        return String(body, 1, body.size - 1, Charsets.US_ASCII)
    }

    private inner class EncryptedClient(
        server: EsphomeServer,
        private val psk: ByteArray = key,
        private val hello: ByteArray = ByteArray(0)
    ) {
        val socket: Socket = open(server)
        private val input = DataInputStream(socket.getInputStream())
        private val output = socket.getOutputStream()
        lateinit var transport: NoiseTransport
        var serverName = ""
        var serverMac = ""

        /** Null when the handshake worked; otherwise the text of the reject frame. */
        fun handshake(): String? {
            output.write(NoiseFrames.frame(hello))
            output.flush()
            val serverHello = readFrame(input) ?: throw AssertionError("Closed before the server hello")
            assertEquals(1, serverHello[0].toInt())
            val parts = String(serverHello, 1, serverHello.size - 1, Charsets.US_ASCII).split('\u0000')
            serverName = parts[0]
            serverMac = parts[1]
            val initiator = TestNoiseInitiator(psk, hello, ByteArray(32) { (0x40 + it).toByte() })
            output.write(NoiseFrames.frame(byteArrayOf(0) + initiator.writeMessage()))
            output.flush()
            val answer = readFrame(input) ?: throw AssertionError("Closed before the answer")
            if (answer[0].toInt() != 0) return rejectText(answer)
            initiator.readMessage(answer.copyOfRange(1, answer.size))
            transport = initiator.split()
            return null
        }

        /** The handshake, then a hello that is answered. */
        fun connect(): EncryptedClient {
            assertNull(handshake())
            send(HelloRequest("test", 1, 10))
            assertEquals(MessageIds.HELLO_RESPONSE, read().type)
            return this
        }

        fun encryptedFrame(type: Int, payload: ByteArray): ByteArray {
            val plain = byteArrayOf((type ushr 8).toByte(), type.toByte(), (payload.size ushr 8).toByte(), payload.size.toByte()) + payload
            return NoiseFrames.frame(transport.send.encrypt(plain))
        }

        fun send(message: Message) = sendRaw(encryptedFrame(message.type, message.encode()))

        fun sendRaw(bytes: ByteArray) {
            output.write(bytes)
            output.flush()
        }

        fun readOrNull(): Frame? {
            val body = readFrame(input) ?: return null
            val plain = transport.receive.decrypt(body)
            val length = ((plain[2].toInt() and 0xFF) shl 8) or (plain[3].toInt() and 0xFF)
            return Frame(((plain[0].toInt() and 0xFF) shl 8) or (plain[1].toInt() and 0xFF), plain.copyOfRange(4, 4 + length))
        }

        fun read(): Frame = readOrNull() ?: throw AssertionError("The server closed the connection")

        fun readUntilDone(): List<Frame> {
            val frames = mutableListOf<Frame>()
            while (true) {
                val frame = read()
                if (frame.type == MessageIds.LIST_ENTITIES_DONE_RESPONSE) return frames
                frames.add(frame)
            }
        }

        fun assertQuiet() {
            send(PingRequest)
            assertEquals(MessageIds.PING_RESPONSE, read().type)
        }

        /** The server ended the connection and sent nothing more. */
        fun assertClosed() {
            assertNull(readFrame(input))
        }
    }

    private fun plainHello(socket: Socket) {
        socket.getOutputStream().write(PlainFrames.encode(MessageIds.HELLO_REQUEST, HelloRequest("test", 1, 10).encode()))
        socket.getOutputStream().flush()
    }

    @Test
    fun `an encrypted client lists and reads every entity, launches an app and calls the service`() {
        val backend = FakeBackend(listOf(alpha, beta), true)
        val client = EncryptedClient(server(backend))
        assertNull(client.handshake())
        assertEquals("dl-test", client.serverName)
        assertEquals("020000000001", client.serverMac)

        client.send(HelloRequest("test", 1, 10))
        assertEquals(MessageIds.HELLO_RESPONSE, client.read().type)
        client.send(DeviceInfoRequest)
        assertEquals(MessageIds.DEVICE_INFO_RESPONSE, client.read().type)

        client.send(ListEntitiesRequest)
        assertEquals(listOf(52, 12, 41), client.readUntilDone().map { it.type })
        client.send(SubscribeStatesRequest)
        assertEquals(53, client.read().type)
        assertEquals(21, client.read().type)

        client.send(SelectCommandRequest(EntityKeys.forObjectId("launch_app"), "Beta"))
        client.assertQuiet()
        client.send(
            ExecuteServiceRequest(
                ServiceKeys.forName("launch_app"),
                listOf(ExecuteServiceArgument(stringValue = "com.example.alpha"))
            )
        )
        client.assertQuiet()
        assertEquals(listOf("com.example.beta", "com.example.alpha"), backend.launched.toList())
    }

    @Test
    fun `a state change is pushed and a changed app list closes the encrypted client`() {
        val backend = FakeBackend(listOf(alpha), true)
        val client = EncryptedClient(server(backend)).connect()
        client.send(ListEntitiesRequest)
        client.readUntilDone()
        client.send(SubscribeStatesRequest)
        client.read()
        client.read()

        backend.remoteInstall = false
        assertEquals(21, client.read().type)

        backend.appList = listOf(alpha, beta)
        var type = -1
        while (type != MessageIds.DISCONNECT_REQUEST) type = client.read().type
    }

    @Test
    fun `a wrong key gets ESPHome's text for it and the connection ends`() {
        val client = EncryptedClient(server(FakeBackend(listOf(alpha), true)), psk = otherKey)
        assertEquals("Handshake MAC failure", client.handshake())
        client.assertClosed()
        assertTrue(logs.contains("A client was closed: its handshake failed (mac_failure)"))
    }

    @Test
    fun `neither the log nor the reject holds the key`() {
        val client = EncryptedClient(server(), psk = otherKey)
        client.handshake()
        client.assertClosed()
        val secrets = listOf(
            NoiseKey.encode(key),
            NoiseKey.encode(otherKey),
            key.joinToString("") { "%02x".format(it) },
            otherKey.joinToString("") { "%02x".format(it) }
        )
        assertTrue(logs.none { line -> secrets.any { line.contains(it) } })
    }

    @Test
    fun `a plaintext client in a release configuration gets the reject for a bad indicator and is closed`() {
        val socket = open(server())
        plainHello(socket)
        val reply = ByteArray(22)
        DataInputStream(socket.getInputStream()).readFully(reply)
        assertArrayEquals(byteArrayOf(0x01, 0x00, 0x13, 0x01) + "Bad indicator byte".toByteArray(), reply)
        assertEquals(-1, socket.getInputStream().read())
        assertTrue(logs.contains("A client was closed: plaintext is not allowed"))
    }

    @Test
    fun `a debug configuration serves plaintext and encrypted clients at once`() {
        val srv = server(FakeBackend(listOf(alpha), true), debugLimits)
        val plain = open(srv)
        plainHello(plain)
        val reader = PlainFrameReader(plain.getInputStream())
        assertEquals(MessageIds.HELLO_RESPONSE, reader.read()!!.type)

        val encrypted = EncryptedClient(srv).connect()
        encrypted.assertQuiet()
    }

    @Test
    fun `a server with no key source closes an encrypted client without an answer`() {
        val socket = open(server(source = null, limits = debugLimits))
        socket.getOutputStream().write(NoiseFrames.frame(ByteArray(0)))
        assertNull(readFrame(DataInputStream(socket.getInputStream())))
        assertTrue(logs.contains("A client was closed: it did not start with a plaintext frame"))
    }

    @Test
    fun `a key source with no key closes the client without an answer`() {
        val socket = open(server(source = NoiseKeySource { null }))
        socket.getOutputStream().write(NoiseFrames.frame(ByteArray(0)))
        assertNull(readFrame(DataInputStream(socket.getInputStream())))
        assertTrue(logs.contains("A client was closed: there is no key"))
    }

    @Test
    fun `the key handed to the handshake is wiped after it is used`() {
        val handed = CopyOnWriteArrayList<ByteArray>()
        val srv = server(source = NoiseKeySource { key.copyOf().also { handed.add(it) } })
        EncryptedClient(srv).connect()
        assertEquals(1, handed.size)
        assertTrue(handed[0].all { it == 0.toByte() })
    }

    @Test
    fun `a hello of any size up to the limit is part of the handshake`() {
        val srv = server()
        assertNull(EncryptedClient(srv, hello = byteArrayOf(1, 2, 3)).handshake())
        assertNull(EncryptedClient(srv, hello = ByteArray(128) { 1 }).handshake())
    }

    private fun rejectAfterHello(srv: EsphomeServer, frame: ByteArray): String {
        val socket = open(srv)
        val input = DataInputStream(socket.getInputStream())
        socket.getOutputStream().write(NoiseFrames.frame(ByteArray(0)))
        assertEquals(1, readFrame(input)!![0].toInt())
        socket.getOutputStream().write(frame)
        socket.getOutputStream().flush()
        val text = rejectText(readFrame(input))
        assertNull(readFrame(input))
        return text
    }

    @Test
    fun `a malformed handshake message gets the text ESPHome gives`() {
        val srv = server()
        assertEquals("Empty handshake message", rejectAfterHello(srv, byteArrayOf(1, 0, 0)))
        assertEquals("Bad handshake error byte", rejectAfterHello(srv, byteArrayOf(1, 0, 1, 5)))
        assertEquals("Bad handshake packet len", rejectAfterHello(srv, byteArrayOf(1, 0, 0x81.toByte())))
        assertEquals("Bad indicator byte", rejectAfterHello(srv, byteArrayOf(0, 0, 0)))
        assertEquals("Handshake error", rejectAfterHello(srv, byteArrayOf(1, 0, 1, 0)))
        assertEquals("Handshake error", rejectAfterHello(srv, NoiseFrames.frame(byteArrayOf(0) + ByteArray(47))))
        assertEquals("Handshake MAC failure", rejectAfterHello(srv, NoiseFrames.frame(byteArrayOf(0) + ByteArray(48))))
    }

    @Test
    fun `a hello that is too large is refused before the server hello`() {
        val socket = open(server())
        val input = DataInputStream(socket.getInputStream())
        socket.getOutputStream().write(byteArrayOf(1, 0, 0x81.toByte()))
        socket.getOutputStream().flush()
        assertEquals("Bad handshake packet len", rejectText(readFrame(input)))
        assertNull(readFrame(input))
    }

    @Test
    fun `a client that stops during the handshake is closed after the timeout`() {
        val srv = server(limits = releaseLimits.copy(handshakeTimeoutMs = 300))
        val socket = open(srv)
        val input = DataInputStream(socket.getInputStream())
        socket.getOutputStream().write(NoiseFrames.frame(ByteArray(0)))
        assertEquals(1, readFrame(input)!![0].toInt())
        assertNull(readFrame(input))
        assertTrue(logs.contains("A client was closed: it was silent for too long"))
    }

    @Test
    fun `a changed encrypted frame closes the connection`() {
        val client = EncryptedClient(server(FakeBackend(listOf(alpha), true))).connect()
        val frame = client.encryptedFrame(MessageIds.PING_REQUEST, ByteArray(0))
        frame[frame.size - 1] = (frame[frame.size - 1].toInt() xor 1).toByte()
        client.sendRaw(frame)
        client.assertClosed()
    }

    @Test
    fun `a repeated encrypted frame closes the connection`() {
        val client = EncryptedClient(server(FakeBackend(listOf(alpha), true))).connect()
        val frame = client.encryptedFrame(MessageIds.PING_REQUEST, ByteArray(0))
        client.sendRaw(frame)
        assertEquals(MessageIds.PING_RESPONSE, client.read().type)
        client.sendRaw(frame)
        client.assertClosed()
    }

    @Test
    fun `an oversized, short or inconsistent encrypted frame closes the connection`() {
        val srv = server(FakeBackend(listOf(alpha), true))
        EncryptedClient(srv).connect().also {
            it.sendRaw(byteArrayOf(1, 0xFF.toByte(), 0xFF.toByte()))
            it.assertClosed()
        }
        EncryptedClient(srv).connect().also {
            it.sendRaw(NoiseFrames.frame(it.transport.send.encrypt(byteArrayOf(0, 7))))
            it.assertClosed()
        }
        EncryptedClient(srv).connect().also {
            it.sendRaw(NoiseFrames.frame(it.transport.send.encrypt(byteArrayOf(0, 7, 0, 9))))
            it.assertClosed()
        }
        EncryptedClient(srv).connect().also {
            it.sendRaw(byteArrayOf(0, 0, 0))
            it.assertClosed()
        }
    }

    @Test
    fun `disconnectClients closes plaintext and encrypted clients and the server keeps listening`() {
        val srv = server(FakeBackend(listOf(alpha), true), debugLimits)
        val plain = open(srv)
        plainHello(plain)
        assertEquals(MessageIds.HELLO_RESPONSE, PlainFrameReader(plain.getInputStream()).read()!!.type)
        val encrypted = EncryptedClient(srv).connect()

        assertEquals(2, srv.disconnectClients())
        encrypted.assertClosed()
        val ended = try {
            plain.getInputStream().read()
        } catch (e: SocketException) {
            -1
        }
        assertEquals(-1, ended)

        val deadline = System.nanoTime() + 3_000_000_000L
        while (srv.disconnectClients() != 0 && System.nanoTime() < deadline) Thread.sleep(20)
        assertEquals(0, srv.disconnectClients())
        EncryptedClient(srv).connect().assertQuiet()
    }

    @Test
    fun `a replaced key applies to the next handshake and closes the clients that had the old one`() {
        var current = key
        val srv = server(source = NoiseKeySource { current.copyOf() })
        val old = EncryptedClient(srv, psk = key).connect()

        current = otherKey
        assertEquals(1, srv.disconnectClients())
        old.assertClosed()

        assertEquals("Handshake MAC failure", EncryptedClient(srv, psk = key).handshake())
        EncryptedClient(srv, psk = otherKey).connect().assertQuiet()
    }
}
