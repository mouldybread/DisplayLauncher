package com.tpn.displaylauncher.esphome.server

import com.tpn.displaylauncher.ActionResult
import com.tpn.displaylauncher.AppInfo
import com.tpn.displaylauncher.esphome.DeviceIdentity
import com.tpn.displaylauncher.esphome.entities.EntityBackend
import com.tpn.displaylauncher.esphome.entities.EntityKeys
import com.tpn.displaylauncher.esphome.entities.FakeBackend
import com.tpn.displaylauncher.esphome.entities.ServiceKeys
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
import com.tpn.displaylauncher.esphome.protocol.ProtoReader
import com.tpn.displaylauncher.esphome.protocol.ProtoWriter
import com.tpn.displaylauncher.esphome.protocol.SubscribeStatesRequest
import com.tpn.displaylauncher.esphome.protocol.Wire
import java.io.IOException
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The launch_app service over real sockets on the loopback interface, with a fake backend. */
class EsphomeServicesServerTest {
    private val identity = DeviceIdentity(name = "dl-test", macAddress = "02:00:00:00:00:01")
    private val servers = mutableListOf<EsphomeServer>()
    private val clients = mutableListOf<Client>()
    private val logs = CopyOnWriteArrayList<String>()

    private val serviceKey = ServiceKeys.forName("launch_app")
    private val alpha = AppInfo("Alpha", "com.example.alpha")

    @After
    fun cleanUp() {
        clients.forEach { it.close() }
        servers.forEach { it.stop() }
    }

    private fun server(backend: EntityBackend?): EsphomeServer =
        EsphomeServer.start(identity, 0, EsphomeServer.Limits(statePollMs = 100), backend) { logs.add(it) }
            .also { servers.add(it) }

    private inner class Client(port: Int) {
        val socket: Socket = Socket("127.0.0.1", port).apply { soTimeout = 5000 }
        private val reader = PlainFrameReader(socket.getInputStream())

        init {
            clients.add(this)
        }

        fun send(message: Message) = sendRaw(message.type, message.encode())

        fun sendRaw(type: Int, payload: ByteArray) {
            socket.getOutputStream().write(PlainFrames.encode(type, payload))
            socket.getOutputStream().flush()
        }

        fun read(): Frame = reader.read() ?: throw AssertionError("The server closed the connection")

        /** The next frame, or null when the server closed the connection. A timeout is a failure. */
        fun readOrNull(): Frame? = try {
            reader.read()
        } catch (e: SocketException) {
            null
        }

        fun readUntilDone(): List<Frame> {
            val frames = mutableListOf<Frame>()
            while (true) {
                val frame = read()
                if (frame.type == MessageIds.LIST_ENTITIES_DONE_RESPONSE) return frames
                frames.add(frame)
            }
        }

        /** Sends a ping and expects the next frame to be its answer: nothing else is waiting. */
        fun assertQuiet() {
            send(PingRequest)
            assertEquals(MessageIds.PING_RESPONSE, read().type)
        }

        fun close() {
            try {
                socket.close()
            } catch (e: IOException) {
                // Already closed.
            }
        }
    }

    private fun connect(server: EsphomeServer): Client {
        val client = Client(server.port)
        client.send(HelloRequest("test", 1, 10))
        assertEquals(MessageIds.HELLO_RESPONSE, client.read().type)
        return client
    }

    private class Field(val number: Int, val value: Any)

    private fun parse(payload: ByteArray): List<Field> {
        val reader = ProtoReader(payload)
        val fields = mutableListOf<Field>()
        while (reader.nextField()) {
            val value: Any = when (reader.wireType) {
                Wire.VARINT -> reader.uint32()
                Wire.FIXED32 -> reader.fixed32()
                Wire.LENGTH -> reader.string(1024)
                else -> {
                    reader.skip()
                    "skipped"
                }
            }
            fields.add(Field(reader.fieldNumber, value))
        }
        return fields
    }

    private fun List<Field>.one(number: Int): Any = first { it.number == number }.value
    private fun List<Field>.has(number: Int): Boolean = any { it.number == number }

    private fun call(vararg values: String, key: Int = serviceKey) =
        ExecuteServiceRequest(key, values.map { ExecuteServiceArgument(stringValue = it) })

    @Test
    fun `the list ends with the service, then the end marker`() {
        val client = connect(server(FakeBackend(listOf(alpha), true)))
        client.send(ListEntitiesRequest)
        val frames = client.readUntilDone()
        assertEquals(listOf(52, 12, 41), frames.map { it.type })

        val service = parse(frames[2].payload)
        assertEquals("launch_app", service.one(1))
        assertEquals(serviceKey, service.one(2))
        assertFalse(service.has(4))
        assertTrue((service.one(5) as String).isNotEmpty())

        val argument = parse((service.one(3) as String).toByteArray(Charsets.UTF_8))
        assertEquals("package_name", argument.one(1))
        assertEquals(3, argument.one(2))
        assertFalse(argument.has(5))
    }

