package com.tpn.displaylauncher.esphome.server

import com.tpn.displaylauncher.esphome.DeviceIdentity
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.Socket

/** The number the ESPHome box shows as "connected clients" (CP8 of #38). */
class EsphomeClientCountTest {

    private val identity = DeviceIdentity(name = "display-launcher-1a2b", macAddress = "02:AB:CD:EF:01:23")

    // A plaintext frame: the indicator, the size of the payload, the message id (1, a hello) and a
    // payload of a client name, the API version 1 and the minor version 10.
    private val hello = byteArrayOf(0x00, 0x07, 0x01, 0x0A, 0x01, 0x74, 0x10, 0x01, 0x18, 0x0A)

    private fun awaitCount(server: EsphomeServer, expected: Int) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (server.clientCount != expected && System.nanoTime() < deadline) Thread.sleep(20)
        assertEquals(expected, server.clientCount)
    }

    @Test
    fun theCountFollowsTheClientsThatAreConnected() {
        val server = EsphomeServer.start(
            identity = identity,
            port = 0,
            limits = EsphomeServer.Limits(allowPlaintext = true),
        )
        try {
            assertEquals(0, server.clientCount)
            val first = Socket("127.0.0.1", server.port)
            val second = Socket("127.0.0.1", server.port)
            try {
                first.getOutputStream().apply { write(hello); flush() }
                awaitCount(server, 1)
                second.getOutputStream().apply { write(hello); flush() }
                awaitCount(server, 2)
                first.close()
                awaitCount(server, 1)
            } finally {
                first.close()
                second.close()
            }
            awaitCount(server, 0)
        } finally {
            server.stop()
        }
    }

    @Test
    fun disconnectingEveryClientBringsTheCountBackToZero() {
        val server = EsphomeServer.start(
            identity = identity,
            port = 0,
            limits = EsphomeServer.Limits(allowPlaintext = true),
        )
        try {
            val client = Socket("127.0.0.1", server.port)
            try {
                client.getOutputStream().apply { write(hello); flush() }
                awaitCount(server, 1)
                assertEquals(1, server.disconnectClients())
                awaitCount(server, 0)
            } finally {
                client.close()
            }
        } finally {
            server.stop()
        }
    }
}
