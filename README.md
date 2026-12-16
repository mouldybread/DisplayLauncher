<div align="center">

[![GitHub stars](https://img.shields.io/github/stars/mouldybread/DisplayLauncher?style=for-the-badge)](https://github.com/mouldybread/DisplayLauncher)
[![GitHub release](https://img.shields.io/github/v/release/mouldybread/DisplayLauncher?style=for-the-badge)](https://github.com/mouldybread/DisplayLauncher/releases)
[![GitHub All Releases](https://img.shields.io/github/downloads/mouldybread/DisplayLauncher/total?style=for-the-badge)](https://github.com/mouldybread/DisplayLauncher/releases)
[![GitHub license](https://img.shields.io/github/license/mouldybread/DisplayLauncher?style=for-the-badge)](https://github.com/mouldybread/DisplayLauncher/blob/master/LICENSE)
[![GitHub issues](https://img.shields.io/github/issues/mouldybread/DisplayLauncher?style=for-the-badge)](https://github.com/mouldybread/DisplayLauncher/issues)

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/logo-dark.svg">
  <img src="docs/images/logo-light.svg" alt="Display Launcher logo" height="200">
</picture>

# Display Launcher
</div>

<img align="right" width="420" src="docs/images/web-panel.png" alt="The Display Launcher web control panel showing a list of installed apps with Launch buttons">
A headless Android launcher designed for digital signage, kiosks, and remote displays. Controls application execution via a local HTTP API or browser-based control panel.

### Features

- REST API endpoints for programmatic application launching and intent execution.
- Embedded web interface for device management.
- Remote APK upload, installation, and package removal (opt-in, off by default).
- Six-digit access code for the web interface and API.
- Intent parameter passing (actions, data URIs, and extra key-value pairs).
- Appears in Home Assistant as an ESPHome device (opt-in, off by default), with an app select and a launch service. See [docs/esphome.md](./docs/esphome.md).

<br clear="right">

## Security

The web interface and every API endpoint except `GET /api/health` need the device's six-digit access code. Open the settings overlay on the device (see [UI Access](#ui-access)) to see it.

- Browsers log in once with the code and get a session cookie that lasts a year.
- Scripts and Home Assistant send the code in an `X-Access-Code` header on every request.
- Five wrong codes from one address lock that address out for a minute, doubling up to an hour. Twenty wrong codes in ten minutes lock everyone out for the rest of that window.
- **New code** in the settings overlay replaces the code and logs out every browser.
- Remote APK install and uninstall are off until you turn on **Remote install** in the settings overlay.
- **Web server** in the settings overlay turns remote control off entirely.

> [!WARNING]
> The server uses plain HTTP. Anyone who can watch traffic on your network can read the code and session cookies. Use it only on a network you trust, and do not expose port 9091, or the ESPHome port 6053, to the internet or port-forward them. See [SECURITY.md](./SECURITY.md).

### Upgrading from 0.3.x

Earlier versions had no authentication. After upgrading, the web server is still on, but every client needs the code:

1. Open the settings overlay on the device and note the code.
2. Browsers: reload the page and log in with the code.
3. Home Assistant and scripts: add `X-Access-Code: <code>` to every request ([HomeAssistant.md](./HomeAssistant.md), [API.md](./API.md)). Use the device's IP address, not a hostname: requests that name the device by hostname are refused.
4. If you upload or uninstall apps remotely, turn on **Remote install** on the device.
5. Check the HTTP status, not only `"success"`. A launch that fails now returns `4xx` or `5xx` instead of `200` with `"success": false`, and uninstall and upload return `202` because they only open a dialog on the device. A `launch-intent` request with `data` and no `action` is now a `VIEW` intent. See [API.md](./API.md#status-codes).

## Installation

### Requirements

- Android 10 (API 29) or higher.
- Android 14+ recommended for full foreground service type compliance.
- Android 7.0 to 9 devices cannot install releases after v0.3.3. v0.3.3 is the last release for them and has no access code (see [Upgrading from 0.3.x](#upgrading-from-03x)), so use it only on a network you trust.

### Verifying the Download

Releases after v0.3.3 carry a signed build provenance attestation. With the [GitHub CLI](https://cli.github.com/) installed and signed in, check the APK before installing it:

```bash
gh attestation verify DisplayLauncher-vX.Y.Z.apk --repo mouldybread/DisplayLauncher
```

The check passes when GitHub holds a signed record that this repository's release workflow built that exact file. Each release also has a `.sha256` file: `sha256sum -c DisplayLauncher-vX.Y.Z.apk.sha256`. See [docs/releasing.md](./docs/releasing.md) for details.

### Setup Procedure

1. Install the APK package on the target device.
2. Launch the application locally.
3. Press **D-Pad DOWN** 3 times rapidly (or tap the center of the screen 3 times within 1 second) to invoke the settings UI.
4. Select **"Set as Default Launcher"** to register the app as the system home handler.

## Usage

### UI Access

To open the settings interface on a headless display:

1. Return to the home screen (renders a black background).
2. Press **D-Pad DOWN** 3 times quickly (or tap the center of the display 3 times within 1 second).
3. The overlay shows the web address and the access code, with these buttons:
   - **New code**: press twice to replace the code. Every browser is logged out and every script needs the new code.
   - **Web server: On/Off**: turns the web server and API on or off.
   - **Remote install: On/Off**: allows APK upload and uninstall from the web interface and API. Off by default.
   - **ESPHome: On/Off**: turns the ESPHome server on or off. Home Assistant connects to it. Off by default.
4. Select **"Hide UI"** to return to headless mode.


### Web Interface

Access the control panel from a browser on the local network and log in with the access code:

```text
http://[device-ip-address]:9091
```

Use the device's IP address. Requests that name the device by hostname are refused, which protects against DNS rebinding.

### REST API Reference

Every request below needs the `X-Access-Code` header (or a browser session). See [API.md](./API.md) for status codes and limits. In short: `200` means the action ran, `202` means a dialog is open on the device and someone has to confirm it there, `400` is an invalid request, `404` is an app or activity that does not exist, and `500` is a device failure. The body is always `{"success": ..., "message": ...}`.

#### Get Installed Applications

```http
GET http://[device-ip]:9091/api/apps
X-Access-Code: 123456
```

**Response:**
```json
[
  {
    "name": "Chrome",
    "packageName": "com.android.chrome"
  }
]
```

#### Launch Application

```http
POST http://[device-ip]:9091/api/launch
Content-Type: application/json
X-Access-Code: 123456

{
  "packageName": "com.android.chrome"
}
```

#### Launch Application with Intent and Extras

```http
POST http://[device-ip]:9091/api/launch-intent
Content-Type: application/json
X-Access-Code: 123456

{
  "packageName": "com.tpn.streamviewer",
  "action": "android.intent.action.MAIN",
  "extra_string": "camera_name:FRONTDOOR"
}
```

**Intent Payload Parameters:**

| Field | Type | Description |
|---|---|---|
| `packageName` | String | Target package identifier (required). |
| `action` | String | Intent action string (e.g., `android.intent.action.VIEW`). Omitted: `VIEW` if `data` is set, otherwise the app's main screen. |
| `data` | String | Intent data URI string. |
| `extra_string` | String | Comma-separated key-value pairs for intent extras (`key:value`). Numbers and `true`/`false` are sent as numbers and booleans. |
| `extra_<key>` | String, number or boolean | One intent extra. Keeps its JSON type. |

While **Remote install** is off, install and uninstall intents and intents aimed at the package installer are refused with `403`. While it is on, they answer `202`.

#### Uninstall Application

Needs **Remote install** turned on in the settings overlay. A `202` response means the uninstall dialog is open on the device, not that the app is gone.

```http
POST http://[device-ip]:9091/api/uninstall
Content-Type: application/json
X-Access-Code: 123456

{
  "packageName": "com.example.app"
}
```

#### Upload and Install APK

Needs **Remote install** turned on in the settings overlay. The APK may be up to 200 MiB, and one upload runs at a time. A `202` response means the install dialog is open on the device.

```http
POST http://[device-ip]:9091/api/upload-apk
Content-Type: multipart/form-data
X-Access-Code: 123456
```






## Limitations

- **Default Home Requirement**: Must be registered as the default home launcher to ensure proper foreground task switching.
- **Local Network Scope**: Restricted to local network interfaces; plain HTTP only, with no TLS/HTTPS support.
- **User Prompts**: Package installation and removal actions require manual confirmation via system dialogs on the physical display. The API answers `202` once the dialog is open and cannot see the outcome.




## Troubleshooting

- **Service Persistence**: Ensure battery optimization is disabled for the application if the OS terminates the background service.
- **Network Validation**: Verify interface connectivity and local port availability (`9091`).
- **Logcat Verification**: Inspect logs using `adb logcat | grep DisplayLauncher`.




## Examples

### cURL

```bash
# Launch Chrome
curl -X POST http://192.168.1.100:9091/api/launch -H 'X-Access-Code: 123456' -H "Content-Type: application/json" -d '{"packageName":"com.android.chrome"}'

# Launch Intent with Extras
curl -X POST http://192.168.1.100:9091/api/launch-intent -H 'X-Access-Code: 123456' -H "Content-Type: application/json" -d '{"packageName":"com.tpn.streamviewer","action":"android.intent.action.MAIN","extra_string":"camera_name:FRONTDOOR"}'
```

### Python

```python
import requests

requests.post('http://192.168.1.100:9091/api/launch',
              headers={'X-Access-Code': '123456'},
              json={'packageName': 'com.android.chrome'})
```

---

## Documentation

- **[API Reference](./API.md)** - Detailed REST API endpoint specification.
- **[Home Assistant Integration Guide](./HomeAssistant.md)** - Integration examples for automation platforms.
- **[ESPHome Guide](./docs/esphome.md)** - Add the device to Home Assistant as an ESPHome device, with an encryption key.
- **[Security Policy](./SECURITY.md)** - Security model and how to report a vulnerability.
- **[Releasing](./docs/releasing.md)** - How releases are built, signed, attested and verified.
