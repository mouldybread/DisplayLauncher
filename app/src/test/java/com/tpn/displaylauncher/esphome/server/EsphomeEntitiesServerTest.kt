package com.tpn.displaylauncher.esphome.server

import com.tpn.displaylauncher.ActionResult
import com.tpn.displaylauncher.AppInfo
import com.tpn.displaylauncher.esphome.DeviceIdentity
import com.tpn.displaylauncher.esphome.entities.EntityBackend
import com.tpn.displaylauncher.esphome.entities.EntityKeys
import com.tpn.displaylauncher.esphome.entities.FakeBackend
import com.tpn.displaylauncher.esphome.protocol.Frame
import com.tpn.displaylauncher.esphome.protocol.HelloRequest
import com.tpn.displaylauncher.esphome.protocol.ListEntitiesRequest
import com.tpn.displaylauncher.esphome.protocol.Message
import com.tpn.displaylauncher.esphome.protocol.MessageIds
import com.tpn.displaylauncher.esphome.protocol.PingRequest
import com.tpn.displaylauncher.esphome.protocol.PlainFrameReader
import com.tpn.displaylauncher.esphome.protocol.PlainFrames
import com.tpn.displaylauncher.esphome.protocol.ProtoReader
import com.tpn.displaylauncher.esphome.protocol.SelectCommandRequest
import com.tpn.displaylauncher.esphome.protocol.SubscribeStatesRequest
import com.tpn.displaylauncher.esphome.protocol.Wire
import java.io.IOException
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The entities over real sockets on the loopback interface, with a fake backend. */
class EsphomeEntitiesServerTest {
    private val identity = DeviceIdentity(name = "dl-test", macAddress = "02:00:00:00:00:01")
    private val servers = mutableListOf<EsphomeServer>()
    private val clients = mutableListOf<Client>()
    private val logs = CopyOnWriteArrayList<String>()

    private val launchKey = EntityKeys.forObjectId("launch_app")
    private val sensorKey = EntityKeys.forObjectId("remote_install")
    private val alpha = AppInfo("Alpha", "com.example.alpha")
    private val beta = AppInfo("Beta", "com.example.beta")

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

        fun send(message: Message) {
            socket.getOutputStream().write(PlainFrames.encode(message.type, message.encode()))
            socket.getOutputStream().flush()
        }

        /** The next frame. A closed connection or a timeout is a failure. */
        fun read(): Frame = reader.read() ?: throw AssertionError("The server closed the connection")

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

