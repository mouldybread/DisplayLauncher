package com.tpn.displaylauncher.esphome.server

import com.tpn.displaylauncher.ManagedServer
import com.tpn.displaylauncher.esphome.DeviceIdentity
import com.tpn.displaylauncher.esphome.entities.AppListDigest
import com.tpn.displaylauncher.esphome.entities.AppListWatcher
import com.tpn.displaylauncher.esphome.entities.AppOptions
import com.tpn.displaylauncher.esphome.entities.CommandOutcome
import com.tpn.displaylauncher.esphome.entities.Entity
import com.tpn.displaylauncher.esphome.entities.EntityBackend
import com.tpn.displaylauncher.esphome.entities.EntityCatalog
import com.tpn.displaylauncher.esphome.entities.LauncherServices
import com.tpn.displaylauncher.esphome.entities.ServiceOutcome
import com.tpn.displaylauncher.esphome.entities.UserService
import com.tpn.displaylauncher.esphome.noise.NoiseHandshakeException
import com.tpn.displaylauncher.esphome.noise.NoiseKey
import com.tpn.displaylauncher.esphome.noise.NoiseResponder
import com.tpn.displaylauncher.esphome.noise.X25519
import com.tpn.displaylauncher.esphome.protocol.DeviceCapabilitiesRequest
import com.tpn.displaylauncher.esphome.protocol.DeviceCapabilitiesResponse
import com.tpn.displaylauncher.esphome.protocol.DeviceInfoRequest
import com.tpn.displaylauncher.esphome.protocol.DeviceInfoResponse
import com.tpn.displaylauncher.esphome.protocol.DisconnectRequest
import com.tpn.displaylauncher.esphome.protocol.DisconnectResponse
import com.tpn.displaylauncher.esphome.protocol.EntityCommand
import com.tpn.displaylauncher.esphome.protocol.ExecuteServiceRequest
import com.tpn.displaylauncher.esphome.protocol.HelloRequest
import com.tpn.displaylauncher.esphome.protocol.HelloResponse
import com.tpn.displaylauncher.esphome.protocol.ListEntitiesDoneResponse
import com.tpn.displaylauncher.esphome.protocol.ListEntitiesRequest
import com.tpn.displaylauncher.esphome.protocol.Message
import com.tpn.displaylauncher.esphome.protocol.MessageDecoder
import com.tpn.displaylauncher.esphome.protocol.PingRequest
import com.tpn.displaylauncher.esphome.protocol.PingResponse
import com.tpn.displaylauncher.esphome.protocol.PlainFrames
import com.tpn.displaylauncher.esphome.protocol.ProtocolException
import com.tpn.displaylauncher.esphome.protocol.SubscribeStatesRequest
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap

