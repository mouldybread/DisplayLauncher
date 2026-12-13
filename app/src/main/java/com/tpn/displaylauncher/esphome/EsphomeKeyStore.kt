package com.tpn.displaylauncher.esphome

import com.tpn.displaylauncher.esphome.noise.NoiseKey
import java.security.SecureRandom
import java.util.Random

/**
 * Keeps the Noise key in the private `remote_access` preferences (excluded from backup), the same
 * file as the access code. The key is made the first time it is asked for and then kept, so Home
 * Assistant keeps working after a restart.
 *
 * A stored value that is not a key (not base64, not 32 bytes, all zero, or of another type) is
 * replaced by a new key. The key is never logged and never put in a message: nothing here has a
 * `toString` that shows it, and the only text form is [encoded], for the one route that returns it
 * (CP8).
 */
class EsphomeKeyStore(
    private val store: TextStore,
    private val random: Random = SecureRandom()
) {
    /** The key, made and saved first if there is none. */
    fun key(): ByteArray = synchronized(EsphomeStoreLock.lock) { current() }.copyOf()

    /** The key as base64. For the route that shows it and for nothing else. */
    fun encoded(): String = NoiseKey.encode(key())

    /**
     * Saves a new key and returns it. The new key is stored before this returns, so a client that
     * is disconnected afterwards can only meet the new one. The caller closes the connected
     * clients (EsphomeServer.disconnectClients).
     */
    fun regenerate(): ByteArray = synchronized(EsphomeStoreLock.lock) {
        val key = NoiseKey.generate(random)
        store.putString(KEY_NOISE, NoiseKey.encode(key))
        key
    }.copyOf()

    private fun current(): ByteArray {
        NoiseKey.decode(store.getString(KEY_NOISE))?.let { return it }
        val key = NoiseKey.generate(random)
        store.putString(KEY_NOISE, NoiseKey.encode(key))
        return key
    }

    companion object {
        const val KEY_NOISE = "esphome_noise_key"
    }
}
