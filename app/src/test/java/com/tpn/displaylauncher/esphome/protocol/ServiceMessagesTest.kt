package com.tpn.displaylauncher.esphome.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceMessagesTest {
    private val key = 0x11223344
    private val keyBytes = bytes(0x44, 0x33, 0x22, 0x11)

    private fun ascii(text: String): ByteArray = text.toByteArray(Charsets.US_ASCII)

    @Test
    fun `the ids are the ones in api proto at the 2026 11 3 tag`() {
        assertEquals(41, ServiceMessageIds.LIST_SERVICES)
        assertEquals(42, ServiceMessageIds.EXECUTE_SERVICE)
        assertEquals(41, ListEntitiesServicesResponse("s", key).type)
        assertEquals(42, ExecuteServiceRequest(key).type)
    }

    @Test
    fun `the argument types are the four scalar ones`() {
        assertEquals(listOf(0, 1, 2, 3), ServiceArgType.values().map { it.id })
        assertEquals(listOf(0, 1, 2, 100), SupportsResponseType.values().map { it.id })
    }

    @Test
    fun `a service is listed with the fields of the tag`() {
        val message = ListEntitiesServicesResponse(
            name = "launch_app",
            key = key,
            args = listOf(ServiceArgument("package_name", ServiceArgType.STRING, "P", "E")),
            description = "D"
        )
        val expected = bytes(0x0A, 0x0A) + ascii("launch_app") +
            bytes(0x15) + keyBytes +
            bytes(0x1A, 0x16) +
            bytes(0x0A, 0x0C) + ascii("package_name") + bytes(0x10, 0x03, 0x1A, 0x01, 0x50, 0x22, 0x01, 0x45) +
            bytes(0x2A, 0x01, 0x44)
        assertArrayEquals(expected, message.encode())
    }

    @Test
    fun `an optional argument carries its flag and default`() {
        val arg = ServiceArgument("a", ServiceArgType.INT, optional = true, defaultValue = "0")
        assertArrayEquals(
            bytes(0x0A, 0x01, 0x61, 0x10, 0x01, 0x28, 0x01, 0x32, 0x01, 0x30),
            arg.encode()
        )
    }

    @Test
    fun `a service with no arguments and no description is just a name and a key`() {
        assertArrayEquals(
            bytes(0x0A, 0x01, 0x73, 0x15) + keyBytes,
            ListEntitiesServicesResponse("s", key).encode()
        )
    }

    @Test
    fun `a listing refuses an empty name, too many arguments and values over their limits`() {
        expectIllegalArgument { ListEntitiesServicesResponse("", key) }
        expectIllegalArgument { ServiceArgument("", ServiceArgType.STRING) }
        val arg = ServiceArgument("a", ServiceArgType.STRING)
        ListEntitiesServicesResponse("s", key, List(MAX_SERVICE_ARGS) { arg })
        expectIllegalArgument { ListEntitiesServicesResponse("s", key, List(MAX_SERVICE_ARGS + 1) { arg }) }
        expectIllegalArgument { ListEntitiesServicesResponse("n".repeat(121), key).encode() }
        expectIllegalArgument { ServiceArgument("a", ServiceArgType.STRING, "d".repeat(256)).encode() }
    }

    @Test
    fun `a call is read with its string argument and call id`() {
        val payload = bytes(0x0D) + keyBytes +
            bytes(0x12, 0x11, 0x22, 0x0F) + ascii("com.example.app") +
            bytes(0x18, 0x05)
        val expected = ExecuteServiceRequest(key, listOf(ExecuteServiceArgument(stringValue = "com.example.app")), 5)
        assertEquals(expected, ExecuteServiceRequest.decode(payload))
        assertEquals(expected, MessageDecoder.decode(MessageIds_EXECUTE_SERVICE, payload))
    }

    @Test
    fun `an argument with no fields is an empty element that keeps its place`() {
        val payload = bytes(0x0D) + keyBytes + bytes(0x12, 0x00)
        val call = ExecuteServiceRequest.decode(payload)
        assertEquals(listOf(ExecuteServiceArgument()), call.args)
        assertArrayEquals(payload, call.encode())
        val two = bytes(0x0D) + keyBytes + bytes(0x12, 0x00, 0x12, 0x00)
        assertEquals(2, ExecuteServiceRequest.decode(two).args.size)
    }

    @Test
    fun `a call survives a round trip with every kind of value`() {
        val call = ExecuteServiceRequest(
            key,
            listOf(
                ExecuteServiceArgument(boolValue = true),
                ExecuteServiceArgument(intValue = -7),
                ExecuteServiceArgument(floatValue = 2.5f),
                ExecuteServiceArgument(stringValue = "x"),
                ExecuteServiceArgument()
            ),
            callId = 9
        )
        assertEquals(call, MessageDecoder.decode(call.type, call.encode()))
    }

    @Test
    fun `integers are read in zigzag form`() {
        for (value in listOf(0, 1, -1, 2, -2, 1000, -1000, Int.MAX_VALUE, Int.MIN_VALUE)) {
            assertEquals(value, ExecuteServiceArgument.decode(ExecuteServiceArgument(intValue = value).encode()).intValue)
        }
        assertEquals(-1, ExecuteServiceArgument.decode(bytes(0x28, 0x01)).intValue)
        assertEquals(2, ExecuteServiceArgument.decode(bytes(0x28, 0x04)).intValue)
    }

    @Test
    fun `a float is read from four little endian bytes`() {
        val payload = byteArrayOf(0x1D, 0x00, 0x00, 0x80.toByte(), 0x3F)
        assertEquals(1.0f, ExecuteServiceArgument.decode(payload).floatValue, 0f)
        assertArrayEquals(payload, ExecuteServiceArgument(floatValue = 1.0f).encode())
    }

    @Test
    fun `fields a call does not use are ignored`() {
        val argument = bytes(0x10, 0x07, 0x22, 0x01, 0x61, 0x78, 0x01)
        assertEquals(ExecuteServiceArgument(stringValue = "a"), ExecuteServiceArgument.decode(argument))
        val payload = bytes(0x0D) + keyBytes + bytes(0x20, 0x01, 0x78, 0x01)
        val call = ExecuteServiceRequest.decode(payload)
        assertTrue(call.returnResponse)
        assertEquals(key, call.key)
    }

    @Test
    fun `a call with more arguments than the limit is refused`() {
        val atLimit = bytes(0x0D) + keyBytes + ByteArray(MAX_SERVICE_ARGS * 2) { if (it % 2 == 0) 0x12 else 0x00 }
        assertEquals(MAX_SERVICE_ARGS, ExecuteServiceRequest.decode(atLimit).args.size)
        val over = atLimit + bytes(0x12, 0x00)
        expectProtocolError { ExecuteServiceRequest.decode(over) }
    }

    @Test
    fun `a call with a bad payload is refused`() {
        expectProtocolError { ExecuteServiceRequest.decode(bytes(0x08, 0x01)) }
        expectProtocolError { ExecuteServiceRequest.decode(bytes(0x0D, 0x44, 0x33)) }
        expectProtocolError { ExecuteServiceRequest.decode(bytes(0x0D) + keyBytes + bytes(0x12, 0x05, 0x22)) }
        val tooLong = ExecuteServiceArgument(stringValue = "x".repeat(255)).encode() + bytes(0x22, 0x00)
        ExecuteServiceArgument.decode(tooLong)
        val longText = ProtoWriter().string(4, "x".repeat(256), 1000).toByteArray()
        expectProtocolError { ExecuteServiceArgument.decode(longText) }
        val notUtf8 = bytes(0x22, 0x02) + byteArrayOf(0xC3.toByte(), 0x28)
        expectProtocolError { ExecuteServiceArgument.decode(notUtf8) }
        expectIllegalArgument { ExecuteServiceArgument(stringValue = "x".repeat(256)).encode() }
    }

    @Test
    fun `the server only messages have no decoder and the response message is not built`() {
        assertTrue(MessageDecoder.decode(ServiceMessageIds.LIST_SERVICES, ByteArray(0)) is UnknownMessage)
        assertTrue(MessageDecoder.decode(131, ByteArray(0)) is UnknownMessage)
    }

    private companion object {
        const val MessageIds_EXECUTE_SERVICE = 42
    }
}
