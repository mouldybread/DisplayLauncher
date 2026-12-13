package com.tpn.displaylauncher.esphome.protocol

/**
 * The base messages of the ESPHome native API: the hello, keep-alive, device identity and the
 * requests that start the entity list and the state stream. Ids, field numbers and limits are
 * from api.proto at the 2026.11.3 tag (see docs/design/esphome-protocol.md). The entity messages
 * are in EntityMessages.kt (CP3) and the service messages in ServiceMessages.kt (CP4).
 */
object MessageIds {
    const val HELLO_REQUEST = 1
    const val HELLO_RESPONSE = 2
    const val DISCONNECT_REQUEST = 5
    const val DISCONNECT_RESPONSE = 6
    const val PING_REQUEST = 7
    const val PING_RESPONSE = 8
    const val DEVICE_INFO_REQUEST = 9
    const val DEVICE_INFO_RESPONSE = 10
    const val LIST_ENTITIES_REQUEST = 11
    const val LIST_ENTITIES_DONE_RESPONSE = 19
    const val SUBSCRIBE_STATES_REQUEST = 20
    const val DEVICE_CAPABILITIES_REQUEST = 149
    const val DEVICE_CAPABILITIES_RESPONSE = 150
}

/**
 * The API version this server reports in its hello: the one ESPHome 2026.11.x reports (1.19). The
 * dev branch moved on to 1.20 after the 2026.11 beta was cut, so a server that follows 2026.11.3
 * says 1.19 and does not claim messages it does not have. See docs/design/esphome.md.
 */
object ApiVersion {
    const val MAJOR = 1
    const val MINOR = 19
}

interface Message {
    val type: Int
    fun encode(): ByteArray
}

/** A message id this server does not know. It is read and ignored, never sent. */
class UnknownMessage(override val type: Int) : Message {
    override fun encode(): ByteArray = ByteArray(0)
}

private fun requireMax(label: String, value: String, maxBytes: Int) {
    require(value.toByteArray(Charsets.UTF_8).size <= maxBytes) { "$label is longer than $maxBytes bytes" }
}

/** Fields: 1 client_info (string), 2 api_version_major, 3 api_version_minor, 4 outgoing_connection_target (bool, ignored). */
data class HelloRequest(
    val clientInfo: String,
    val apiVersionMajor: Int,
    val apiVersionMinor: Int
) : Message {
    override val type: Int = MessageIds.HELLO_REQUEST

    override fun encode(): ByteArray = ProtoWriter()
        .string(1, clientInfo, MAX_CLIENT_INFO_BYTES)
        .uint32(2, apiVersionMajor)
        .uint32(3, apiVersionMinor)
        .toByteArray()

    companion object {
        /** Our limit: api.proto sets none for this field. */
        const val MAX_CLIENT_INFO_BYTES = 1024

        fun decode(payload: ByteArray): HelloRequest {
            var info = ""
            var major = 0
            var minor = 0
            val reader = ProtoReader(payload)
            while (reader.nextField()) {
                when (reader.fieldNumber) {
                    1 -> info = reader.string(MAX_CLIENT_INFO_BYTES)
                    2 -> major = reader.uint32()
                    3 -> minor = reader.uint32()
                    else -> reader.skip()
                }
            }
            return HelloRequest(info, major, minor)
        }
    }
}

/**
 * Fields: 1 api_version_major, 2 api_version_minor, 3 server_info (string, at most 32 bytes),
 * 4 name (string, at most 31 bytes). The tag has no other field; the keepalive interval that
 * ESPHome added later is not sent.
 */
data class HelloResponse(
    val name: String,
    val serverInfo: String = "",
    val apiVersionMajor: Int = ApiVersion.MAJOR,
    val apiVersionMinor: Int = ApiVersion.MINOR
) : Message {
    init {
        require(name.isNotEmpty()) { "The device name is empty" }
        requireMax("name", name, MAX_NAME_BYTES)
        requireMax("serverInfo", serverInfo, MAX_SERVER_INFO_BYTES)
    }

    override val type: Int = MessageIds.HELLO_RESPONSE

    override fun encode(): ByteArray = ProtoWriter()
        .uint32(1, apiVersionMajor)
        .uint32(2, apiVersionMinor)
        .string(3, serverInfo, MAX_SERVER_INFO_BYTES)
        .string(4, name, MAX_NAME_BYTES)
        .toByteArray()

    companion object {
        const val MAX_NAME_BYTES = 31
        const val MAX_SERVER_INFO_BYTES = 32
    }
}

/** Field: 1 reason (0 unspecified, 1 provisioning closed). Either side may send it. */
data class DisconnectRequest(val reason: Int = 0) : Message {
    override val type: Int = MessageIds.DISCONNECT_REQUEST

    override fun encode(): ByteArray = ProtoWriter().uint32(1, reason).toByteArray()

    companion object {
        fun decode(payload: ByteArray): DisconnectRequest {
            var reason = 0
            val reader = ProtoReader(payload)
            while (reader.nextField()) {
                when (reader.fieldNumber) {
                    1 -> reason = reader.uint32()
                    else -> reader.skip()
                }
            }
            return DisconnectRequest(reason)
        }
    }
}

