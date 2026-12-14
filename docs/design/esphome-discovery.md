# ESPHome discovery (CP7)

Part of the design for #38. This note covers the mDNS record that makes Home Assistant offer the app as an ESPHome device: which TXT records are published and which are not, what Home Assistant does with them, and how the record follows the server and the network. The server and the key are in `esphome.md` and `esphome-noise.md`.

## What is published

One DNS-SD service, published with `NsdManager`:

| Part | Value |
|---|---|
| Type | `_esphomelib._tcp` |
| Instance name | the device name (`display-launcher-` and four hex digits, kept in `remote_access`) |
| Port | The port the server bound: 6053, or the next free port (`PortFallback`) |

TXT records, in this order:

| Key | Value | Notes |
|---|---|---|
| `friendly_name` | `Display Launcher` | Left out if empty. |
| `version` | `2026.11.3` | The ESPHome release the API follows (`DeviceIdentity.esphomeVersion`). |
| `mac` | 12 lowercase hex digits, no colons | The same text as in the server hello. A test compares the two. |
| `network` | `ethernet` or `wifi` | From the default network's capabilities, `ethernet` first if both are present. Left out when the device is on neither (a VPN with no known transport, say), because a wrong value would be a claim about the network. |
| `api_encryption` | `Noise_NNpsk0_25519_ChaChaPoly_SHA256` | Always: the app makes a key on first use, so it always has one. |

The key is never in a record. Every pair is checked against the limits of `NsdServiceInfo.setAttribute`: the key is printable ASCII without `=`, and key and value together are under 255 bytes.

## What ESPHome publishes, and what is left out

Read in `esphome/components/mdns/mdns_component.cpp` at the tag `2026.11.3` (`compile_records_`, the `_esphomelib` block).

| ESPHome record | When ESPHome sends it | Here |
|---|---|---|
| `friendly_name` | If the friendly name is not empty | Sent |
| `version` | Always (`ESPHOME_VERSION`) | Sent |
| `mac` | Always (`get_mac_address_into_buffer`, lowercase hex) | Sent |
| `network` | With Wi-Fi, Ethernet or OpenThread (`wifi`, `ethernet`, `thread`) | Sent as `wifi` or `ethernet` |
| `api_encryption` | When the API has a Noise key | Sent |
| `api_encryption_supported` | When the API has Noise support but no key yet | Not sent: the app always has a key |
| `api_provisioning` (`zero-psk`) | With Noise support, no key and no key in the YAML | Not sent: messages 124 and 125 (key provisioning) are not built |
| `config_hash` | Always | Not sent: it identifies a compiled configuration, and the app has none |
| `platform` | ESP8266, ESP32, RP2, LibreTiny, nRF52 builds | Not sent: describes an ESP build |
| `board` | Always (`ESPHOME_BOARD`) | Not sent: describes an ESP build |
| `ota_signed` | With signed OTA verification | Not sent: no OTA |
| `project_name`, `project_version` | With an ESPHome project | Not sent |
| `package_import_url` | With dashboard import | Not sent |

The issue says not to send records that describe an ESP build. `config_hash`, `platform` and `board` are the three that ESPHome always or usually sends and that this record leaves out. Tools that list ESPHome devices may show them empty. Home Assistant's own flow, as read below, does not use them.

## What Home Assistant does with the record

Read in `homeassistant/components/esphome/config_flow.py` on the `dev` branch on 14 December 2026. It is not a pinned release, so CP9 on a real Home Assistant is the check.

- **`mac` is required.** Without it the flow aborts (`mdns_missing_mac`). The value is normalised and becomes the unique id of the entry, so the same device found again is the same device.
- **The node name comes from the SRV host name**, not from the instance name or a TXT record: `discovery_info.hostname` without `.local.`. The title shown for a discovery is `friendly_name` if there is one, otherwise that host name.
- **Host and port** are the ones in the record.
- **Encryption is required** when `api_encryption` is present and not empty. Home Assistant then asks for the key.
- After the first connection Home Assistant reads the device info, so the name it keeps comes from the server's own `DeviceInfoResponse`, which is the device name.

