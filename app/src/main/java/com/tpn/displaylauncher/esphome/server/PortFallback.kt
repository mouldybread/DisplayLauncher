package com.tpn.displaylauncher.esphome.server

import java.net.BindException

/**
 * Chooses the port of the ESPHome server (#38). This app prefers 6054 (ESPHome's own port 6053 is left
 * to Glasshouse), but another program on the device may already hold it. [firstFree] tries the
 * preferred port, then the next ones, and uses the first
 * port that can be bound, so the feature still works. Home Assistant reads the port from the mDNS
 * record, and the control panel shows it; someone who adds the device by hand enters the port the
 * panel shows.
 *
 * Only a port that is in use moves on to the next one. Any other failure is thrown at once, because
 * another port would not help. It has no Android types, so it runs in JVM unit tests.
 */
object PortFallback {
    /** How many ports are tried in all: 6054 to 6073 when the first is 6054. */
    const val DEFAULT_TRIES = 20

    private const val MAX_PORT = 65_535

    /**
     * Calls [attempt] with [first], then with each next port, for [tries] ports in all (or up to
     * port 65535), and returns what the first successful call returned. If every port is in use it
     * throws a [BindException] that names the range and has the last failure as its cause.
     */
    fun <T> firstFree(first: Int, tries: Int, attempt: (Int) -> T): T {
        require(first in 1..MAX_PORT) { "The first port is out of range: $first" }
        require(tries >= 1) { "At least one port must be tried" }
        val last = minOf(first.toLong() + tries - 1, MAX_PORT.toLong()).toInt()
        var lastBusy: Exception? = null
        for (port in first..last) {
            try {
                return attempt(port)
            } catch (e: Exception) {
                if (!isBusy(e)) throw e
                lastBusy = e
            }
        }
        throw BindException("No free port from $first to $last").apply { initCause(lastBusy) }
    }

    /** True when the failure is a port in use: a [BindException], or one that caused the failure. */
    fun isBusy(error: Throwable): Boolean {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            if (current is BindException) return true
            current = current.cause
            depth++
        }
        return false
    }

    private const val MAX_CAUSE_DEPTH = 8
}
