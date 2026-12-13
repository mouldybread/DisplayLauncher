package com.tpn.displaylauncher.esphome.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EntityMessagesTest {
    private val key = 0x11223344
    private val keyBytes = bytes(0x44, 0x33, 0x22, 0x11)

    private fun ascii(text: String): ByteArray = text.toByteArray(Charsets.US_ASCII)

    @Test
    fun `the ids are the ones in api proto at the 2026 11 3 tag`() {
        assertEquals(12, EntityMessageIds.LIST_BINARY_SENSOR)
        assertEquals(21, EntityMessageIds.BINARY_SENSOR_STATE)
        assertEquals(52, EntityMessageIds.LIST_SELECT)
        assertEquals(53, EntityMessageIds.SELECT_STATE)
        assertEquals(54, EntityMessageIds.SELECT_COMMAND)
    }

    @Test
    fun `every message reports its own id`() {
        val header = EntityHeader("x", key, "X")
        assertEquals(EntityMessageIds.LIST_BINARY_SENSOR, ListEntitiesBinarySensorResponse(header).type)
        assertEquals(EntityMessageIds.LIST_SELECT, ListEntitiesSelectResponse(header, listOf("A")).type)
        assertEquals(EntityMessageIds.BINARY_SENSOR_STATE, BinarySensorStateResponse(key, true).type)
        assertEquals(EntityMessageIds.SELECT_STATE, SelectStateResponse(key, "A").type)
        assertEquals(EntityMessageIds.SELECT_COMMAND, SelectCommandRequest(key, "A").type)
    }

    @Test
    fun `a binary sensor is listed with the fields of the tag`() {
        val header = EntityHeader("remote_install", key, "Remote install", EntityCategory.DIAGNOSTIC)
        val expected = bytes(0x0A, 0x0E) + ascii("remote_install") +
            bytes(0x15) + keyBytes +
            bytes(0x1A, 0x0E) + ascii("Remote install") +
            bytes(0x48, 0x02)
        assertArrayEquals(expected, ListEntitiesBinarySensorResponse(header).encode())
    }

    @Test
    fun `a select is listed with its options in order`() {
        val header = EntityHeader("launch_app", key, "Launch app")
        val expected = bytes(0x0A, 0x0A) + ascii("launch_app") +
            bytes(0x15) + keyBytes +
            bytes(0x1A, 0x0A) + ascii("Launch app") +
            bytes(0x32, 0x01, 0x41, 0x32, 0x01, 0x42)
        assertArrayEquals(expected, ListEntitiesSelectResponse(header, listOf("A", "B")).encode())
    }

    @Test
    fun `a select with a config category and an icon writes both`() {
        val header = EntityHeader("s", key, "S", EntityCategory.CONFIG, icon = "mdi:apps")
        val expected = bytes(0x0A, 0x01, 0x73) +
            bytes(0x15) + keyBytes +
            bytes(0x1A, 0x01, 0x53) +
            bytes(0x2A, 0x08) + ascii("mdi:apps") +
            bytes(0x32, 0x01, 0x41) +
            bytes(0x40, 0x01)
        assertArrayEquals(expected, ListEntitiesSelectResponse(header, listOf("A")).encode())
    }

    @Test
    fun `a binary sensor state is the key and the flag`() {
        assertArrayEquals(bytes(0x0D) + keyBytes + bytes(0x10, 0x01), BinarySensorStateResponse(key, true).encode())
        assertArrayEquals(bytes(0x0D) + keyBytes, BinarySensorStateResponse(key, false).encode())
        assertArrayEquals(
            bytes(0x0D) + keyBytes + bytes(0x18, 0x01),
            BinarySensorStateResponse(key, false, missingState = true).encode()
        )
    }

    @Test
    fun `a select state is the key, the text and the missing flag`() {
        assertArrayEquals(
            bytes(0x0D) + keyBytes + bytes(0x18, 0x01),
            SelectStateResponse(key, "", missingState = true).encode()
        )
        assertArrayEquals(
            bytes(0x0D) + keyBytes + bytes(0x12, 0x04) + ascii("Beta"),
            SelectStateResponse(key, "Beta").encode()
        )
    }

    @Test
    fun `a select command is read, and the device id and unknown fields are ignored`() {
        val payload = bytes(0x0D) + keyBytes + bytes(0x12, 0x04) + ascii("Beta") + bytes(0x18, 0x07) + bytes(0x78, 0x01)
        val expected = SelectCommandRequest(key, "Beta")
        assertEquals(expected, SelectCommandRequest.decode(payload))
        assertEquals(expected, MessageDecoder.decode(EntityMessageIds.SELECT_COMMAND, payload))
    }

    @Test
    fun `a select command survives a round trip`() {
        val command = SelectCommandRequest(-5, "Name (a.b)")
        assertEquals(command, MessageDecoder.decode(command.type, command.encode()))
    }

    @Test
    fun `a select command with a bad payload is refused`() {
        expectProtocolError { SelectCommandRequest.decode(bytes(0x08, 0x01)) }
        expectProtocolError { SelectCommandRequest.decode(bytes(0x0D, 0x44, 0x33)) }
        val tooLong = ProtoWriter().fixed32(1, key).string(2, "x".repeat(256), 1000).toByteArray()
        expectProtocolError { SelectCommandRequest.decode(tooLong) }
        val notUtf8 = bytes(0x0D) + keyBytes + bytes(0x12, 0x02) + byteArrayOf(0xC3.toByte(), 0x28)
        expectProtocolError { SelectCommandRequest.decode(notUtf8) }
    }

    @Test
    fun `the messages the server only sends have no decoder`() {
        for (type in listOf(
            EntityMessageIds.LIST_BINARY_SENSOR,
            EntityMessageIds.BINARY_SENSOR_STATE,
            EntityMessageIds.LIST_SELECT,
            EntityMessageIds.SELECT_STATE
        )) {
            assertTrue(MessageDecoder.decode(type, ByteArray(0)) is UnknownMessage)
        }
    }

    @Test
    fun `values over the limits are refused when they are written`() {
        expectIllegalArgument { SelectStateResponse(key, "x".repeat(256)).encode() }
        SelectStateResponse(key, "x".repeat(255)).encode()
        expectIllegalArgument { ListEntitiesSelectResponse(EntityHeader("s", key, "S"), listOf("")) }
        expectIllegalArgument { ListEntitiesSelectResponse(EntityHeader("s", key, "S"), listOf("x".repeat(256))) }
        expectIllegalArgument { EntityHeader("", key, "S") }
        expectIllegalArgument { EntityHeader("s", key, "") }
        expectIllegalArgument { EntityHeader("s", key, "n".repeat(121)) }
    }
}