/**
 * The ESPHome native API server (CP2 to CP6 of #38). It has no Android types: what the entities and
 * the service read and do comes from an [EntityBackend], and with none the entity list is empty and
 * there is no service.
 *
 * A client must open with a hello. After that it can ask for the device info and the
 * capabilities, ping, list the entities, subscribe to states, send a command or a service call and
 * disconnect. A message with an id this server does not know is ignored, as ESPHome does.
 *
 * Encryption (CP6): the first byte of a connection says how it speaks. 0x01 is the Noise
 * handshake `Noise_NNpsk0_25519_ChaChaPoly_SHA256` with the key from [NoiseKeySource], and every
 * later message is encrypted. 0x00 is plaintext, served only when [Limits.allowPlaintext] is true
 * (debug builds and tests). When a key source is set, a client that speaks anything else gets
 * ESPHome's reject frame for a bad indicator byte and is closed: a plaintext client when plaintext
 * is not allowed, and a client that starts with any other byte (an HTTP request, say). A wrong
 * key, a hello or message that is too large, an empty or malformed handshake message all get the
 * reject frame with ESPHome's own text and the connection ends; the text says nothing more than
 * that. Without a key source there is no encryption and an encrypted client is closed without an
 * answer, as is a client of an unusable key (missing, all zero or the wrong size). The key is read
 * at the start of each handshake, never logged, and wiped from the array this server was given as
 * soon as the handshake has used it. [disconnectClients] closes every client at once, for a key
 * that was just replaced.
 *
 * Entities: a client gets the list that is current when it asks for it (the app list is read then,
 * not polled). After it subscribes it gets every state at once, and then a state again whenever it
 * changes. States are compared about every [Limits.statePollMs] and after each command. A command
 * is looked up in the list that client was given. There is no answer message for a command.
 *
 * App list changes (CP5): a client reads the entity list once, so it would keep an old select. While
 * at least one client is subscribed, about every [Limits.appCheckMs] the server reads the app list
 * and compares its digest with the one each subscribed client was given. A client with an old list
 * is sent a DisconnectRequest, which makes Home Assistant reconnect and read the new list; one that
 * has not answered after [CLOSE_GRACE_MS] is closed. [AppListWatcher] only acts on a list that has
 * been the same on two checks, and closes at most once per [Limits.closeIntervalMs], so many
 * installs in a row reconnect the client about once. A client that listed but has not subscribed
 * is left alone. The app list is not read when nobody is subscribed.
 *
 * Services: the list ends with the services, then the end marker. The services do not depend on
 * the client's entity list, so a call is accepted whether or not the client listed. A call for an
 * unknown key, with too many values or with a value the service does not accept is refused with no
 * side effect and the connection stays open; a call whose message is not valid closes it. There is
 * no answer message for a call.
 *
 * A client is closed, without being told why unless a reject frame is described above, when it:
 * sends anything but a hello first, sends a second hello, sends a frame that is not valid or too
 * large, sends a payload that is not valid for a message it knows, sends an encrypted frame that
 * does not authenticate or repeats one, goes silent for longer than the limits allow, or arrives
 * when [Limits.maxClients] are already connected. The timeouts are per read, so a client that sends
 * one byte at a time can hold a slot; with a few slots and a local network that is accepted. A
 * client that stops reading can hold up the state thread, and with it the states of the other
 * clients, until the system closes its connection; this is accepted for the same reason.
 *
 * When the server ends a connection it shuts down its own side first and reads what the client
 * still sends for up to 200 ms before it closes, so that a last frame is not lost to a reset.
 *
 * It is a [ManagedServer], so the service restarts it with a [com.tpn.displaylauncher.ServerSupervisor]:
 * [isAlive] turns false if the listener dies, and [start] throws when the port is busy. The log
 * never holds what a client sent, a key, an option text or a package name.
 */