    @Test
    fun `the service key is not the key of the select with the same name`() {
        assertTrue(serviceKey != EntityKeys.forObjectId("launch_app"))
    }

    @Test
    fun `a call launches the package through the backend`() {
        val backend = FakeBackend(listOf(alpha), true)
        val client = connect(server(backend))
        client.send(ListEntitiesRequest)
        client.readUntilDone()
        client.send(call("com.example.alpha"))
        client.assertQuiet()
        assertEquals(listOf("com.example.alpha"), backend.launched.toList())
        assertTrue(logs.contains("A service call was handled: done"))
    }

    @Test
    fun `two apps with the same name can be told apart by the service`() {
        val backend = FakeBackend(listOf(AppInfo("Same", "a.one"), AppInfo("Same", "b.two")), false)
        val client = connect(server(backend))
        client.send(call("b.two"))
        client.assertQuiet()
        assertEquals(listOf("b.two"), backend.launched.toList())
    }

    @Test
    fun `a call works without listing first and sends no state`() {
        val backend = FakeBackend(listOf(alpha), true)
        val client = connect(server(backend))
        client.send(call("com.example.alpha"))
        client.assertQuiet()
        assertEquals(listOf("com.example.alpha"), backend.launched.toList())
    }

    @Test
    fun `a call does not disturb a subscription`() {
        val backend = FakeBackend(listOf(alpha), true)
        val client = connect(server(backend))
        client.send(ListEntitiesRequest)
        client.readUntilDone()
        client.send(SubscribeStatesRequest)
        client.read()
        client.read()
        client.send(call("com.example.alpha"))
        Thread.sleep(300)
        client.assertQuiet()
        backend.remoteInstall = false
        assertEquals(MessageIds_BINARY_SENSOR_STATE, client.read().type)
    }

    @Test
    fun `bad calls are refused with no side effect and the connection stays open`() {
        val backend = FakeBackend(listOf(alpha), true)
        val client = connect(server(backend))
        client.send(call())
        client.send(call(""))
        client.send(call("a.b", "c.d"))
        client.send(call("a.b", key = serviceKey + 1))
        client.send(call("a.b", key = EntityKeys.forObjectId("launch_app")))
        client.send(ExecuteServiceRequest(serviceKey, listOf(ExecuteServiceArgument(boolValue = true))))
        client.assertQuiet()
        assertTrue(backend.launched.isEmpty())
        assertEquals(6, logs.count { it == "A service call was handled: refused" })
    }

    @Test
    fun `a call with an empty argument element is read as an empty name and refused`() {
        val backend = FakeBackend(listOf(alpha), true)
        val client = connect(server(backend))
        val payload = ProtoWriter().fixed32(1, serviceKey).element(2, ByteArray(0), 10).toByteArray()
        client.sendRaw(42, payload)
        client.assertQuiet()
        assertTrue(backend.launched.isEmpty())
        assertTrue(logs.contains("A service call was handled: refused"))
    }

    @Test
    fun `a call with more arguments than the limit closes the connection`() {
        val backend = FakeBackend(listOf(alpha), true)
        val client = connect(server(backend))
        val writer = ProtoWriter().fixed32(1, serviceKey)
        repeat(9) { writer.element(2, ByteArray(0), 10) }
        client.sendRaw(42, writer.toByteArray())
        assertNull(client.readOrNull())
        assertTrue(backend.launched.isEmpty())
    }

    @Test
    fun `a call that is not a valid message closes the connection`() {
        val client = connect(server(FakeBackend(listOf(alpha), true)))
        client.sendRaw(42, byteArrayOf(0x08, 0x01))
        assertNull(client.readOrNull())
    }

    @Test
    fun `a launch that cannot run leaves the connection open and the log free of names`() {
        val backend = FakeBackend(listOf(alpha), true)
        backend.launchResult = ActionResult.NotFound
        val client = connect(server(backend))
        client.send(call("no.such.app"))
        client.assertQuiet()
        assertEquals(listOf("no.such.app"), backend.launched.toList())
        assertTrue(logs.contains("A service call was handled: not_found"))
        assertTrue(logs.none { it.contains("such") || it.contains("example") })
    }

    @Test
    fun `a server with no backend lists no service and refuses a call`() {
        val client = connect(server(null))
        client.send(ListEntitiesRequest)
        assertTrue(client.readUntilDone().isEmpty())
        client.send(call("com.example.alpha"))
        client.assertQuiet()
        assertTrue(logs.contains("A service call was handled: refused"))
    }

    private companion object {
        const val MessageIds_BINARY_SENSOR_STATE = 21
    }
}
