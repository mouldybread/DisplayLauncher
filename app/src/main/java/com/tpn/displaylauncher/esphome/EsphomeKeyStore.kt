package com.tpn.displaylauncher.esphome

import com.tpn.displaylauncher.esphome.noise.NoiseKey
import java.security.SecureRandom
import java.util.Random

/**
 * The one lock for every read followed by a write over the ESPHome values in the private
 * `remote_access` preferences (the name and MAC address, and the key). The service and the web
 * routes each reach the same preferences, so a lock per class would let two of them interleave.
 */
internal object EsphomeStoreLock {
    val LOCK = Any()
}

/**
 * Makes the Noise key on first use and keeps it in the `remote_access` preferences, which are
 * excluded from backup. The key is stored as its base64 text. It is never logged. A stored value
 * that is not a valid key (damaged, all zero, the wrong type) is replaced when a key is asked for,
 * which makes a client with the old key fail the handshake; that is the safe direction.
 *
 * [regenerate] saves the new key and returns it. The caller then closes every client
 * (EsphomeServer.disconnectClients), after the save, so a client that reconnects at once is held to
 * the new key.
 */
class EsphomeKeyStore(
    private val store: TextStore,
    private val random: Random = SecureRandom()
) {
    /** The key now, or null when there is none yet. Does not make one. */
    fun currentKey(): ByteArray? = synchronized(EsphomeStoreLock.LOCK) { readLocked() }

    /** The key, made and saved first if there is none. */
    fun getOrCreate(): ByteArray = synchronized(EsphomeStoreLock.LOCK) { readLocked() ?: createLocked() }

    /** The key as the text a person enters in Home Assistant. */
    fun getOrCreateText(): String = NoiseKey.encode(getOrCreate())

    /** Saves a new key, replacing the old one, and returns it. */
    fun regenerate(): ByteArray = synchronized(EsphomeStoreLock.LOCK) { createLocked() }

    private fun readLocked(): ByteArray? = NoiseKey.decode(store.getString(KEY_NOISE_KEY))

    private fun createLocked(): ByteArray {
        val key = NoiseKey.generate(random)
        store.putString(KEY_NOISE_KEY, NoiseKey.encode(key))
        return key
    }

    companion object {
        const val KEY_NOISE_KEY = "esphome_noise_key"
    }
}
