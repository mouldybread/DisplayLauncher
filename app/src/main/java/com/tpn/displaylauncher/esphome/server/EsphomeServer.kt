package com.tpn.displaylauncher.esphome.server

import com.tpn.displaylauncher.ManagedServer
import com.tpn.displaylauncher.esphome.DeviceIdentity
import com.tpn.displaylauncher.esphome.protocol.DeviceCapabilitiesRequest
import com.tpn.displaylauncher.esphome.protocol.DeviceCapabilitiesResponse
import com.tpn.displaylauncher.esphome.protocol.DeviceInfoRequest
import com.tpn.displaylauncher.esphome.protocol.DeviceInfoResponse
import com.tpn.displaylauncher.esphome.protocol.DisconnectRequest
import com.tpn.displaylauncher.esphome.protocol.DisconnectResponse
import com.tpn.displaylauncher.esphome.protocol.HelloRequest
import com.tpn.displaylauncher.esphome.protocol.HelloResponse
import com.tpn.displaylauncher.esphome.protocol.ListEntitiesDoneResponse
import com.tpn.displaylauncher.esphome.protocol.ListEntitiesRequest
import com.tpn.displaylauncher.esphome.protocol.Message
import com.tpn.displaylauncher.esphome.protocol.MessageDecoder
import com.tpn.displaylauncher.esphome.protocol.PingRequest
import com.tpn.displaylauncher.esphome.protocol.PingResponse
import com.tpn.displaylauncher.esphome.protocol.PlainFrameReader
import com.tpn.displaylauncher.esphome.protocol.PlainFrames
import com.tpn.displaylauncher.esphome.protocol.ProtocolException
import com.tpn.displaylauncher.esphome.protocol.SubscribeStatesRequest
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.io.PushbackInputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap

/**
 * The ESPHome native API server (CP2 of #38). It has no Android types and no entities yet: the
 * entity list is empty, and a state subscription needs no answer. Encryption is CP6.
 *
 * A client must open with a hello. After that it can ask for the device info and the
 * capabilities, ping, list the entities, subscribe to states and disconnect. A message with an id
 * this server does not know is ignored, as ESPHome does.
 *
 * Plaintext is served only when [Limits.allowPlaintext] is true (debug builds and tests). Until
 * the encrypted frame exists, a server with it false serves nobody.
 *
 * A client is closed, without being told why, when it: sends anything but a hello first, sends a
 * second hello, sends a frame that is not valid or too large, sends a payload that is not valid
 * for a message it knows, goes silent for longer than the limits allow, speaks anything but a
 * plaintext frame, or arrives when [Limits.maxClients] are already connected. The timeouts are per
 * read, so a client that sends one byte at a time can hold a slot; with a few slots and a local
 * network that is accepted.
 *
 * When the server ends a connection it shuts down its own side first and reads what the client
 * still sends for up to 200 ms before it closes, so that a last frame is not lost to a reset.
 *
 * It is a [ManagedServer], so the service restarts it with a [com.tpn.displaylauncher.ServerSupervisor]:
 * [isAlive] turns false if the listener dies, and [start] throws when the port is busy. The log
 * never holds what a client sent.
 */
