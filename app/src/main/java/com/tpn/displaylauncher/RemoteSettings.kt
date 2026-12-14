package com.tpn.displaylauncher

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tpn.displaylauncher.esphome.EsphomeIdentityStore
import com.tpn.displaylauncher.esphome.EsphomeKeyStore
import com.tpn.displaylauncher.esphome.EsphomeSettings
import com.tpn.displaylauncher.esphome.TextStore
import java.security.SecureRandom

/**
 * The remote access state for the whole process: the access code and sessions, and the two
 * on-device settings. Stored in remote_access.xml, which is excluded from backup.
 */
class RemoteSettings private constructor(private val prefs: SharedPreferences) {

    val access: AccessControl = AccessControl(
        object : AccessControl.Store {
            override fun getString(key: String): String? = prefs.getString(key, null)
            override fun putString(key: String, value: String) {
                prefs.edit { putString(key, value) }
            }
        },
        System::currentTimeMillis,
        SecureRandom(),
    )

    /** The ESPHome switch, in the same file. A stored value of another type counts as off. */
    val esphome: EsphomeSettings = EsphomeSettings(
        object : EsphomeSettings.Store {
            override fun getBoolean(key: String, default: Boolean): Boolean = try {
                prefs.getBoolean(key, default)
            } catch (e: ClassCastException) {
                default
            }

            override fun putBoolean(key: String, value: Boolean) {
                prefs.edit { putBoolean(key, value) }
            }
        }
    )

    /** The text values of ESPHome in the same file. A value of another type is read as missing and replaced. */
    private val esphomeTextStore: TextStore = object : TextStore {
        override fun getString(key: String): String? = try {
            prefs.getString(key, null)
        } catch (e: ClassCastException) {
            null
        }

        override fun putString(key: String, value: String) {
            prefs.edit { putString(key, value) }
        }
    }

    /** The ESPHome device name and MAC address. */
    val esphomeIdentity: EsphomeIdentityStore = EsphomeIdentityStore(esphomeTextStore)

    /** The ESPHome Noise key. It is never logged and never leaves this file except through the key routes (CP8). */
    val esphomeKeys: EsphomeKeyStore = EsphomeKeyStore(esphomeTextStore)

    var webServerEnabled: Boolean
        get() = prefs.getBoolean(KEY_WEB_SERVER, true)
        set(value) { prefs.edit { putBoolean(KEY_WEB_SERVER, value) } }

    var remotePackageOps: Boolean
        get() = prefs.getBoolean(KEY_PACKAGE_OPS, false)
        set(value) { prefs.edit { putBoolean(KEY_PACKAGE_OPS, value) } }

    companion object {
        const val PREFS_NAME = "remote_access"
        const val KEY_WEB_SERVER = "web_server_enabled"
        const val KEY_PACKAGE_OPS = "remote_package_ops"

        @Volatile
        private var instance: RemoteSettings? = null

        fun get(context: Context): RemoteSettings =
            instance ?: synchronized(this) {
                instance ?: RemoteSettings(
                    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                ).also { instance = it }
            }
    }
}
