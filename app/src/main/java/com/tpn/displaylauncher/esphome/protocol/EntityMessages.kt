package com.tpn.displaylauncher.esphome.protocol

/**
 * The entity messages of the ESPHome native API (CP3 of #38): the list, state and command messages
 * of the two entity kinds this app offers, a binary sensor and a select. Ids and field numbers are
 * the ones in api.proto at the 2026.11.3 tag (the same ones Stream Viewer's CP3 uses). The
 * device_id fields are for sub-devices; this server has none, so they are never sent and are
 * ignored when read.
 */
object EntityMessageIds {
    const val LIST_BINARY_SENSOR = 12
    const val BINARY_SENSOR_STATE = 21
    const val LIST_SELECT = 52
    const val SELECT_STATE = 53
    const val SELECT_COMMAND = 54
}

enum class EntityCategory(val id: Int) {
    NONE(0),
    CONFIG(1),
    DIAGNOSTIC(2)
}

/** Longest select option or select value this server writes or accepts. The protocol sets no limit; this is ours. */
const val MAX_TEXT_VALUE_BYTES = 255

private const val MAX_NAME_BYTES = 120
private const val MAX_ICON_BYTES = 63
private const val MAX_DEVICE_CLASS_BYTES = 47

/** The fields every entity list message starts with (1 object_id, 2 key, 3 name) and the common ones. */
data class EntityHeader(
    val objectId: String,
    val key: Int,
    val name: String,
    val category: EntityCategory = EntityCategory.NONE,
    val icon: String = "",
    val disabledByDefault: Boolean = false
) {
    init {
        require(objectId.isNotEmpty()) { "The object id is empty" }
        require(name.isNotEmpty()) { "The name is empty" }
        require(objectId.toByteArray(Charsets.UTF_8).size <= MAX_NAME_BYTES) { "The object id is too long" }
        require(name.toByteArray(Charsets.UTF_8).size <= MAX_NAME_BYTES) { "The name is too long" }
    }
}

private fun ProtoWriter.entityStart(header: EntityHeader): ProtoWriter =
    string(1, header.objectId, MAX_NAME_BYTES)
        .fixed32(2, header.key)
        .string(3, header.name, MAX_NAME_BYTES)

/** Fields: 1 object_id, 2 key, 3 name, 5 device_class, 6 is_status_binary_sensor, 7 disabled_by_default, 8 icon, 9 entity_category. */
data class ListEntitiesBinarySensorResponse(
    val header: EntityHeader,
    val deviceClass: String = "",
    val isStatusBinarySensor: Boolean = false
) : Message {
    override val type: Int = EntityMessageIds.LIST_BINARY_SENSOR

    override fun encode(): ByteArray = ProtoWriter()
        .entityStart(header)
        .string(5, deviceClass, MAX_DEVICE_CLASS_BYTES)
        .bool(6, isStatusBinarySensor)
        .bool(7, header.disabledByDefault)
        .string(8, header.icon, MAX_ICON_BYTES)
        .uint32(9, header.category.id)
        .toByteArray()
}

/** Fields: 1 object_id, 2 key, 3 name, 5 icon, 6 options (repeated string), 7 disabled_by_default, 8 entity_category. */
data class ListEntitiesSelectResponse(
    val header: EntityHeader,
    val options: List<String>
) : Message {
    init {
        require(options.all { it.isNotEmpty() }) { "A select option is empty" }
        require(options.all { it.toByteArray(Charsets.UTF_8).size <= MAX_TEXT_VALUE_BYTES }) {
            "A select option is longer than $MAX_TEXT_VALUE_BYTES bytes"
        }
    }

    override val type: Int = EntityMessageIds.LIST_SELECT

    override fun encode(): ByteArray {
        val writer = ProtoWriter()
            .entityStart(header)
            .string(5, header.icon, MAX_ICON_BYTES)
        for (option in options) writer.string(6, option, MAX_TEXT_VALUE_BYTES)
        return writer
            .bool(7, header.disabledByDefault)
            .uint32(8, header.category.id)
            .toByteArray()
    }
}

/** Fields: 1 key, 2 state, 3 missing_state. (Field 4, device_id, is not sent.) */
data class BinarySensorStateResponse(
    val key: Int,
    val state: Boolean,
    val missingState: Boolean = false
) : Message {
    override val type: Int = EntityMessageIds.BINARY_SENSOR_STATE

    override fun encode(): ByteArray = ProtoWriter()
        .fixed32(1, key)
        .bool(2, state)
        .bool(3, missingState)
        .toByteArray()
}

/** Fields: 1 key, 2 state (string), 3 missing_state. (Field 4, device_id, is not sent.) */
data class SelectStateResponse(
    val key: Int,
    val state: String,
    val missingState: Boolean = false
) : Message {
    override val type: Int = EntityMessageIds.SELECT_STATE

    override fun encode(): ByteArray = ProtoWriter()
        .fixed32(1, key)
        .string(2, state, MAX_TEXT_VALUE_BYTES)
        .bool(3, missingState)
        .toByteArray()
}

/** A command from the client for one entity, found by its key. */
interface EntityCommand : Message {
    val key: Int
}

/** Fields: 1 key, 2 state (string, at most [MAX_TEXT_VALUE_BYTES] bytes), 3 device_id (ignored). */
data class SelectCommandRequest(override val key: Int, val state: String) : EntityCommand {
    override val type: Int = EntityMessageIds.SELECT_COMMAND

    override fun encode(): ByteArray = ProtoWriter().fixed32(1, key).string(2, state, MAX_TEXT_VALUE_BYTES).toByteArray()

    companion object {
        fun decode(payload: ByteArray): SelectCommandRequest {
            var key = 0
            var state = ""
            val reader = ProtoReader(payload)
            while (reader.nextField()) {
                when (reader.fieldNumber) {
                    1 -> key = reader.fixed32()
                    2 -> state = reader.string(MAX_TEXT_VALUE_BYTES)
                    3 -> reader.uint32()
                    else -> reader.skip()
                }
            }
            return SelectCommandRequest(key, state)
        }
    }
}

/** Reads the commands a client may send for an entity. Any other id gives null. */
object EntityCommandDecoder {
    fun decode(type: Int, payload: ByteArray): EntityCommand? = when (type) {
        EntityMessageIds.SELECT_COMMAND -> SelectCommandRequest.decode(payload)
        else -> null
    }
}
