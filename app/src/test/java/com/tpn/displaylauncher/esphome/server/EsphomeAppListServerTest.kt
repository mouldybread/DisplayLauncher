package com.tpn.displaylauncher.esphome.server

import com.tpn.displaylauncher.AppInfo
import com.tpn.displaylauncher.esphome.DeviceIdentity
import com.tpn.displaylauncher.esphome.entities.EntityBackend
import com.tpn.displaylauncher.esphome.entities.FakeBackend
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
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** CP5: subscribed clients are asked to reconnect when the app list changes. Real sockets, fake backend. */
class EsphomeAppListServerTest {
    private val identity = DeviceIdentity(name = "dl-test", macAddress = "02:00:00:00:00:01")
    private val servers = mutableListOf<EsphomeServer>()
    private val clients = mutableListOf<Client>()
    private val logs = CopyOnWriteArrayList<String>()

    private val alpha = AppInfo("Alpha", "com.example.alpha")
    private val beta = AppInfo("Beta", "com.example.beta")
    private val gamma = AppInfo("Gamma", "com.example.gamma")

    @After
    fun cleanUp() {
        clients.forEach { it.close() }
        servers.forEach { it.stop() }
    }

    private fun server(backend: EntityBackend, closeIntervalMs: Long = 100): EsphomeServer =
        EsphomeServer.start(
            identity,
            0,
            EsphomeServer.Limits(statePollMs = 50, appCheckMs = 50, closeIntervalMs = closeIntervalMs),
            backend
        ) { logs.add(it) }.also { servers.add(it) }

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

        /** Reads until the server's DisconnectRequest. Returns false if the connection ended first. */
        fun awaitDisconnectRequest(): Boolean {
            while (true) {
                val frame = readOrNull() ?: return false
                if (frame.type == MessageIds.DISCONNECT_REQUEST) return true
            }
        }

        /** Nothing may arrive for [ms]: not a state, not a disconnect, not a close. */
        fun assertNothingFor(ms: Int) {
            socket.soTimeout = ms
            try {
                val frame = reader.read()
                fail("Got ${frame?.type ?: "a close"} when nothing was expected")
            } catch (e: SocketTimeoutException) {
                // Expected.
            } finally {
                socket.soTimeout = 5000
            }
        }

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

    /** Lists, subscribes and reads the states ([states] of them: the select and the sensor, or the sensor alone). */
    private fun subscribe(client: Client, states: Int = 2): List<Frame> {
        client.send(ListEntitiesRequest)
        val list = client.readUntilDone()
        client.send(SubscribeStatesRequest)
        repeat(states) { client.read() }
        return list
    }

    private fun options(select: Frame): List<String> {
        val reader = ProtoReader(select.payload)
        val found = mutableListOf<String>()
        while (reader.nextField()) {
            if (reader.fieldNumber == 6 && reader.wireType == Wire.LENGTH) found.add(reader.string(1024)) else reader.skip()
        }
        return found
    }

    /** Subscribes, changes the list, and expects the server to ask for a reconnect. */
    private fun assertChangeCloses(before: List<AppInfo>, after: List<AppInfo>) {
        val backend = FakeBackend(before, true)
        val client = connect(server(backend))
        subscribe(client, if (before.isEmpty()) 1 else 2)
        backend.appList = after
        assertTrue(client.awaitDisconnectRequest())
    }

    @Test
    fun `an added app makes a subscribed client reconnect, and it then reads the new list`() {
        val backend = FakeBackend(listOf(alpha, beta), true)
        val server = server(backend)
        val client = connect(server)
        subscribe(client)
        backend.appList = listOf(alpha, beta, gamma)
        assertTrue(client.awaitDisconnectRequest())
        client.send(DisconnectResponse)
        assertNull(client.readOrNull())

        val again = connect(server)
        again.send(ListEntitiesRequest)
        assertEquals(listOf("Alpha", "Beta", "Gamma"), options(again.readUntilDone()[0]))
        again.send(SubscribeStatesRequest)
        again.read()
        again.read()
        again.assertNothingFor(500)
        assertTrue(logs.contains("The app list changed: 1 client(s) were asked to reconnect"))
    }

