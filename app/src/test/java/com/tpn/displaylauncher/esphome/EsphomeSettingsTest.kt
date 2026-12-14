package com.tpn.displaylauncher.esphome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EsphomeSettingsTest {

    private class MapStore : EsphomeSettings.Store {
        val values = mutableMapOf<String, Boolean>()
        override fun getBoolean(key: String, default: Boolean): Boolean = values[key] ?: default
        override fun putBoolean(key: String, value: Boolean) {
            values[key] = value
        }
    }

    @Test
    fun isOffByDefault() {
        assertFalse(EsphomeSettings(MapStore()).enabled)
    }

    @Test
    fun savesBothWays() {
        val store = MapStore()
        val settings = EsphomeSettings(store)
        settings.enabled = true
        assertTrue(EsphomeSettings(store).enabled)
        settings.enabled = false
        assertFalse(EsphomeSettings(store).enabled)
    }

    @Test
    fun usesItsOwnKey() {
        val store = MapStore()
        EsphomeSettings(store).enabled = true
        assertEquals(setOf(EsphomeSettings.KEY_ENABLED), store.values.keys)
    }

    @Test
    fun portIs6053() {
        assertEquals(6053, EsphomeSettings.PORT)
    }
}
