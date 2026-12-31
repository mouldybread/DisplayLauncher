package com.tpn.displaylauncher.esphome

/**
 * The on/off switch for the ESPHome native API server. Off by default. It is stored in the same
 * private preferences file as the access code (see RemoteSettings). Nothing reads it yet, so no
 * port is opened and nothing is advertised. See docs/design/esphome.md.
 */
class EsphomeSettings(private val store: Store) {

    /** The preferences behind the setting, so the class can be tested without Android. */
    interface Store {
        fun getBoolean(key: String, default: Boolean): Boolean
        fun putBoolean(key: String, value: Boolean)
    }

    var enabled: Boolean
        get() = store.getBoolean(KEY_ENABLED, false)
        set(value) = store.putBoolean(KEY_ENABLED, value)

    companion object {
        const val KEY_ENABLED = "esphome_enabled"
        /** Preferred port. 6053 is left to Glasshouse; Stream Viewer uses 6055, ADB Auto Enable 6056. */
        const val PORT = 6054
    }
}
