package com.tpn.displaylauncher.esphome.noise

import java.math.BigInteger

/**
 * X25519 (RFC 7748 section 5), written here because the platform has it only from API 33 and the
 * minimum SDK is 29. It has no dependency and no Android type, so the JVM tests run it, and they
 * check the vectors of RFC 7748 sections 5.2 and 6.1.
 *
 * It is the Montgomery ladder on [BigInteger]. That is not constant time: the time it takes can
 * depend on the secret. This server uses it only with an ephemeral key made for one handshake and
 * thrown away, so a timing measurement has one key to learn from and nothing to add up over many
 * connections. The long-term secret of a connection is the pre-shared key, which this class never
 * sees. Do not use it for a key that is kept.
 */
object X25519 {
    const val KEY_BYTES = 32

    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val A24: BigInteger = BigInteger.valueOf(121665)
    private val P_MINUS_2: BigInteger = P.subtract(BigInteger.valueOf(2))
    private val BASE_POINT: ByteArray = ByteArray(KEY_BYTES).also { it[0] = 9 }

    /** The public key for [privateKey]: the scalar multiplied with the base point. */
    fun publicKey(privateKey: ByteArray): ByteArray = scalarMult(privateKey, BASE_POINT)

    /**
     * RFC 7748 X25519(scalar, point). The scalar is clamped and the top bit of the point is
     * ignored, as the RFC says. A point of low order gives all zeros: see [isAllZero].
     */
    fun scalarMult(scalar: ByteArray, point: ByteArray): ByteArray {
        require(scalar.size == KEY_BYTES) { "An X25519 scalar is $KEY_BYTES bytes" }
        require(point.size == KEY_BYTES) { "An X25519 point is $KEY_BYTES bytes" }

        val clamped = scalar.copyOf()
        clamped[0] = (clamped[0].toInt() and 248).toByte()
        clamped[31] = ((clamped[31].toInt() and 127) or 64).toByte()
        val k = decodeLittleEndian(clamped)

        val masked = point.copyOf()
        masked[31] = (masked[31].toInt() and 127).toByte()
        val x1 = decodeLittleEndian(masked).mod(P)

        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = x1
        var z3 = BigInteger.ONE
        var swap = false

        for (t in 254 downTo 0) {
            val bit = k.testBit(t)
            if (swap != bit) {
                val tx = x2
                x2 = x3
                x3 = tx
                val tz = z2
                z2 = z3
                z3 = tz
            }
            swap = bit

            val a = x2.add(z2).mod(P)
            val aa = a.multiply(a).mod(P)
            val b = x2.subtract(z2).mod(P)
            val bb = b.multiply(b).mod(P)
            val e = aa.subtract(bb).mod(P)
            val c = x3.add(z3).mod(P)
            val d = x3.subtract(z3).mod(P)
            val da = d.multiply(a).mod(P)
            val cb = c.multiply(b).mod(P)
            val sum = da.add(cb).mod(P)
            val diff = da.subtract(cb).mod(P)
            x3 = sum.multiply(sum).mod(P)
            z3 = x1.multiply(diff.multiply(diff).mod(P)).mod(P)
            x2 = aa.multiply(bb).mod(P)
            z2 = e.multiply(aa.add(A24.multiply(e)).mod(P)).mod(P)
        }
        if (swap) {
            val tx = x2
            x2 = x3
            x3 = tx
            val tz = z2
            z2 = z3
            z3 = tz
        }

        // z2 to the power p minus 2 is its inverse, and zero for zero, so a low order point gives zeros.
        val result = x2.multiply(z2.modPow(P_MINUS_2, P)).mod(P)
        return encodeLittleEndian(result)
    }

    /** True when every byte is zero: the result for a point of low order, which a handshake must refuse. */
    fun isAllZero(bytes: ByteArray): Boolean {
        var acc = 0
        for (b in bytes) acc = acc or b.toInt()
        return acc == 0
    }

    private fun decodeLittleEndian(bytes: ByteArray): BigInteger = BigInteger(1, bytes.reversedArray())

    private fun encodeLittleEndian(value: BigInteger): ByteArray {
        val bigEndian = value.toByteArray()
        val out = ByteArray(KEY_BYTES)
        for (i in 0 until minOf(bigEndian.size, KEY_BYTES)) {
            out[i] = bigEndian[bigEndian.size - 1 - i]
        }
        return out
    }
}