    private fun subscribe(client: Client): List<Frame> {
        client.send(ListEntitiesRequest)
        client.readUntilDone()
        client.send(SubscribeStatesRequest)
        return listOf(client.read(), client.read())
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
    private fun List<Field>.all(number: Int): List<Any> = filter { it.number == number }.map { it.value }
    private fun List<Field>.has(number: Int): Boolean = any { it.number == number }

    @Test
    fun `the list has the select, the sensor and then the service`() {
        val client = connect(server(FakeBackend(listOf(alpha, beta), true)))
        client.send(ListEntitiesRequest)
        val frames = client.readUntilDone()
        assertEquals(
            listOf(MessageIds_LIST_SELECT, MessageIds_LIST_BINARY_SENSOR, MessageIds_LIST_SERVICES),
            frames.map { it.type }
        )

        val select = parse(frames[0].payload)
        assertEquals("launch_app", select.one(1))
        assertEquals(launchKey, select.one(2))
        assertEquals("Launch app", select.one(3))
        assertEquals(listOf<Any>("Alpha", "Beta"), select.all(6))
        assertFalse(select.has(8))

        val sensor = parse(frames[1].payload)
        assertEquals("remote_install", sensor.one(1))
        assertEquals(sensorKey, sensor.one(2))
        assertEquals("Remote install", sensor.one(3))
        assertEquals(2, sensor.one(9))
    }

    @Test
    fun `a subscriber gets both states at once and nothing more while they do not change`() {
        val client = connect(server(FakeBackend(listOf(alpha, beta), true)))
        val states = subscribe(client)
        assertEquals(listOf(MessageIds_SELECT_STATE, MessageIds_BINARY_SENSOR_STATE), states.map { it.type })

        val select = parse(states[0].payload)
        assertEquals(launchKey, select.one(1))
        assertFalse(select.has(2))
        assertEquals(1, select.one(3))

        val sensor = parse(states[1].payload)
        assertEquals(sensorKey, sensor.one(1))
        assertEquals(1, sensor.one(2))
        assertFalse(sensor.has(3))

        Thread.sleep(400)
        client.assertQuiet()
    }

    @Test
    fun `a change of the setting is pushed to the client`() {
        val backend = FakeBackend(listOf(alpha, beta), true)
        val client = connect(server(backend))
        subscribe(client)

        backend.remoteInstall = false
        val off = client.read()
        assertEquals(MessageIds_BINARY_SENSOR_STATE, off.type)
        val offFields = parse(off.payload)
        assertEquals(sensorKey, offFields.one(1))
        assertFalse(offFields.has(2))

        backend.remoteInstall = true
        val on = client.read()
        assertEquals(MessageIds_BINARY_SENSOR_STATE, on.type)
        assertEquals(1, parse(on.payload).one(2))
        client.assertQuiet()
    }

    @Test
    fun `a client that subscribes later gets the current state`() {
        val backend = FakeBackend(listOf(alpha), true)
        val server = server(backend)
        subscribe(connect(server))
        backend.remoteInstall = false
        val later = subscribe(connect(server))
        val sensor = parse(later[1].payload)
        assertEquals(sensorKey, sensor.one(1))
        assertFalse(sensor.has(2))
    }

    @Test
    fun `a select command launches the app through the backend`() {
        val backend = FakeBackend(listOf(alpha, beta), true)
        val client = connect(server(backend))
        subscribe(client)
        client.send(SelectCommandRequest(launchKey, "Beta"))
        client.assertQuiet()
        assertEquals(listOf("com.example.beta"), backend.launched.toList())
    }

    @Test
    fun `a command for an option that is not listed, or for an unknown key, launches nothing`() {
        val backend = FakeBackend(listOf(alpha, beta), true)
        val client = connect(server(backend))
        subscribe(client)
        client.send(SelectCommandRequest(launchKey, "Gamma"))
        client.send(SelectCommandRequest(launchKey, "com.example.beta"))
        client.send(SelectCommandRequest(1234, "Beta"))
        client.send(SelectCommandRequest(sensorKey, "Beta"))
        client.assertQuiet()
        assertTrue(backend.launched.isEmpty())
    }

    @Test
    fun `a command before the client has listed the entities launches nothing`() {
        val backend = FakeBackend(listOf(alpha, beta), true)
        val client = connect(server(backend))
        client.send(SelectCommandRequest(launchKey, "Beta"))
        client.assertQuiet()
        assertTrue(backend.launched.isEmpty())
    }

    @Test
    fun `a launch that cannot run leaves the connection open and the log free of names`() {
        val backend = FakeBackend(listOf(alpha, beta), true)
        backend.launchResult = ActionResult.NotFound
        val client = connect(server(backend))
        subscribe(client)
        client.send(SelectCommandRequest(launchKey, "Beta"))
        client.assertQuiet()
        assertEquals(listOf("com.example.beta"), backend.launched.toList())
        assertTrue(logs.contains("A command was handled: not_found"))
        assertTrue(logs.none { it.contains("Beta") || it.contains("example") })
    }

    @Test
    fun `a client is given the apps that are installed when it lists`() {
        val backend = FakeBackend(listOf(alpha), true)
        val server = server(backend)
        backend.appList = listOf(alpha, beta)
        val client = connect(server)
        client.send(ListEntitiesRequest)
        val select = parse(client.readUntilDone()[0].payload)
        assertEquals(listOf<Any>("Alpha", "Beta"), select.all(6))
    }

    @Test
    fun `two apps with the same name can both be launched`() {
        val backend = FakeBackend(listOf(AppInfo("Same", "a.one"), AppInfo("Same", "b.two")), false)
        val client = connect(server(backend))
        client.send(ListEntitiesRequest)
        val select = parse(client.readUntilDone()[0].payload)
        assertEquals(listOf<Any>("Same (a.one)", "Same (b.two)"), select.all(6))
        client.send(SubscribeStatesRequest)
        client.read()
        client.read()
        client.send(SelectCommandRequest(launchKey, "Same (b.two)"))
        client.assertQuiet()
        assertEquals(listOf("b.two"), backend.launched.toList())
    }

    @Test
    fun `with no apps only the sensor and the service are listed`() {
        val client = connect(server(FakeBackend(emptyList(), true)))
        client.send(ListEntitiesRequest)
        assertEquals(
            listOf(MessageIds_LIST_BINARY_SENSOR, MessageIds_LIST_SERVICES),
            client.readUntilDone().map { it.type }
        )
        client.send(SubscribeStatesRequest)
        assertEquals(MessageIds_BINARY_SENSOR_STATE, client.read().type)
        client.assertQuiet()
    }

    @Test
    fun `listing again while subscribed sends every state again`() {
        val client = connect(server(FakeBackend(listOf(alpha, beta), true)))
        subscribe(client)
        client.send(ListEntitiesRequest)
        assertEquals(
            listOf(MessageIds_LIST_SELECT, MessageIds_LIST_BINARY_SENSOR, MessageIds_LIST_SERVICES),
            client.readUntilDone().map { it.type }
        )
        assertEquals(MessageIds_SELECT_STATE, client.read().type)
        assertEquals(MessageIds_BINARY_SENSOR_STATE, client.read().type)
        client.assertQuiet()
    }

    @Test
    fun `subscribing before listing sends the states once the list is known`() {
        val client = connect(server(FakeBackend(listOf(alpha, beta), true)))
        client.send(SubscribeStatesRequest)
        client.assertQuiet()
        client.send(ListEntitiesRequest)
        client.readUntilDone()
        assertEquals(MessageIds_SELECT_STATE, client.read().type)
        assertEquals(MessageIds_BINARY_SENSOR_STATE, client.read().type)
    }

    @Test
    fun `a server with no backend lists nothing and sends no state`() {
        val client = connect(server(null))
        client.send(ListEntitiesRequest)
        assertTrue(client.readUntilDone().isEmpty())
        client.send(SubscribeStatesRequest)
        client.assertQuiet()
    }

    @Test
    fun `a stopped server stops pushing and reports it is not alive`() {
        val server = server(FakeBackend(listOf(alpha), true))
        assertTrue(server.isAlive)
        server.stop()
        assertFalse(server.isAlive)
    }

    private companion object {
        const val MessageIds_LIST_BINARY_SENSOR = 12
        const val MessageIds_LIST_SERVICES = 41
        const val MessageIds_BINARY_SENSOR_STATE = 21
        const val MessageIds_LIST_SELECT = 52
        const val MessageIds_SELECT_STATE = 53
    }
}