object DisconnectResponse : Message {
    override val type: Int = MessageIds.DISCONNECT_RESPONSE
    override fun encode(): ByteArray = ByteArray(0)
}

object PingRequest : Message {
    override val type: Int = MessageIds.PING_REQUEST
    override fun encode(): ByteArray = ByteArray(0)
}

object PingResponse : Message {
    override val type: Int = MessageIds.PING_RESPONSE
    override fun encode(): ByteArray = ByteArray(0)
}

object DeviceInfoRequest : Message {
    override val type: Int = MessageIds.DEVICE_INFO_REQUEST
    override fun encode(): ByteArray = ByteArray(0)
}

/**
 * The fields this server sends: 2 name (31), 3 mac_address (17, like AA:BB:CC:DD:EE:FF),
 * 4 esphome_version (32), 5 compilation_time (25), 6 model (127), 12 manufacturer (20),
 * 13 friendly_name (120), 19 api_encryption_supported. The limits are in bytes. Every other field
 * (uses_password, Bluetooth, voice, Z-Wave, areas, devices and so on) is never sent.
 */
data class DeviceInfoResponse(
    val name: String,
    val macAddress: String,
    val esphomeVersion: String,
    val compilationTime: String = "",
    val model: String = "",
    val manufacturer: String = "",
    val friendlyName: String = "",
    val apiEncryptionSupported: Boolean = false
) : Message {
    init {
        require(name.isNotEmpty()) { "The device name is empty" }
        require(MAC_FORMAT.matches(macAddress)) { "The MAC address must look like AA:BB:CC:DD:EE:FF" }
        requireMax("name", name, 31)
        requireMax("esphomeVersion", esphomeVersion, 32)
        requireMax("compilationTime", compilationTime, 25)
        requireMax("model", model, 127)
        requireMax("manufacturer", manufacturer, 20)
        requireMax("friendlyName", friendlyName, 120)
    }

    override val type: Int = MessageIds.DEVICE_INFO_RESPONSE

    override fun encode(): ByteArray = ProtoWriter()
        .string(2, name, 31)
        .string(3, macAddress, 17)
        .string(4, esphomeVersion, 32)
        .string(5, compilationTime, 25)
        .string(6, model, 127)
        .string(12, manufacturer, 20)
        .string(13, friendlyName, 120)
        .bool(19, apiEncryptionSupported)
        .toByteArray()

    companion object {
        private val MAC_FORMAT = Regex("[0-9A-F]{2}(:[0-9A-F]{2}){5}")
    }
}

object DeviceCapabilitiesRequest : Message {
    override val type: Int = MessageIds.DEVICE_CAPABILITIES_REQUEST
    override fun encode(): ByteArray = ByteArray(0)
}

/** Every field of this message is optional (Bluetooth, voice, Z-Wave, and so on); this server sends none. */
object DeviceCapabilitiesResponse : Message {
    override val type: Int = MessageIds.DEVICE_CAPABILITIES_RESPONSE
    override fun encode(): ByteArray = ByteArray(0)
}

object ListEntitiesRequest : Message {
    override val type: Int = MessageIds.LIST_ENTITIES_REQUEST
    override fun encode(): ByteArray = ByteArray(0)
}

object ListEntitiesDoneResponse : Message {
    override val type: Int = MessageIds.LIST_ENTITIES_DONE_RESPONSE
    override fun encode(): ByteArray = ByteArray(0)
}

object SubscribeStatesRequest : Message {
    override val type: Int = MessageIds.SUBSCRIBE_STATES_REQUEST
    override fun encode(): ByteArray = ByteArray(0)
}

/** Turns a frame into a message. A known id with a malformed payload is a [ProtocolException]. */
object MessageDecoder {
    fun decode(type: Int, payload: ByteArray): Message = when (type) {
        MessageIds.HELLO_REQUEST -> HelloRequest.decode(payload)
        MessageIds.DISCONNECT_REQUEST -> DisconnectRequest.decode(payload)
        MessageIds.DISCONNECT_RESPONSE -> empty(payload, DisconnectResponse)
        MessageIds.PING_REQUEST -> empty(payload, PingRequest)
        MessageIds.PING_RESPONSE -> empty(payload, PingResponse)
        MessageIds.DEVICE_INFO_REQUEST -> empty(payload, DeviceInfoRequest)
        MessageIds.LIST_ENTITIES_REQUEST -> empty(payload, ListEntitiesRequest)
        MessageIds.SUBSCRIBE_STATES_REQUEST -> empty(payload, SubscribeStatesRequest)
        MessageIds.DEVICE_CAPABILITIES_REQUEST -> empty(payload, DeviceCapabilitiesRequest)
        else -> EntityCommandDecoder.decode(type, payload)
            ?: ServiceMessageDecoder.decode(type, payload)
            ?: UnknownMessage(type)
    }

    /** An empty message ignores any fields it is sent, but they must still be well formed. */
    private fun empty(payload: ByteArray, message: Message): Message {
        val reader = ProtoReader(payload)
        while (reader.nextField()) reader.skip()
        return message
    }
}