class EsphomeServer private constructor(
    private val serverSocket: ServerSocket,
    private val identity: DeviceIdentity,
    private val limits: Limits,
    private val backend: EntityBackend?,
    private val noiseKey: NoiseKeySource?,
    private val log: (String) -> Unit
) : ManagedServer {

    data class Limits(
        val maxClients: Int = 4,
        /** Time allowed for each read until the hello has arrived. */
        val handshakeTimeoutMs: Int = 30_000,
        /** Time a client may be silent after the hello. Home Assistant pings every 20 seconds. */
        val idleTimeoutMs: Int = 120_000,
        /** Whether a client may talk in plaintext. Release builds set this to false. */
        val allowPlaintext: Boolean = true,
        /** How often the states are compared. */
        val statePollMs: Int = 1_000,
        /** How often the app list is read while a client is subscribed. */
        val appCheckMs: Int = 5_000,
        /** The shortest time between two closes caused by a change of the app list. */
        val closeIntervalMs: Long = AppListWatcher.DEFAULT_MIN_CLOSE_INTERVAL_MS
    )

    val port: Int get() = serverSocket.localPort

    /** How many clients have connected and are not yet closed. */
    val clientCount: Int get() = sessions.size

    private val services: List<UserService> = backend?.let { LauncherServices.build(it) } ?: emptyList()
    private val clients: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    private val sessions = ConcurrentHashMap<Socket, Session>()
    private val watcher = AppListWatcher(limits.closeIntervalMs)

    @Volatile
    private var stopped = false

    private val acceptThread = Thread({ acceptLoop() }, "esphome-accept").apply { isDaemon = true }
    private val stateThread = Thread({ stateLoop() }, "esphome-state").apply { isDaemon = true }

    override val isAlive: Boolean
        get() = !stopped && !serverSocket.isClosed && acceptThread.isAlive &&
            (backend == null || stateThread.isAlive)

    override fun stop() {
        stopped = true
        closeQuietly(serverSocket)
        stateThread.interrupt()
        for (socket in clientsSnapshot()) closeQuietly(socket)
        try {
            acceptThread.join(1000)
            if (backend != null) stateThread.join(1000)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /**
     * Closes every connected client at once, including one that is still in its handshake, and
     * returns how many there were. The server keeps listening. It is for a key that was just
     * replaced: save the new key first, then call this, so a client that comes back is held to the
     * new key.
     */
    fun disconnectClients(): Int {
        val connected = clientsSnapshot()
        for (socket in connected) closeQuietly(socket)
        return connected.size
    }

    /**
     * A copy of the connected clients. Not `clients.toList()`: for a collection of one, Kotlin reads
     * the size and then the first element, and a client thread that removes its socket in between
     * makes that throw NoSuchElementException. `ArrayList(clients)` copies with toArray(), which is
     * safe while the set changes.
     */
    private fun clientsSnapshot(): List<Socket> = ArrayList(clients)

    private fun sessionsSnapshot(): List<Session> = ArrayList(sessions.values)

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

    /** Compares the states of every subscribed client and sends what changed; every so often it checks the app list. */
    private fun stateLoop() {
        val checkEveryNanos = limits.appCheckMs * 1_000_000L
        var nextAppCheck = System.nanoTime() + checkEveryNanos
        while (!stopped) {
            try {
                Thread.sleep(limits.statePollMs.toLong())
            } catch (e: InterruptedException) {
                return
            }
            for (session in sessionsSnapshot()) session.publishQuietly()
            if (System.nanoTime() >= nextAppCheck) {
                nextAppCheck = System.nanoTime() + checkEveryNanos
                checkAppListQuietly()
            }
        }
    }

    /** A failure of the check is logged and never stops the state thread. */
    private fun checkAppListQuietly() {
        try {
            checkAppList()
        } catch (e: RuntimeException) {
            log("The app list check failed: ${e.javaClass.simpleName}")
        }
    }

    private fun checkAppList() {
        val backend = backend ?: return
        val given = HashMap<Session, String>()
        for (session in sessionsSnapshot()) {
            val digest = session.subscribedDigest()
            if (digest != null) given[session] = digest
        }
        if (given.isEmpty()) return
        val current = AppListDigest.of(AppOptions.build(backend.apps()))
        val stale = watcher.staleClients(current, given)
        // Logged before the clients are asked: a client answers at once, and whoever watches the log
        // for the decision must not have to wait for the last one to be written to.
        if (stale.isNotEmpty()) log("The app list changed: ${stale.size} client(s) were asked to reconnect")
        for (session in stale) session.askToReconnect()
    }

    private fun serve(socket: Socket) {
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = limits.handshakeTimeoutMs
            val input = PushbackInputStream(socket.getInputStream(), 1)
            val first = input.read()
            if (first == -1) return
            input.unread(first)

            val transport: FrameTransport = when {
                first == PlainFrames.INDICATOR -> {
                    if (!limits.allowPlaintext) {
                        // With a key, a plaintext client is told what ESPHome tells it, then closed.
                        if (noiseKey != null) sendReject(socket, NoiseFrames.REJECT_BAD_INDICATOR)
                        log("A client was closed: plaintext is not allowed")
                        return
                    }
                    PlainTransport(input)
                }
                first == NoiseFrames.INDICATOR && noiseKey != null ->
                    noiseHandshake(socket, input, noiseKey) ?: return
                else -> {
                    // Any other byte, or Noise when there is no key to answer it with. ESPHome with a
                    // key rejects every indicator that is not 0x01; without a key there is nothing to say.
                    if (noiseKey != null) sendReject(socket, NoiseFrames.REJECT_BAD_INDICATOR)
                    log("A client was closed: it did not start with a plaintext frame")
                    return
                }
            }

            val session = Session(socket, transport)
            sessions[socket] = session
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
                val frame = transport.read() ?: break
                val message = MessageDecoder.decode(frame.type, frame.payload)
                if (!ready) {
                    if (message !is HelloRequest) {
                        log("A client was closed: it did not start with a hello")
                        break
                    }
                    session.send(HelloResponse(name = identity.name, serverInfo = identity.esphomeVersion))
                    ready = true
                    socket.soTimeout = limits.idleTimeoutMs
                    continue
                }
                if (!handle(message, session, info)) break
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
            sessions.remove(socket)
            clients.remove(socket)
            drainAndClose(socket)
        }
    }

    /**
     * The Noise handshake as the responder, in ESPHome's order: the client's hello, our hello with
     * the name and MAC address, the client's handshake message, our answer. Returns the transport
     * for the encrypted connection, or null when the client was refused or closed (already
     * answered and logged). Every size is checked before the bytes are read.
     */
    private fun noiseHandshake(socket: Socket, input: InputStream, source: NoiseKeySource): FrameTransport? {
        val out = socket.getOutputStream()
        val key = source.key()
        if (key == null) {
            log("A client was closed: there is no key")
            return null
        }
        if (key.size != NoiseKey.BYTES || X25519.isAllZero(key)) {
            key.fill(0)
            log("A client was closed: the encryption key is not usable")
            return null
        }
        try {
            val hello = readHandshakeFrame(input)
            val responder = try {
                NoiseResponder(key, hello)
            } finally {
                key.fill(0)
            }
            out.write(NoiseFrames.serverHello(identity.name, identity.macAddress))
            out.flush()

            val frame = readHandshakeFrame(input)
            if (frame.isEmpty()) throw HandshakeRejected(NoiseFrames.REJECT_EMPTY)
            if (frame[0].toInt() != NoiseFrames.STATUS_OK) throw HandshakeRejected(NoiseFrames.REJECT_BAD_STATUS)
            responder.readMessage(frame.copyOfRange(1, frame.size))
            val answer = responder.writeMessage()
            out.write(NoiseFrames.frame(byteArrayOf(NoiseFrames.STATUS_OK.toByte()) + answer))
            out.flush()
            return NoiseFrameTransport(input, responder.split())
        } catch (e: HandshakeRejected) {
            key.fill(0)
            sendReject(socket, e.text)
            log("A client was closed: its handshake was refused")
            return null
        } catch (e: NoiseHandshakeException) {
            val text = when (e.reason) {
                NoiseHandshakeException.Reason.MAC_FAILURE -> NoiseFrames.REJECT_MAC_FAILURE
                NoiseHandshakeException.Reason.BAD_MESSAGE,
                NoiseHandshakeException.Reason.BAD_KEY_EXCHANGE -> NoiseFrames.REJECT_HANDSHAKE_ERROR
            }
            sendReject(socket, text)
            log("A client was closed: its handshake failed (${e.reason.name.lowercase()})")
            return null
        } finally {
            key.fill(0)
        }
    }

    /** One handshake frame: the indicator, the size (at most 128) and that many bytes. */
    private fun readHandshakeFrame(input: InputStream): ByteArray {
        val indicator = input.read()
        if (indicator == -1) throw ProtocolException("Frame is cut short")
        if (indicator != NoiseFrames.INDICATOR) throw HandshakeRejected(NoiseFrames.REJECT_BAD_INDICATOR)
        val size = NoiseFrames.readSize(input)
        if (size > NoiseFrames.MAX_HANDSHAKE_BYTES) throw HandshakeRejected(NoiseFrames.REJECT_BAD_PACKET_LEN)
        return NoiseFrames.readFully(input, size)
    }

    /** Best effort: the reject text is a help for the client and not a step of the protocol. */
    private fun sendReject(socket: Socket, text: String) {
        try {
            val out = socket.getOutputStream()
            out.write(NoiseFrames.reject(text))
            out.flush()
        } catch (e: IOException) {
            // The client has gone.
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
    private fun handle(message: Message, session: Session, info: DeviceInfoResponse): Boolean {
        when (message) {
            is HelloRequest -> return false
            is PingRequest -> session.send(PingResponse)
            is DeviceInfoRequest -> session.send(info)
            is DeviceCapabilitiesRequest -> session.send(DeviceCapabilitiesResponse)
            is ListEntitiesRequest -> session.listEntities()
            is SubscribeStatesRequest -> session.subscribe()
            is EntityCommand -> session.command(message)
            is ExecuteServiceRequest -> callService(message)
            is DisconnectRequest -> {
                session.send(DisconnectResponse)
                return false
            }
            is DisconnectResponse -> return false
            else -> {
                // A ping answer, or an id this server does not know.
            }
        }
        return true
    }

    /** Runs a service call. A call nothing accepts is refused, with no side effect. */
    private fun callService(request: ExecuteServiceRequest) {
        val outcome = services.firstOrNull { it.key == request.key }?.execute(request) ?: ServiceOutcome.REFUSED
        log("A service call was handled: ${outcome.name.lowercase()}")
    }

    /**
     * One connected client. The client's own thread and the state thread both write to its socket,
     * so every write, and every read or change of the list and the sent states, holds [lock]. An
     * encrypted message is made and written under the same lock, so the counters of the cipher and
     * the order on the wire agree.
     */
    private inner class Session(private val socket: Socket, private val transport: FrameTransport) {
        private val out = socket.getOutputStream()
        private val lock = Any()
        private var entities: List<Entity> = emptyList()
        private var subscribed = false
        private val lastSent = HashMap<Int, ByteArray>()

        /** The digest of the app list this client was last given, or null before it has listed. */
        private var listedDigest: String? = null

        /** Set when the client was asked to reconnect; it gets no more states. */
        private var closingSince: Long? = null

        fun send(message: Message) = synchronized(lock) { write(message) }

        private fun write(message: Message) {
            out.write(transport.encode(message.type, message.encode()))
            out.flush()
        }

        /** Sends the entity list that is current now, then the services, then the end marker. */
        fun listEntities() {
            val built = backend?.let { EntityCatalog(it).build() }
            if (built != null && built.appListCut) log("The app list was cut to fit one frame")
            synchronized(lock) {
                entities = built?.entities ?: emptyList()
                listedDigest = built?.appDigest
                lastSent.clear()
                for (entity in entities) write(entity.info())
                for (service in services) write(service.info())
                write(ListEntitiesDoneResponse)
            }
        }

        /** Sends every state now and from then on whenever one changes. */
        fun subscribe() = synchronized(lock) {
            subscribed = true
            lastSent.clear()
            publishLocked()
        }

        /**
         * The digest of the list this client holds, for a client that has listed, subscribed and
         * has not been asked to reconnect. Any other client is not checked.
         */
        fun subscribedDigest(): String? = synchronized(lock) {
            if (subscribed && closingSince == null) listedDigest else null
        }

        /** Sends a DisconnectRequest. The client answers and closes; [publishQuietly] closes it if it does not. */
        fun askToReconnect() {
            try {
                synchronized(lock) {
                    if (closingSince != null) return
                    closingSince = System.nanoTime()
                    write(DisconnectRequest())
                }
            } catch (e: IOException) {
                closeQuietly(socket)
            }
        }

        fun command(message: EntityCommand) {
            val entity = synchronized(lock) { entities.firstOrNull { it.key == message.key } }
            val outcome = entity?.command(message) ?: CommandOutcome.IGNORED
            log("A command was handled: ${outcome.name.lowercase()}")
            publish()
        }

        fun publish() = synchronized(lock) { publishLocked() }

        /** The state thread's entry: a failure closes this client and never stops the thread. */
        fun publishQuietly() {
            try {
                if (closeGraceOver()) {
                    closeQuietly(socket)
                    return
                }
                publish()
            } catch (e: IOException) {
                closeQuietly(socket)
            } catch (e: RuntimeException) {
                log("A client was closed after an error: ${e.javaClass.simpleName}")
                closeQuietly(socket)
            }
        }

        private fun closeGraceOver(): Boolean = synchronized(lock) {
            val since = closingSince
            since != null && System.nanoTime() - since > CLOSE_GRACE_MS * 1_000_000L
        }

        private fun publishLocked() {
            if (!subscribed || closingSince != null) return
            for (entity in entities) {
                val message = entity.state() ?: continue
                val bytes = message.encode()
                val before = lastSent[entity.key]
                if (before == null || !before.contentEquals(bytes)) {
                    write(message)
                    lastSent[entity.key] = bytes
                }
            }
        }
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

        /** How long a client has to answer a DisconnectRequest before the server closes it. */
        const val CLOSE_GRACE_MS = 2_000L

        /**
         * Binds the port and starts accepting. Port 0 picks a free port (see [port]). Throws an
         * IOException when the port is busy, which the supervisor treats as a failed start. With no
         * [backend] the entity list is empty and there is no service. With no [noiseKey] there is no
         * encryption: only plaintext clients are served, and only when [Limits.allowPlaintext] is true.
         */
        fun start(
            identity: DeviceIdentity,
            port: Int,
            limits: Limits = Limits(),
            backend: EntityBackend? = null,
            noiseKey: NoiseKeySource? = null,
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
            val server = EsphomeServer(socket, identity, limits, backend, noiseKey, log)
            server.acceptThread.start()
            if (backend != null) server.stateThread.start()
            return server
        }
    }
}
