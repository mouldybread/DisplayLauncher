package com.tpn.displaylauncher.esphome.protocol

/**
 * The user-defined service messages of the ESPHome native API (CP4 of #38). Ids and field numbers
 * are the ones in api.proto at the 2026.11.3 tag, as Stream Viewer's CP4 uses them. ESPHome calls
 * these "actions" in newer text; the messages are the same.
 *
 * Not built: ExecuteServiceResponse (id 131). It answers a call only when the service says it
 * supports a response, and this app's service does not, so a client never asks for one.
 */
object ServiceMessageIds {
    const val LIST_SERVICES = 41
    const val EXECUTE_SERVICE = 42
}

/** The argument types the app offers. The protocol also has four array types (4 to 7); they are not offered. */
enum class ServiceArgType(val id: Int) {
    BOOL(0),
    INT(1),
    FLOAT(2),
    STRING(3)
}

/** Whether a service answers with data. The app only uses [NONE]. */
enum class SupportsResponseType(val id: Int) {
    NONE(0),
    OPTIONAL(1),
    ONLY(2),
    STATUS(100)
}

/** Most arguments a service may have, listed or called. This is our limit; the protocol has none. */
const val MAX_SERVICE_ARGS = 8

private const val MAX_SERVICE_NAME_BYTES = 120
private const val MAX_SERVICE_TEXT_BYTES = 255
private const val MAX_ARGUMENT_MESSAGE_BYTES = 1024

/**
 * One argument in a service listing. Fields: 1 name, 2 type, 3 description, 4 example, 5 optional
 * (advisory: a call still carries every argument), 6 default_value (always text, empty for none).
 */
data class ServiceArgument(
    val name: String,
    val type: ServiceArgType,
    val description: String = "",
    val example: String = "",
    val optional: Boolean = false,
    val defaultValue: String = ""
) {
    init {
        require(name.isNotEmpty()) { "The argument name is empty" }
    }

    fun encode(): ByteArray = ProtoWriter()
        .string(1, name, MAX_SERVICE_NAME_BYTES)
        .uint32(2, type.id)
        .string(3, description, MAX_SERVICE_TEXT_BYTES)
        .string(4, example, MAX_SERVICE_TEXT_BYTES)
        .bool(5, optional)
        .string(6, defaultValue, MAX_SERVICE_TEXT_BYTES)
        .toByteArray()
}

/** Fields: 1 name, 2 key (fixed32), 3 args (repeated), 4 supports_response, 5 description. */
data class ListEntitiesServicesResponse(
    val name: String,
    val key: Int,
    val args: List<ServiceArgument> = emptyList(),
    val supportsResponse: SupportsResponseType = SupportsResponseType.NONE,
    val description: String = ""
) : Message {
    init {
        require(name.isNotEmpty()) { "The service name is empty" }
        require(args.size <= MAX_SERVICE_ARGS) { "A service has at most $MAX_SERVICE_ARGS arguments" }
    }

    override val type: Int = ServiceMessageIds.LIST_SERVICES

    override fun encode(): ByteArray {
        val writer = ProtoWriter()
            .string(1, name, MAX_SERVICE_NAME_BYTES)
            .fixed32(2, key)
        for (arg in args) writer.element(3, arg.encode(), MAX_ARGUMENT_MESSAGE_BYTES)
        return writer
            .uint32(4, supportsResponse.id)
            .string(5, description, MAX_SERVICE_TEXT_BYTES)
            .toByteArray()
    }
}

/**
 * One value in a service call. Fields: 1 bool_, 2 legacy_int (old clients; ignored), 3 float_,
 * 4 string_, 5 int_ (sint32). Arrays (6 to 9) are skipped: no service takes one. Like any proto3
 * message, a value of zero, false or empty text is not on the wire, so an argument can be an empty
 * element.
 */
data class ExecuteServiceArgument(
    val boolValue: Boolean = false,
    val intValue: Int = 0,
    val floatValue: Float = 0f,
    val stringValue: String = ""
) {
    fun encode(): ByteArray = ProtoWriter()
        .bool(1, boolValue)
        .float(3, floatValue)
        .string(4, stringValue, MAX_SERVICE_TEXT_BYTES)
        .sint32(5, intValue)
        .toByteArray()

    companion object {
        fun decode(payload: ByteArray): ExecuteServiceArgument {
            var boolValue = false
            var intValue = 0
            var floatValue = 0f
            var stringValue = ""
            val reader = ProtoReader(payload)
            while (reader.nextField()) {
                when (reader.fieldNumber) {
                    1 -> boolValue = reader.bool()
                    3 -> floatValue = Float.fromBits(reader.fixed32())
                    4 -> stringValue = reader.string(MAX_SERVICE_TEXT_BYTES)
                    5 -> {
                        val raw = reader.uint32()
                        intValue = (raw ushr 1) xor -(raw and 1)
                    }
                    else -> reader.skip()
                }
            }
            return ExecuteServiceArgument(boolValue, intValue, floatValue, stringValue)
        }
    }
}

/**
 * A call from the client. Fields: 1 key (fixed32), 2 args (repeated, in the order of the listing),
 * 3 call_id, 4 return_response. At most [MAX_SERVICE_ARGS] arguments; more is not valid.
 */
data class ExecuteServiceRequest(
    val key: Int,
    val args: List<ExecuteServiceArgument> = emptyList(),
    val callId: Int = 0,
    val returnResponse: Boolean = false
) : Message {
    override val type: Int = ServiceMessageIds.EXECUTE_SERVICE

    override fun encode(): ByteArray {
        val writer = ProtoWriter().fixed32(1, key)
        for (arg in args) writer.element(2, arg.encode(), MAX_ARGUMENT_MESSAGE_BYTES)
        return writer.uint32(3, callId).bool(4, returnResponse).toByteArray()
    }

    companion object {
        fun decode(payload: ByteArray): ExecuteServiceRequest {
            var key = 0
            val args = ArrayList<ExecuteServiceArgument>()
            var callId = 0
            var returnResponse = false
            val reader = ProtoReader(payload)
            while (reader.nextField()) {
                when (reader.fieldNumber) {
                    1 -> key = reader.fixed32()
                    2 -> {
                        if (args.size >= MAX_SERVICE_ARGS) throw ProtocolException("Too many service arguments")
                        args.add(ExecuteServiceArgument.decode(reader.bytes(MAX_ARGUMENT_MESSAGE_BYTES)))
                    }
                    3 -> callId = reader.uint32()
                    4 -> returnResponse = reader.bool()
                    else -> reader.skip()
                }
            }
            return ExecuteServiceRequest(key, args, callId, returnResponse)
        }
    }
}

/** Reads the service call a client may send. Any other id gives null. */
object ServiceMessageDecoder {
    fun decode(type: Int, payload: ByteArray): ExecuteServiceRequest? =
        if (type == ServiceMessageIds.EXECUTE_SERVICE) ExecuteServiceRequest.decode(payload) else null
}