class EsphomeServer private constructor(
    private val serverSocket: ServerSocket,
    private val identity: DeviceIdentity,
    private val limits: Limits,
    private val log: (String) -> Unit
) : ManagedServer {

    data class Limits(
        val maxClients: Int = 4,
        /** Time allowed for each read until the hello has arrived. */
        val handshakeTimeoutMs: Int = 30_000,
        /** Time a client may be silent after the hello. Home Assistant pings every 20 seconds. */
        val idleTimeoutMs: Int = 120_000,
        /** Whether a client may talk in plaintext. Release builds set this to false. */
        val allowPlaintext: Boolean = true
    )

    val port: Int get() = serverSocket.localPort

    private val clients: MutableSet<Socket> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var stopped = false

    private val acceptThread = Thread({ acceptLoop() }, "esphome-accept").apply { isDaemon = true }

    override val isAlive: Boolean
        get() = !stopped && !serverSocket.isClosed && acceptThread.isAlive

    override fun stop() {
        stopped = true
        closeQuietly(serverSocket)
        for (socket in clientsSnapshot()) closeQuietly(socket)
        try {
            acceptThread.join(1000)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /**
     * A copy of the connected clients. Not `clients.toList()`: for a collection of one, Kotlin reads
     * the size and then the first element, and a client thread that removes its socket in between
     * makes that throw NoSuchElementException. `ArrayList(clients)` copies with toArray(), which is
     * safe while the set changes.
     */
    private fun clientsSnapshot(): List<Socket> = ArrayList(clients)

    private fun acceptLoop() {
        while (!stopped) {
            val socket = try {
                serverSocket.accept()
            } catch (e: IOException) {
                if (!stopped) log("The listener failed: ${e.javaClass.simpleName}")
                return
            }
            if (clients.size >= limits.maxClients) {
                closeQuietly(socket)
                log("A client was refused: too many are connected")
                continue
            }
            clients.add(socket)
            try {
                Thread({ serve(socket) }, "esphome-client").apply { isDaemon = true }.start()
            } catch (e: Throwable) {
                clients.remove(socket)
                closeQuietly(socket)
                log("A client was refused: no thread could be started")
            }
        }
    }

    private fun serve(socket: Socket) {
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = limits.handshakeTimeoutMs
            val input = PushbackInputStream(socket.getInputStream(), 1)
            val out = socket.getOutputStream()
            val first = input.read()
            if (first == -1) return
            input.unread(first)
            if (first != PlainFrames.INDICATOR) {
                log("A client was closed: it did not start with a plaintext frame")
                return
            }
            if (!limits.allowPlaintext) {
                log("A client was closed: plaintext is not allowed")
                return
            }
            val reader = PlainFrameReader(input)
            val info = DeviceInfoResponse(
                name = identity.name,
                macAddress = identity.macAddress,
                esphomeVersion = identity.esphomeVersion,
                model = identity.model,
                manufacturer = identity.manufacturer,
                friendlyName = identity.friendlyName
            )
            var ready = false
            while (true) {
                val frame = reader.read() ?: break
                val message = MessageDecoder.decode(frame.type, frame.payload)
                if (!ready) {
                    if (message !is HelloRequest) {
                        log("A client was closed: it did not start with a hello")
                        break
                    }
                    send(out, HelloResponse(name = identity.name, serverInfo = identity.esphomeVersion))
                    ready = true
                    socket.soTimeout = limits.idleTimeoutMs
                    continue
                }
                if (!handle(message, out, info)) break
            }
        } catch (e: ProtocolException) {
            log("A client was closed: it sent data that is not valid")
        } catch (e: SocketTimeoutException) {
            log("A client was closed: it was silent for too long")
        } catch (e: IOException) {
            // The client went away, or the server is stopping.
        } catch (e: RuntimeException) {
            log("A client was closed after an error: ${e.javaClass.simpleName}")
        } finally {
            clients.remove(socket)
            drainAndClose(socket)
        }
    }

    /**
     * Shuts down this side so that what was written is delivered, reads what the client still
     * sends for a short time, then closes. Closing a socket with unread data would send a reset
     * that can discard the last frame on the client.
     */
    private fun drainAndClose(socket: Socket) {
        try {
            socket.shutdownOutput()
            socket.soTimeout = DRAIN_TIMEOUT_MS
            val input = socket.getInputStream()
            val buffer = ByteArray(1024)
            var total = 0
            while (total < DRAIN_LIMIT_BYTES) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
            }
        } catch (e: IOException) {
            // Closed by the client, by stop(), or silent: all end the same way.
        } finally {
            closeQuietly(socket)
        }
    }

    /** Answers one message. Returns false when the connection should end. */
    private fun handle(message: Message, out: OutputStream, info: DeviceInfoResponse): Boolean {
        when (message) {
            is HelloRequest -> return false
            is PingRequest -> send(out, PingResponse)
            is DeviceInfoRequest -> send(out, info)
            is DeviceCapabilitiesRequest -> send(out, DeviceCapabilitiesResponse)
            is ListEntitiesRequest -> send(out, ListEntitiesDoneResponse)
            is SubscribeStatesRequest -> {
                // There are no entities yet, so there is nothing to send.
            }
            is DisconnectRequest -> {
                send(out, DisconnectResponse)
                return false
            }
            is DisconnectResponse -> return false
            else -> {
                // A ping answer, or an id this server does not know.
            }
        }
        return true
    }

    /** Only the client's own thread writes to its socket, so no lock is needed yet. */
    private fun send(out: OutputStream, message: Message) {
        out.write(PlainFrames.encode(message.type, message.encode()))
        out.flush()
    }

    private fun closeQuietly(closeable: Closeable) {
        try {
            closeable.close()
        } catch (e: IOException) {
            // Nothing more can be done with it.
        }
    }

    companion object {
        private const val DRAIN_TIMEOUT_MS = 200
        private const val DRAIN_LIMIT_BYTES = 64 * 1024

        /**
         * Binds the port and starts accepting. Port 0 picks a free port (see [port]). Throws an
         * IOException when the port is busy, which the supervisor treats as a failed start.
         */
        fun start(
            identity: DeviceIdentity,
            port: Int,
            limits: Limits = Limits(),
            log: (String) -> Unit = {}
        ): EsphomeServer {
            val socket = ServerSocket()
            try {
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(port))
            } catch (e: IOException) {
                socket.close()
                throw e
            }
            val server = EsphomeServer(socket, identity, limits, log)
            server.acceptThread.start()
            return server
        }
    }
}
