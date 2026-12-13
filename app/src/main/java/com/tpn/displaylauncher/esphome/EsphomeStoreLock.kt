package com.tpn.displaylauncher.esphome

/**
 * The one lock for every read-then-write step over the ESPHome values in the `remote_access`
 * preferences: the device name and MAC address, and the Noise key. The service and the web routes
 * each reach the same preferences, so the steps must not interleave, whichever object they use.
 */
internal object EsphomeStoreLock {
    val lock = Any()
}