`NsdManager` cannot set the SRV host name, so Android publishes its own and Home Assistant will see that as the node name at discovery time. This is the risk the issue names. The plan is not to write a responder in this issue: if CP9 shows that the name or the discovery is wrong, a custom responder is a follow-up issue.

## Instance name and name clashes

The device name is made once and kept, so the instance name is the same after a restart. If another device on the network already has that instance name, the system may publish ours under another name and report the name it used. The advertiser keeps whatever name it is told and logs that it changed. The instance name is not what Home Assistant uses to name the device, and the MAC address in the record, not the name, is the identity.

## Lifecycle

The record is a part of the ESPHome server's life in `LauncherService`:

- It is published after the server is listening, so a client that finds the device can connect. If the port cannot be bound, the server fails, the supervisor retries as before, and nothing is published.
- It is removed before the port is closed, so turning the feature off, or stopping the service, leaves no record pointing at a closed port. A failure to remove the record never keeps the server from stopping.
- A device with no `NsdManager`, or one where publishing fails, keeps the server: it can still be added by address.

`EsphomeAdvertiser` (no Android types) keeps the record in step:

- **Start and stop.** `start()` registers once and never twice. `stop()` is safe at any time and any number of times, also before the registration has finished: the record is removed when the system says it exists, and nothing is published afterwards. A start after a stop does nothing; the supervisor makes a new one.
- **Network changes.** The default network is watched (`ConnectivityManager.registerDefaultNetworkCallback`, which needs `ACCESS_NETWORK_STATE`). When the network or its kind changes, the record is removed and published again, made from the network the device is on at that moment. Changes within one second make one restart. A restart asked for while a registration is in flight waits for it. Android's first callback after the watch starts is the baseline and does not count as a change, and the many capability updates of one network (signal strength) are not changes. A change to another network of the same kind also publishes again, because the issue asks for a new registration whenever the network changes; whether the system's own record would have survived that switch is not known here and is part of the real-network check in CP9.
- **Failures.** A registration that fails is tried again after 5 seconds, then 10, 20, 40 and 80, and that stays at 80 seconds until `stop()`. The delay starts again after a success. If the removal of an old record is not confirmed within 3 seconds, the advertiser goes on with the new one and logs it.
- **Threads.** The system's callbacks, the scheduler and the service all enter under one lock, and a callback of a registration that is no longer the current one is ignored.
- **Logs.** Only a state, an error code or a class name. Never a name, a MAC address or a record value (a test checks the log against every value).

## Where the code comes from

The advertiser and the record were written for this app from the `NsdManager` and `ConnectivityManager` documentation and the ESPHome source above. The code of Stream Viewer's `EsphomeMdns.kt` (adapted there from Glassworks, MIT) was not read, so nothing is taken from it and no `THIRD_PARTY_NOTICES.md` was added. If anything is copied from that file later, the notice goes in with it.

## Tests

- `EsphomeRecordsTest`: the service type, the port, the five records and their order, the `network` record for Ethernet and when it is left out, nothing that describes an ESP build, the MAC address equal to the text in the server hello, the limits of every pair, and a name, a port or a MAC address that cannot be published.
- `EsphomeAdvertiserTest`, on the JVM with a fake registrar, network and scheduler: start once, the state after each answer, an answer that arrives before `register` returns, a name clash, stop in every state (registered, in flight, failed, being restarted, never started, twice), a removal that throws, one restart for many changes, a change during a registration, a change after a failure, a removal that is never confirmed, a late answer of an old registration, the growing retry delay and its reset, a registrar that throws, a record that cannot be made, and a log that holds no record value.
- The Android adapters (`NsdServiceRegistrar`, `ConnectivityNetworkSource`) have no unit test: they are thin and use Android types. They are checked by the build and by hand in CP9.

## Not verified

- That Home Assistant finds the device and what it shows for the name. The SRV host name is Android's own. This is CP9.
- That `NsdManager` on Android 10 and later answers queries for the record on the network, and that the record follows a switch between Wi-Fi and Ethernet. CP9 on a real TV.
- That a name clash on a real network is reported by the system as the advertiser expects. The advertiser's handling is tested with a fake.
- The Android adapters and the permission have only been through the build.
