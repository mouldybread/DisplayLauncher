package com.tpn.displaylauncher.esphome.server

import com.tpn.displaylauncher.esphome.noise.NoiseCiphers
import com.tpn.displaylauncher.esphome.noise.NoiseFrameReader
import com.tpn.displaylauncher.esphome.noise.NoiseFrames
import com.tpn.displaylauncher.esphome.noise.NoiseTestInitiator
import com.tpn.displaylauncher.esphome.protocol.Frame
import com.tpn.displaylauncher.esphome.protocol.Message
import java.io.IOException
import java.net.Socket
import java.net.SocketException

/**
 * A Noise client for tests, over a real socket. It follows the order ESPHome clients use: the
 * hello frame, the server hello, the handshake frame, the answer, then encrypted messages. Each
 * step can also be done by hand, to send something that is not valid.
 */
class NoiseTestClient(
    port: Int,
    private val psk: ByteArray,
    private val hello: ByteArray = ByteArray(0),
    private val ephemeral: ByteArray = ByteArray(32) { (it + 1).toByte() }
) {
    val socket: Socket = Socket("127.0.0.1", port).apply { soTimeout = 5000 }
    private val input = socket.getInputStream()
    private val output = socket.getOutputStream()
    private val frames = NoiseFrameReader(input)
    private val initiator = NoiseTestInitiator(psk, hello, ephemeral)
    private var ciphers: NoiseCiphers? = null

    /** The name and the MAC address in the server hello. */
    var serverName: String = ""
        private set
    var serverMac: String = ""
        private set

    fun writeRaw(bytes: ByteArray) {
        output.write(bytes)
        output.flush()
    }

    fun sendHello() = writeRaw(NoiseFrames.frame(hello))

    /** The body of the next frame, or null when the server closed the connection. */
    fun readBody(maxBytes: Int = 65535): ByteArray? = try {
        frames.read(maxBytes)
    } catch (e: SocketException) {
        null
    }

    fun readServerHello() {
        val body = checkNotNull(readBody()) { "The server closed the connection" }
        check(body.isNotEmpty() && body[0].toInt() == 1) { "Not a server hello" }
        val first = body.indexOf(0, 1)
        val second = body.indexOf(0, first + 1)
        serverName = String(body, 1, first - 1, Charsets.UTF_8)
        serverMac = String(body, first + 1, second - first - 1, Charsets.US_ASCII)
    }

    private fun ByteArray.indexOf(value: Int, from: Int): Int {
        for (i in from until size) if (this[i].toInt() == value) return i
        return -1
    }

    fun sendHandshake() = writeRaw(NoiseFrames.frame(byteArrayOf(0) + initiator.firstMessage()))

    /** Does the whole handshake. Fails the test if the server rejects it. */
    fun handshake(): NoiseTestClient {
        sendHello()
        readServerHello()
        sendHandshake()
        val body = checkNotNull(readBody()) { "The server closed the connection" }
        check(body.isNotEmpty() && body[0].toInt() == 0) { "The handshake was rejected" }
        ciphers = checkNotNull(initiator.finish(body.copyOfRange(1, body.size))) { "The answer did not authenticate" }
        return this
    }

    fun send(message: Message) = sendRaw(message.type, message.encode())

    fun sendRaw(type: Int, payload: ByteArray) {
        val plain = ByteArray(4 + payload.size)
        plain[0] = (type ushr 8).toByte()
        plain[1] = type.toByte()
        plain[2] = (payload.size ushr 8).toByte()
        plain[3] = payload.size.toByte()
        System.arraycopy(payload, 0, plain, 4, payload.size)
        writeRaw(NoiseFrames.frame(checkNotNull(ciphers).send.encrypt(plain)))
    }

    /** The next message. A closed connection is a failure. */
    fun read(): Frame = readOrNull() ?: throw AssertionError("The server closed the connection")

    /** The next message, or null when the server closed the connection. A timeout is a failure. */
    fun readOrNull(): Frame? {
        val body = readBody() ?: return null
        val plain = checkNotNull(checkNotNull(ciphers).receive.decrypt(body)) { "A frame did not authenticate" }
        val type = ((plain[0].toInt() and 0xFF) shl 8) or (plain[1].toInt() and 0xFF)
        val length = ((plain[2].toInt() and 0xFF) shl 8) or (plain[3].toInt() and 0xFF)
        return Frame(type, plain.copyOfRange(4, 4 + length))
    }

    /** Everything the server still sends until it closes the connection. */
    fun readUntilClosed(): ByteArray = try {
        input.readBytes()
    } catch (e: SocketException) {
        ByteArray(0)
    }

    fun close() {
        try {
            socket.close()
        } catch (e: IOException) {
            // Already closed.
        }
    }
}
