package com.tpn.displaylauncher.esphome.server

import com.tpn.displaylauncher.esphome.DeviceIdentity
import java.io.IOException
import java.net.BindException
import java.net.ServerSocket
import java.net.Socket
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Choosing the port of the ESPHome server when 6053 is busy (#38). */
class PortFallbackTest {
    private val identity = DeviceIdentity(name = "dl-test", macAddress = "02:00:00:00:00:01")
    private val held = mutableListOf<ServerSocket>()
    private val servers = mutableListOf<EsphomeServer>()

    @After
    fun cleanUp() {
        servers.forEach { it.stop() }
        held.forEach { runCatching { it.close() } }
    }

    private fun busy() = BindException("Address already in use")

    @Test
    fun `a free first port is used and nothing else is tried`() {
        val tried = mutableListOf<Int>()
        val result = PortFallback.firstFree(6053, 20) { port ->
            tried.add(port)
            "listening on $port"
        }
        assertEquals("listening on 6053", result)
        assertEquals(listOf(6053), tried)
    }

    @Test
    fun `a busy port moves on to the next one in order`() {
        val tried = mutableListOf<Int>()
        val result = PortFallback.firstFree(6053, 20) { port ->
            tried.add(port)
            if (port < 6056) throw busy()
            port
        }
        assertEquals(6056, result)
        assertEquals(listOf(6053, 6054, 6055, 6056), tried)
    }

    @Test
    fun `a bind error inside another error counts as busy`() {
        val tried = mutableListOf<Int>()
        val result = PortFallback.firstFree(6053, 20) { port ->
            tried.add(port)
            if (port < 6055) throw IOException("The server did not start", busy())
            port
        }
        assertEquals(6055, result)
        assertEquals(listOf(6053, 6054, 6055), tried)
    }

    @Test
    fun `any other failure is thrown at once and no more ports are tried`() {
        val tried = mutableListOf<Int>()
        try {
            PortFallback.firstFree<Int>(6053, 20) { port ->
                tried.add(port)
                throw IOException("The disk is full")
            }
            fail("the failure was swallowed")
        } catch (e: IOException) {
            assertEquals("The disk is full", e.message)
        }
        assertEquals(listOf(6053), tried)

        val triedAgain = mutableListOf<Int>()
        try {
            PortFallback.firstFree<Int>(6053, 20) { port ->
                triedAgain.add(port)
                throw IllegalStateException("A bug")
            }
            fail("the failure was swallowed")
        } catch (e: IllegalStateException) {
            assertEquals("A bug", e.message)
        }
        assertEquals(listOf(6053), triedAgain)
    }

    @Test
    fun `when every port is busy it says so with a BindException`() {
        val tried = mutableListOf<Int>()
        try {
            PortFallback.firstFree<Int>(6053, 3) { port ->
                tried.add(port)
                throw busy()
            }
            fail("no port was free but nothing was thrown")
        } catch (e: BindException) {
            val message = e.message ?: ""
            assertTrue(message, message.contains("6053") && message.contains("6055"))
            assertTrue(e.cause is BindException)
        }
        assertEquals(listOf(6053, 6054, 6055), tried)
    }

    @Test
    fun `the range stops at the last port number`() {
        val tried = mutableListOf<Int>()
        try {
            PortFallback.firstFree<Int>(65_534, 20) { port ->
                tried.add(port)
                throw busy()
            }
            fail("no port was free but nothing was thrown")
        } catch (e: BindException) {
            // Expected: both ports were busy.
        }
        assertEquals(listOf(65_534, 65_535), tried)
    }

    @Test
    fun `a first port or a count that makes no sense is refused`() {
        for (first in listOf(0, -1, 65_536)) {
            try {
                PortFallback.firstFree(first, 5) { it }
                fail("port $first was accepted")
            } catch (e: IllegalArgumentException) {
                // Expected.
            }
        }
        try {
            PortFallback.firstFree(6053, 0) { it }
            fail("a count of zero was accepted")
        } catch (e: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test
    fun `the default is 20 ports from 6053`() {
        assertEquals(20, PortFallback.DEFAULT_TRIES)
        val tried = mutableListOf<Int>()
        try {
            PortFallback.firstFree<Int>(6053, PortFallback.DEFAULT_TRIES) { port ->
                tried.add(port)
                throw busy()
            }
        } catch (e: BindException) {
            // Expected: every port was busy.
        }
        assertEquals((6053..6072).toList(), tried)
    }

    /** Holds [count] ports in a row, so that a test knows which ones are busy. */
    private fun holdPorts(count: Int): List<ServerSocket> {
        repeat(100) {
            val sockets = mutableListOf<ServerSocket>()
            try {
                val first = ServerSocket(0)
                sockets.add(first)
                for (offset in 1 until count) sockets.add(ServerSocket(first.localPort + offset))
                held.addAll(sockets)
                return sockets
            } catch (e: Exception) {
                sockets.forEach { runCatching { it.close() } }
            }
        }
        throw AssertionError("Could not hold $count ports in a row")
    }

    @Test
    fun `real sockets that are busy are skipped`() {
        val base = holdPorts(3)[0].localPort
        val socket = PortFallback.firstFree(base, 10) { port -> ServerSocket(port) }
        held.add(socket)
        assertTrue("got ${socket.localPort}", socket.localPort >= base + 3)
        assertTrue(socket.localPort < base + 10)
    }

    @Test
    fun `the real server skips busy ports and serves on the one it gets`() {
        val base = holdPorts(3)[0].localPort
        val server = PortFallback.firstFree(base, 10) { port -> EsphomeServer.start(identity, port) }
        servers.add(server)
        assertTrue("got ${server.port}", server.port >= base + 3)
        assertTrue(server.port < base + 10)
        assertTrue(server.isAlive)
        Socket("127.0.0.1", server.port).close()
    }

    @Test
    fun `a second server moves to the next port while the first keeps running`() {
        val first = EsphomeServer.start(identity, 0)
        servers.add(first)
        val second = PortFallback.firstFree(first.port, 5) { port -> EsphomeServer.start(identity, port) }
        servers.add(second)
        assertTrue(second.port > first.port)
        assertTrue(first.isAlive)
        assertTrue(second.isAlive)
    }
}
