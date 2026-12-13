package com.tpn.displaylauncher.esphome.protocol

import org.junit.Assert.fail

fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

fun expectProtocolError(block: () -> Unit) {
    try {
        block()
    } catch (e: ProtocolException) {
        return
    }
    fail("Expected a ProtocolException")
}

fun expectIllegalArgument(block: () -> Unit) {
    try {
        block()
    } catch (e: IllegalArgumentException) {
        return
    }
    fail("Expected an IllegalArgumentException")
}
