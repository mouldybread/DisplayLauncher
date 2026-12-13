package com.tpn.displaylauncher.esphome

import com.tpn.displaylauncher.esphome.noise.NoiseKey
import com.tpn.displaylauncher.esphome.noise.X25519
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class EsphomeKeyStoreTest {
    private class MemoryStore : TextStore {
        val values = HashMap<String, String>()
        override fun getString(key: String): String? = values[key]
        override fun putString(key: String, value: String) {
            values[key] = value
        }
    }

    private val store = MemoryStore()
    private val keys = EsphomeKeyStore(store, Random(3))

    @Test
    fun `the first call makes a key and saves it`() {
        assertNull(store.values[EsphomeKeyStore.KEY_NOISE])
        val key = keys.key()
        assertEquals(32, key.size)
        assertFalse(X25519.isAllZero(key))
        assertEquals(NoiseKey.encode(key), store.values[EsphomeKeyStore.KEY_NOISE])
    }

    @Test
    fun `the key stays the same on later calls and for another store object`() {
        val first = keys.key()
        assertArrayEquals(first, keys.key())
        assertArrayEquals(first, EsphomeKeyStore(store, Random(99)).key())
    }

    @Test
    fun `the text form is the saved text`() {
        val encoded = keys.encoded()
        assertEquals(store.values[EsphomeKeyStore.KEY_NOISE], encoded)
        assertArrayEquals(keys.key(), NoiseKey.decode(encoded))
    }

    @Test
    fun `regenerating saves a different key before it returns`() {
        val before = keys.key()
        val after = keys.regenerate()
        assertNotEquals(NoiseKey.encode(before), NoiseKey.encode(after))
        assertEquals(NoiseKey.encode(after), store.values[EsphomeKeyStore.KEY_NOISE])
        assertArrayEquals(after, keys.key())
    }

    @Test
    fun `a stored value that is not a key is replaced`() {
        for (bad in listOf("", "garbage", "A".repeat(43) + "=", "AQID")) {
            store.values[EsphomeKeyStore.KEY_NOISE] = bad
            val key = keys.key()
            assertNotNull(NoiseKey.decode(store.values[EsphomeKeyStore.KEY_NOISE]))
            assertArrayEquals(key, keys.key())
        }
    }

    @Test
    fun `a returned key is a copy, so changing it changes nothing`() {
        val key = keys.key()
        val saved = key.copyOf()
        key.fill(0)
        assertArrayEquals(saved, keys.key())
    }

    @Test
    fun `the key store and the identity store share one lock`() {
        val identity = EsphomeIdentityStore(store, Random(5))
        val name = identity.identity()
        val key = keys.key()
        assertEquals(name, identity.identity())
        assertArrayEquals(key, keys.key())
    }
}
