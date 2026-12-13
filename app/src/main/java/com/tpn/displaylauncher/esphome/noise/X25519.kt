package com.tpn.displaylauncher.esphome.noise

import java.math.BigInteger
import java.util.Random

/**
 * X25519 (RFC 7748, section 5), written here because the platform has it only from Android 13 and
 * the app supports Android 10 (CP6 of #38). Checked against the RFC vectors in X25519Test.
 *
 * This is the Montgomery ladder on [BigInteger]. It is not constant time: the swap branches on the
 * bits of the scalar and BigInteger arithmetic takes a time that depends on its values. That is
 * accepted here because the only private keys used with it are the ephemeral keys of one Noise
 * handshake, each made at random, used for one connection and then dropped, so an observer never
 * gets two measurements of the same secret. Do not use it for a key that lives longer.
 */
object X25519 {
    const val KEY_BYTES = 32

    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val A24: BigInteger = BigInteger.valueOf(121665)
    private val EXPONENT_INVERSE: BigInteger = P.subtract(BigInteger.valueOf(2))
    private val BASE_POINT: ByteArray = ByteArray(KEY_BYTES).also { it[0] = 9 }

    /** A private key: 32 random bytes. The clamping the RFC asks for is done by [scalarMult]. */
    fun generatePrivateKey(random: Random): ByteArray = ByteArray(KEY_BYTES).also { random.nextBytes(it) }

    fun publicKey(privateKey: ByteArray): ByteArray = scalarMult(privateKey, BASE_POINT)

    /**
     * The shared secret of [scalar] and [point]. A point of small order gives all zero bytes; the
     * caller must refuse that result (see [isAllZero]).
     */
    fun scalarMult(scalar: ByteArray, point: ByteArray): ByteArray {
        require(scalar.size == KEY_BYTES) { "A scalar is $KEY_BYTES bytes" }
        require(point.size == KEY_BYTES) { "A point is $KEY_BYTES bytes" }

        val clamped = scalar.copyOf()
        clamped[0] = (clamped[0].toInt() and 248).toByte()
        clamped[31] = ((clamped[31].toInt() and 127) or 64).toByte()
        val k = decode(clamped)

        val masked = point.copyOf()
        masked[31] = (masked[31].toInt() and 127).toByte()
        val x1 = decode(masked).mod(P)

        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = x1
        var z3 = BigInteger.ONE
        var swap = false

        for (t in 254 downTo 0) {
            val bit = k.testBit(t)
            if (swap != bit) {
                val x = x2
                x2 = x3
                x3 = x
                val z = z2
                z2 = z3
                z3 = z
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
            val sum = da.add(cb)
            val diff = da.subtract(cb)
            x3 = sum.multiply(sum).mod(P)
            z3 = x1.multiply(diff.multiply(diff)).mod(P)
            x2 = aa.multiply(bb).mod(P)
            z2 = e.multiply(aa.add(A24.multiply(e))).mod(P)
        }
        if (swap) {
            x2 = x3
            z2 = z3
        }
        return encode(x2.multiply(z2.modPow(EXPONENT_INVERSE, P)).mod(P))
    }

    fun isAllZero(bytes: ByteArray): Boolean {
        var accumulated = 0
        for (b in bytes) accumulated = accumulated or b.toInt()
        return accumulated == 0
    }

    private fun decode(littleEndian: ByteArray): BigInteger = BigInteger(1, littleEndian.reversedArray())

    private fun encode(value: BigInteger): ByteArray {
        val bigEndian = value.toByteArray()
        val out = ByteArray(KEY_BYTES)
        for (i in 0 until minOf(KEY_BYTES, bigEndian.size)) out[i] = bigEndian[bigEndian.size - 1 - i]
        return out
    }
}
