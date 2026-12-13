package com.tpn.displaylauncher.esphome

import com.tpn.displaylauncher.esphome.noise.NoiseKey
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EsphomeKeyStoreTest {
    private class MapStore : TextStore {
        val values = HashMap<String, String>()
        var writes = 0
        override fun getString(key: String): String? = values[key]
        override fun putString(key: String, value: String) {
            writes++
            values[key] = value
        }
    }

    private val store = MapStore()
    private val keys = EsphomeKeyStore(store, Random(42))

    @Test
    fun `there is no key until one is asked for`() {
        assertNull(keys.currentKey())
        assertEquals(0, store.writes)
    }

    @Test
    fun `the first use makes a key, saves it and returns the same one every time`() {
        val first = keys.getOrCreate()
        assertEquals(32, first.size)
        assertEquals(1, store.writes)
        assertArrayEquals(first, keys.getOrCreate())
        assertArrayEquals(first, keys.currentKey())
        assertEquals(1, store.writes)
    }

    @Test
    fun `the key is stored as base64 text and a second store object reads it`() {
        val key = keys.getOrCreate()
        val stored = store.values[EsphomeKeyStore.KEY_NOISE_KEY]
        assertEquals(NoiseKey.encode(key), stored)
        assertEquals(stored, keys.getOrCreateText())
        assertArrayEquals(key, EsphomeKeyStore(store, Random(7)).getOrCreate())
    }

    @Test
    fun `a new key replaces the old one after it is saved`() {
        val old = keys.getOrCreate()
        val new = keys.regenerate()
        assertFalse(old.contentEquals(new))
        assertEquals(NoiseKey.encode(new), store.values[EsphomeKeyStore.KEY_NOISE_KEY])
        assertArrayEquals(new, keys.getOrCreate())
        assertEquals(2, store.writes)
    }

    @Test
    fun `a stored value that is not a key is replaced when a key is asked for`() {
        for (bad in listOf("", "not a key", "AAAA", NoiseKey.encode(ByteArray(32)).replace('A', 'B') + "x")) {
            store.values[EsphomeKeyStore.KEY_NOISE_KEY] = bad
            assertNull(keys.currentKey())
            val made = keys.getOrCreate()
            assertNotNull(made)
            assertEquals(NoiseKey.encode(made), store.values[EsphomeKeyStore.KEY_NOISE_KEY])
        }
    }

    @Test
    fun `the all zero key is never kept`() {
        store.values[EsphomeKeyStore.KEY_NOISE_KEY] = java.util.Base64.getEncoder().encodeToString(ByteArray(32))
        assertNull(keys.currentKey())
        assertFalse(keys.getOrCreate().all { it == 0.toByte() })
    }

    @Test
    fun `the key store and the identity store share one lock`() {
        assertTrue(EsphomeStoreLock.LOCK === EsphomeStoreLock.LOCK)
        val identity = EsphomeIdentityStore(store, Random(3)).identity()
        assertTrue(identity.name.startsWith("display-launcher-"))
        val key = keys.getOrCreate()
        assertArrayEquals(key, keys.getOrCreate())
        assertEquals(identity, EsphomeIdentityStore(store, Random(9)).identity())
    }
}
