package com.tpn.displaylauncher.esphome.discovery

import com.tpn.displaylauncher.esphome.DeviceIdentity
import com.tpn.displaylauncher.esphome.EsphomeSettings

/** Which kind of network the device is on. ESPHome's `network` record says `wifi` or `ethernet`. */
enum class NetworkKind(val txt: String) {
    WIFI("wifi"),
    ETHERNET("ethernet")
}

/** A DNS-SD service to publish: the instance name, the type (`_esphomelib._tcp`), the port and the TXT records in order. */
data class ServiceRecord(
    val serviceName: String,
    val serviceType: String,
    val port: Int,
    val txt: Map<String, String>
)

/**
 * The `_esphomelib._tcp` record that makes Home Assistant offer this app as an ESPHome device
 * (CP7 of #38). The set of TXT records is a subset of what ESPHome 2026.11.3 publishes
 * (esphome/components/mdns/mdns_component.cpp); docs/design/esphome-discovery.md says which and why.
 *
 * - `friendly_name`: the name Home Assistant shows.
 * - `version`: the ESPHome release whose API this server follows.
 * - `mac`: 12 lowercase hex digits with no colons, the same text as in the server hello. Home Assistant
 *   needs it (it aborts discovery without it) and uses it as the device's unique id.
 * - `network`: `wifi` or `ethernet`; left out when the device is on neither, because a wrong value
 *   would be a claim about the network.
 * - `api_encryption`: the Noise protocol name. The app always has a key, so it is always this record
 *   and never `api_encryption_supported`, which ESPHome publishes for a device without one.
 *
 * Nothing that describes an ESP build is published (`platform`, `board`, `config_hash`, the project
 * records, `ota_signed`, `package_import_url`), and nothing that is secret: the key is never in a record.
 */
object EsphomeRecords {
    const val SERVICE_TYPE = "_esphomelib._tcp"
    const val NOISE_PROTOCOL = "Noise_NNpsk0_25519_ChaChaPoly_SHA256"

    /** The longest label DNS allows for the instance name. */
    private const val MAX_NAME_BYTES = 63

    /** NsdManager: the key and the value of one attribute together must be shorter than 255 bytes. */
    private const val MAX_PAIR_BYTES = 254

    private val MAC_FORMAT = Regex("[0-9a-f]{12}")

    /** The MAC address as it is written in the record and in the server hello. */
    fun macText(identity: DeviceIdentity): String = identity.macAddress.replace(":", "").lowercase()

    fun build(identity: DeviceIdentity, port: Int = EsphomeSettings.PORT, network: NetworkKind?): ServiceRecord {
        require(identity.name.toByteArray(Charsets.UTF_8).size in 1..MAX_NAME_BYTES) { "The device name is not 1 to $MAX_NAME_BYTES bytes" }
        require(port in 1..65535) { "Not a port" }
        val mac = macText(identity)
        require(MAC_FORMAT.matches(mac)) { "The MAC address is not 12 hex digits" }

        val txt = LinkedHashMap<String, String>()
        if (identity.friendlyName.isNotEmpty()) txt["friendly_name"] = identity.friendlyName
        txt["version"] = identity.esphomeVersion
        txt["mac"] = mac
        if (network != null) txt["network"] = network.txt
        txt["api_encryption"] = NOISE_PROTOCOL

        for ((key, value) in txt) {
            require(key.all { it in '\u0020'..'\u007E' && it != '=' }) { "A TXT key is printable ASCII without '='" }
            require(key.toByteArray(Charsets.UTF_8).size + value.toByteArray(Charsets.UTF_8).size <= MAX_PAIR_BYTES) {
                "A TXT record is too long"
            }
        }
        return ServiceRecord(identity.name, SERVICE_TYPE, port, txt)
    }
}
