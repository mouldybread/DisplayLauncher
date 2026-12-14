package com.tpn.displaylauncher.esphome.server

import com.tpn.displaylauncher.esphome.DeviceIdentity
import com.tpn.displaylauncher.esphome.protocol.ApiVersion
import com.tpn.displaylauncher.esphome.protocol.DeviceCapabilitiesRequest
import com.tpn.displaylauncher.esphome.protocol.DeviceInfoRequest
import com.tpn.displaylauncher.esphome.protocol.DisconnectRequest
import com.tpn.displaylauncher.esphome.protocol.DisconnectResponse
import com.tpn.displaylauncher.esphome.protocol.Frame
import com.tpn.displaylauncher.esphome.protocol.HelloRequest
import com.tpn.displaylauncher.esphome.protocol.ListEntitiesRequest
import com.tpn.displaylauncher.esphome.protocol.Message
import com.tpn.displaylauncher.esphome.protocol.MessageIds
import com.tpn.displaylauncher.esphome.protocol.PingRequest
import com.tpn.displaylauncher.esphome.protocol.PlainFrameReader
import com.tpn.displaylauncher.esphome.protocol.PlainFrames
import com.tpn.displaylauncher.esphome.protocol.ProtoReader
import com.tpn.displaylauncher.esphome.protocol.SubscribeStatesRequest
import com.tpn.displaylauncher.esphome.protocol.Wire
import java.io.IOException
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The server, over real sockets on the loopback interface. */
class EsphomeServerTest {
    private val identity = DeviceIdentity(name = "dl-test", macAddress = "02:00:00:00:00:01")
    private val servers = mutableListOf<EsphomeServer>()
    private val clients = mutableListOf<Client>()
    private val logs = CopyOnWriteArrayList<String>()

    @After
    fun cleanUp() {
        clients.forEach { it.close() }
        servers.forEach { it.stop() }
    }

    private fun server(limits: EsphomeServer.Limits = EsphomeServer.Limits()): EsphomeServer =
        EsphomeServer.start(identity, 0, limits) { logs.add(it) }.also { servers.add(it) }

    private inner class Client(port: Int) {
        val socket: Socket = Socket("127.0.0.1", port).apply { soTimeout = 5000 }
        private val reader = PlainFrameReader(socket.getInputStream())

        init {
            clients.add(this)
        }

        fun send(message: Message) = sendRaw(PlainFrames.encode(message.type, message.encode()))

        fun sendRaw(bytes: ByteArray) {
            socket.getOutputStream().write(bytes)
            socket.getOutputStream().flush()
        }

        /** The next frame, or null when the server closed the connection. A timeout is a failure. */
        fun read(): Frame? = try {
            reader.read()
        } catch (e: java.net.SocketException) {
            null
        }

        fun close() {
            try {
                socket.close()
            } catch (e: IOException) {
                // Already closed.
            }
        }
    }

    private fun fieldsOf(payload: ByteArray): Map<Int, Any> {
        val reader = ProtoReader(payload)
        val found = mutableMapOf<Int, Any>()
        while (reader.nextField()) {
            found[reader.fieldNumber] = when (reader.wireType) {
                Wire.VARINT -> reader.uint32()
                Wire.LENGTH -> reader.string(1024)
                else -> {
                    reader.skip()
                    "skipped"
                }
            }
        }
        return found
    }

    private fun connectAndHello(server: EsphomeServer): Client {
        val client = Client(server.port)
        client.send(HelloRequest("test", 1, 10))
        assertEquals(MessageIds.HELLO_RESPONSE, client.read()!!.type)
        return client
    }

    private fun assertPingAnswered(client: Client) {
        client.send(PingRequest)
        assertEquals(MessageIds.PING_RESPONSE, client.read()!!.type)
    }

    @Test
    fun `a hello is answered with the name, the pinned API version and the release`() {
        val server = server()
        val client = Client(server.port)
        client.send(HelloRequest("Home Assistant", 1, 10))
        val frame = client.read()!!
        assertEquals(MessageIds.HELLO_RESPONSE, frame.type)
        assertEquals(
            mapOf<Int, Any>(1 to ApiVersion.MAJOR, 2 to ApiVersion.MINOR, 3 to "2026.11.3", 4 to "dl-test"),
            fieldsOf(frame.payload)
        )
        assertEquals(19, ApiVersion.MINOR)
    }

    @Test
    fun `device info carries the identity`() {
        val client = connectAndHello(server())
        client.send(DeviceInfoRequest)
        val frame = client.read()!!
        assertEquals(MessageIds.DEVICE_INFO_RESPONSE, frame.type)
        val fields = fieldsOf(frame.payload)
        assertEquals("dl-test", fields[2])
        assertEquals("02:00:00:00:00:01", fields[3])
        assertEquals("2026.11.3", fields[4])
        assertEquals("Android app", fields[6])
        assertEquals("Display Launcher", fields[12])
        assertEquals("Display Launcher", fields[13])
        assertFalse(fields.containsKey(19))
    }

    @Test
    fun `the capabilities request is answered with no feature`() {
        val client = connectAndHello(server())
        client.send(DeviceCapabilitiesRequest)
        val frame = client.read()!!
        assertEquals(MessageIds.DEVICE_CAPABILITIES_RESPONSE, frame.type)
        assertEquals(0, frame.payload.size)
    }

