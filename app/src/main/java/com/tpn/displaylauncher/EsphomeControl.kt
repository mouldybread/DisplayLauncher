package com.tpn.displaylauncher

/** What the ESPHome box on the control panel shows. It never holds the key. */
data class EsphomeStatus(
    val enabled: Boolean,
    val running: Boolean,
    val name: String,
    val port: Int,
    val clients: Int,
)

/**
 * A new key and how many clients were disconnected when it was saved. It is a plain class and not a
 * data class so that its text form can never put the key in a log.
 */
class KeyChange(val key: String, val disconnected: Int) {
    override fun toString(): String = "KeyChange(disconnected=$disconnected)"
}

/**
 * What the four ESPHome routes of [LauncherWebServer] ask of the app (CP8 of #38). The service
 * implements it, because only the service holds the running ESPHome server. See
 * docs/design/esphome-ui.md.
 */
interface EsphomeControl {
    /** The setting and what is running now. */
    fun status(): EsphomeStatus

    /** Saves the setting, starts or stops the server to match, and returns the new status. */
    fun setEnabled(enabled: Boolean): EsphomeStatus

    /** The key as the text a person enters in Home Assistant. Made and saved first if there is none. */
    fun key(): String

    /** Saves a new key, then closes every client, and returns the key and how many were closed. */
    fun regenerateKey(): KeyChange
}
