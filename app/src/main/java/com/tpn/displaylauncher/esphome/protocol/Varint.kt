package com.tpn.displaylauncher.esphome.protocol

import java.io.ByteArrayOutputStream

/** The protobuf variable-length integer: seven bits per byte, low bits first, high bit means more. */
object Varint {
    fun write(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while ((v and 0x7FL.inv()) != 0L) {
            out.write(((v and 0x7FL) or 0x80L).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }
}