    @Test
    fun `a ping is answered`() {
        assertPingAnswered(connectAndHello(server()))
    }

    @Test
    fun `the entity list is empty, and a state subscription needs no answer`() {
        val client = connectAndHello(server())
        client.send(ListEntitiesRequest)
        val frame = client.read()!!
        assertEquals(MessageIds.LIST_ENTITIES_DONE_RESPONSE, frame.type)
        assertEquals(0, frame.payload.size)
        client.send(SubscribeStatesRequest)
        assertPingAnswered(client)
    }

    @Test
    fun `a message with an id the server does not know is ignored`() {
        val client = connectAndHello(server())
        client.sendRaw(PlainFrames.encode(999, byteArrayOf(1, 2, 3)))
        client.sendRaw(PlainFrames.encode(34, ByteArray(0)))
        assertPingAnswered(client)
    }

    @Test
    fun `a disconnect request is answered and then the connection closes`() {
        val client = connectAndHello(server())
        client.send(DisconnectRequest())
        assertEquals(MessageIds.DISCONNECT_RESPONSE, client.read()!!.type)
        assertNull(client.read())
    }

    @Test
    fun `a disconnect response from the client closes the connection`() {
        val client = connectAndHello(server())
        client.send(DisconnectResponse)
        assertNull(client.read())
    }

    @Test
    fun `a client that does not start with a hello is closed without an answer`() {
        val client = Client(server().port)
        client.send(PingRequest)
        assertNull(client.read())
    }

    @Test
    fun `bytes that are not a plaintext frame are closed without an answer`() {
        val garbage = Client(server().port)
        garbage.sendRaw(byteArrayOf(0x47, 0x45, 0x54, 0x20))
        assertNull(garbage.read())

        val encrypted = Client(server().port)
        encrypted.sendRaw(byteArrayOf(0x01, 0x00, 0x00))
        assertNull(encrypted.read())
    }

    @Test
    fun `plaintext is refused when it is not allowed`() {
        val client = Client(server(EsphomeServer.Limits(allowPlaintext = false)).port)
        client.send(HelloRequest("test", 1, 10))
        assertNull(client.read())
    }

    @Test
    fun `a frame over the size limit is closed from its header`() {
        val client = Client(server().port)
        client.sendRaw(byteArrayOf(0x00, 0x81.toByte(), 0x80.toByte(), 0x04, 0x01))
        assertNull(client.read())
    }

    @Test
    fun `a second hello closes the connection`() {
        val client = connectAndHello(server())
        client.send(HelloRequest("test", 1, 10))
        assertNull(client.read())
    }

    @Test
    fun `a known message with a bad payload closes the connection`() {
        val client = connectAndHello(server())
        client.sendRaw(PlainFrames.encode(MessageIds.DEVICE_INFO_REQUEST, byteArrayOf(0x08)))
        assertNull(client.read())
    }

    @Test
    fun `a client that never says hello is closed after the handshake time`() {
        val client = Client(server(EsphomeServer.Limits(handshakeTimeoutMs = 200)).port)
        assertNull(client.read())
    }

    @Test
    fun `a client that goes silent after the hello is closed after the idle time`() {
        val client = connectAndHello(server(EsphomeServer.Limits(idleTimeoutMs = 300)))
        assertNull(client.read())
    }

    @Test
    fun `a client over the limit is refused and a free slot is used again`() {
        val server = server(EsphomeServer.Limits(maxClients = 2))
        val a = connectAndHello(server)
        val b = connectAndHello(server)
        val c = Client(server.port)
        assertNull(c.read())
        assertPingAnswered(a)
        assertPingAnswered(b)

        a.close()
        var served = false
        for (attempt in 1..30) {
            val d = Client(server.port)
            try {
                d.send(HelloRequest("test", 1, 10))
                if (d.read() != null) {
                    served = true
                    break
                }
            } catch (e: IOException) {
                // Refused while the slot was still taken.
            }
            d.close()
            Thread.sleep(100)
        }
        assertTrue("the freed slot was never used", served)
    }

    @Test
    fun `stopping closes the clients and the port`() {
        val server = server()
        val port = server.port
        val client = connectAndHello(server)
        assertTrue(server.isAlive)
        server.stop()
        assertNull(client.read())
        assertFalse(server.isAlive)
        try {
            Socket("127.0.0.1", port).close()
            fail("the port is still open")
        } catch (e: IOException) {
            // Closed, as expected.
        }
        server.stop()
    }

    @Test
    fun `a busy port is a failed start`() {
        val first = server()
        try {
            EsphomeServer.start(identity, first.port)
            fail("a second server bound the same port")
        } catch (e: IOException) {
            // The supervisor retries this.
        }
    }

    @Test
    fun `two clients are served at the same time`() {
        val server = server()
        val a = connectAndHello(server)
        val b = connectAndHello(server)
        assertPingAnswered(b)
        assertPingAnswered(a)
    }

    @Test
    fun `the log never holds what a client sent`() {
        val server = server()
        val client = Client(server.port)
        client.send(HelloRequest("SECRET-CLIENT-NAME", 1, 10))
        client.read()
        client.sendRaw(byteArrayOf(0x47, 0x45, 0x54))
        assertNull(client.read())
        Thread.sleep(100)
        assertTrue(logs.isNotEmpty())
        assertTrue(logs.none { it.contains("SECRET") || it.contains("GET") })
    }
}