    @Test
    fun `a removed app, a renamed app and the first app each make a client reconnect`() {
        assertChangeCloses(listOf(alpha, beta), listOf(alpha))
        assertChangeCloses(listOf(alpha, beta), listOf(alpha, AppInfo("Beta 2", beta.packageName)))
        assertChangeCloses(listOf(alpha), listOf(alpha, beta))
        assertChangeCloses(emptyList(), listOf(alpha))
    }

    @Test
    fun `an app list that does not change never closes anyone`() {
        val backend = FakeBackend(listOf(alpha, beta), true)
        val client = connect(server(backend))
        subscribe(client)
        backend.remoteInstall = false
        assertEquals(MessageIds_BINARY_SENSOR_STATE, client.read().type)
        client.assertNothingFor(600)
        assertTrue(logs.none { it.startsWith("The app list changed") })
    }

    @Test
    fun `a client that listed but did not subscribe is left alone`() {
        val backend = FakeBackend(listOf(alpha), true)
        val client = connect(server(backend))
        client.send(ListEntitiesRequest)
        client.readUntilDone()
        backend.appList = listOf(alpha, beta)
        client.assertNothingFor(500)
        client.assertQuiet()
    }

    @Test
    fun `every subscribed client with an old list is asked, in one decision`() {
        val backend = FakeBackend(listOf(alpha), true)
        val server = server(backend)
        val first = connect(server)
        val second = connect(server)
        subscribe(first)
        subscribe(second)
        backend.appList = listOf(alpha, beta)
        assertTrue(first.awaitDisconnectRequest())
        assertTrue(second.awaitDisconnectRequest())
        assertEquals(1, logs.count { it == "The app list changed: 2 client(s) were asked to reconnect" })
    }

    @Test
    fun `the app list is not read while nobody is subscribed`() {
        val fake = FakeBackend(listOf(alpha), true)
        val reads = AtomicInteger()
        val counting = object : EntityBackend by fake {
            override fun apps(): List<AppInfo> {
                reads.incrementAndGet()
                return fake.apps()
            }
        }
        val client = connect(server(counting))
        client.send(ListEntitiesRequest)
        client.readUntilDone()
        assertEquals(1, reads.get())
        client.assertNothingFor(500)
        assertEquals(1, reads.get())
    }

    @Test
    fun `a second change waits for the interval`() {
        val backend = FakeBackend(listOf(alpha), true)
        val server = server(backend, closeIntervalMs = 2_500)
        val first = connect(server)
        subscribe(first)
        backend.appList = listOf(alpha, beta)
        assertTrue(first.awaitDisconnectRequest())
        first.send(DisconnectResponse)

        val second = connect(server)
        subscribe(second)
        backend.appList = listOf(alpha, beta, gamma)
        second.assertNothingFor(1_000)
        assertTrue(second.awaitDisconnectRequest())
        assertEquals(2, logs.count { it.startsWith("The app list changed") })
    }

    @Test
    fun `a client that does not answer the request is closed after the grace period`() {
        val backend = FakeBackend(listOf(alpha), true)
        val client = connect(server(backend))
        subscribe(client)
        backend.appList = listOf(alpha, beta)
        assertTrue(client.awaitDisconnectRequest())
        assertNull(client.readOrNull())
    }

    @Test
    fun `a failing app list check is logged and the server keeps working`() {
        val fake = FakeBackend(listOf(alpha), true)
        val failing = AtomicInteger(0)
        val flaky = object : EntityBackend by fake {
            override fun apps(): List<AppInfo> {
                if (failing.get() == 1) throw IllegalStateException("no package manager")
                return fake.apps()
            }
        }
        val client = connect(server(flaky))
        subscribe(client)
        failing.set(1)
        Thread.sleep(300)
        assertTrue(logs.contains("The app list check failed: IllegalStateException"))
        client.assertQuiet()

        failing.set(0)
        fake.appList = listOf(alpha, beta)
        assertTrue(client.awaitDisconnectRequest())
    }

    @Test
    fun `the log never holds an app name or a package`() {
        val backend = FakeBackend(listOf(alpha), true)
        val client = connect(server(backend))
        subscribe(client)
        backend.appList = listOf(alpha, beta)
        assertTrue(client.awaitDisconnectRequest())
        assertTrue(logs.none { it.contains("Alpha") || it.contains("Beta") || it.contains("example") })
    }

    private companion object {
        const val MessageIds_BINARY_SENSOR_STATE = 21
    }
}
