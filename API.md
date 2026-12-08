# Display Launcher REST API Reference

Complete REST API documentation for Display Launcher.

## Base URL

```text
http://[device-ip]:9091
```

Default port: `9091`

Use the device's IP address. The server refuses any request whose `Host` header is not one of the device's own addresses (or `localhost`/`127.0.0.1`) on port 9091, which protects against DNS rebinding. Hostnames such as `tv.lan` are refused with `403`.

---

## Authentication

Every endpoint except `GET /api/health` needs the device's six-digit access code. The code is shown in the settings overlay on the device (press D-pad down three times on the home screen). **New code** in the overlay replaces it and ends every browser session.

There are two ways to send it:

- **Header (scripts, Home Assistant):** send `X-Access-Code: 123456` on every request.
- **Session (browsers):** `POST /api/login` with the code. The response sets a `dl_session` cookie (`HttpOnly`, `SameSite=Strict`, valid for one year). The built-in web interface does this for you.

Wrong codes are rate limited by source address. Five wrong codes lock that address out for 60 seconds; each further lockout doubles, up to one hour. A correct code clears the record. Twenty wrong codes from any addresses within ten minutes lock everyone out until the oldest falls out of the window. While locked out, even the right code gets `429` with a `Retry-After` header in seconds.

> [!WARNING]
> The server uses plain HTTP. The code and session cookies cross the network unencrypted, so use it only on a network you trust and never expose port 9091 to the internet.

## Request Rules

These checks run before the code is checked and before any request body is read:

- `Host` must be a device address on port 9091, or the request gets `403`.
- Only `GET`, `HEAD` and `POST` are accepted; other methods (including `OPTIONS`) get `405`. No CORS headers are sent, so pages on other origins cannot read responses.
- A `POST` that carries an `Origin` header, or a `Referer` when there is no `Origin`, must come from `http://<device-ip>:9091`, or it gets `403`. Requests without either header, such as `curl` and Home Assistant, are allowed and still need the code.
- JSON and form bodies may be at most 16 KiB (`413` otherwise). `POST /api/upload-apk` needs a `Content-Length` (`411` otherwise) and may carry an APK of up to 200 MiB (`413` otherwise).

## Status Codes

| Status | Meaning |
|---|---|
| `200` | The request was handled. For `POST` endpoints, check the `success` field; ordinary failures such as an unknown package still return `200` with `"success": false`. |
| `401` | The code is missing or wrong, or the session has ended. |
| `403` | Unrecognized `Host`, cross-origin `POST`, or a package operation while **Remote install** is off. |
| `404` | Unknown path, or a known path with the wrong method. |
| `405` | Method other than `GET`, `HEAD` or `POST`. |
| `409` | Another APK upload is already running. |
| `411` | APK upload without `Content-Length`. |
| `413` | Body or upload too large. |
| `429` | Too many wrong codes. Wait for the number of seconds in `Retry-After`. |

Error responses use the same JSON shape: `{"success": false, "message": "..."}`. Messages never include the code, tokens or internal error details; unexpected errors return `"Internal error. Check the device log."`.

## Migrating from 0.3.x

Versions before this change had no authentication. After upgrading, the web server stays on, but every client needs the code:

1. Read the code from the settings overlay on the device.
2. Add `X-Access-Code: <code>` to every script and Home Assistant `rest_command` (see [HomeAssistant.md](./HomeAssistant.md)). Use a separate code per device.
3. Address the device by IP address, not hostname.
4. Treat `401`, `403` and `429` as failures in addition to `"success": false`.
5. Remote APK upload and uninstall are now off by default. Turn on **Remote install** in the settings overlay if you use them.
6. Browser pages on other origins can no longer call the API directly. Use the built-in web interface or call the API from a server or script.

---

## Endpoints

### GET /api/health

Public; needs no code. Returns `200` while the server is running.

```json
{
  "success": true,
  "message": "Server is running"
}
```

---

### POST /api/login

Exchanges the code for a browser session. Accepts JSON (`{"code": "123456"}`) or a form field (`code=123456`).

```http
POST /api/login HTTP/1.1
Host: [device-ip]:9091
Content-Type: application/json

{
  "code": "123456"
}
```

**Response:** `200` with `{"success": true, "message": "Logged in"}` and

```http
Set-Cookie: dl_session=<token>; Max-Age=31536000; Path=/; HttpOnly; SameSite=Strict
```

A fresh token is issued on every login. Wrong codes get `401`; lockouts get `429` with `Retry-After`.

---

### POST /api/logout

Ends the current browser session and clears the cookie.

---

### GET /api/settings

Returns the device settings the web interface needs.

```json
{
  "remotePackageOps": false
}
```

---

### GET /api/apps

Get a list of all installed launchable applications.

**Request:**

```http
GET /api/apps HTTP/1.1
Host: [device-ip]:9091
X-Access-Code: 123456
```

**Response:**

```json
[
  {
    "name": "Chrome",
    "packageName": "com.android.chrome"
  },
  {
    "name": "YouTube",
    "packageName": "com.google.android.youtube"
  }
]
```

**Status Codes:**
- `200 OK` - Success
- `401`, `429` - see [Status Codes](#status-codes)

---

### POST /api/launch

Launch an application by package name.

**Request:**

```http
POST /api/launch HTTP/1.1
Host: [device-ip]:9091
X-Access-Code: 123456
Content-Type: application/json

{
  "packageName": "com.android.chrome"
}
```

**Response:**

```json
{
  "success": true,
  "message": "App launched successfully"
}
```

**Status Codes:**
- `200 OK` - Success or failure (check `success` field)
- `401`, `403`, `413`, `429` - see [Status Codes](#status-codes)

**Error Response:**

```json
{
  "success": false,
  "message": "Failed to launch app"
}
```

---

### POST /api/launch-intent

Launch an application with a custom Android intent (deep links, URLs, etc.) and optional intent extras.

**Request:**

```http
POST /api/launch-intent HTTP/1.1
Host: [device-ip]:9091
X-Access-Code: 123456
Content-Type: application/json

{
  "packageName": "com.google.android.youtube",
  "action": "android.intent.action.VIEW",
  "data": "vnd.youtube://dQw4w9WgXcQ"
}
```

**With Intent Extras (Method 1 - Comma-Separated String):**

```json
{
  "packageName": "com.tpn.streamviewer",
  "action": "android.intent.action.MAIN",
  "data": "",
  "extra_string": "camera_name:FRONTDOOR,protocol:mse"
}
```

**With Intent Extras (Method 2 - Individual Parameters):**

```json
{
  "packageName": "com.tpn.streamviewer",
  "action": "android.intent.action.MAIN",
  "data": "",
  "extra_camera_name": "FRONTDOOR",
  "extra_protocol": "mse"
}
```

**Parameters:**

| Field | Type | Required | Description |
|---|---|---|---|
| `packageName` | string | Yes | Target app package name |
| `action` | string | No | Android intent action (default: `android.intent.action.MAIN`) |
| `data` | string | No | Intent data URI (e.g., YouTube video ID, URL, deep link) |
| `extra_string` | string | No | Comma-separated key:value pairs for intent extras |
| `extra_*` | string | No | Individual intent extras (e.g., `extra_camera_name`) |

While **Remote install** is off, this endpoint refuses with `403` any intent whose action is `android.intent.action.DELETE`, `android.intent.action.UNINSTALL_PACKAGE` or `android.intent.action.INSTALL_PACKAGE`, and any intent aimed at the system package installer.

**Intent Extras Format:**

There are two ways to pass intent extras:

1. **Comma-Separated String** (recommended for multiple extras):
```json
"extra_string": "key1:value1,key2:value2,key3:value3"
```

2. **Individual Parameters** (recommended for single extras):
```json
"extra_key1": "value1",
"extra_key2": "value2"
```

**Response:**

```json
{
  "success": true,
  "message": "App launched successfully with intent"
}
```

**Common Intent Actions:**

| Action | Description |
|---|---|
| `android.intent.action.VIEW` | View content (URLs, videos, etc.) |
| `android.intent.action.MAIN` | Launch main activity |
| `android.intent.action.SEARCH` | Open search |

**Intent Data Examples:**

| Type | Example |
|---|---|
| YouTube video | `vnd.youtube://VIDEO_ID` |
| URL | `https://example.com` |
| Deep link | `app://path/to/content` |
| Camera stream | Empty string with extras: `"data": "", "extra_string": "camera_name:FRONT"` |

**Intent Extras Use Cases:**

| Use Case | Example |
|---|---|
| Launch camera app with specific camera | `{"packageName":"com.tpn.streamviewer","action":"android.intent.action.MAIN","extra_string":"camera_name:FRONTDOOR"}` |
| Launch app with multiple parameters | `{"packageName":"com.example.app","extra_string":"mode:fullscreen,theme:dark"}` |
| Launch app with single parameter | `{"packageName":"com.example.app","extra_mode":"fullscreen"}` |

**Status Codes:**
- `200 OK` - Success or failure (check `success` field)
- `401`, `403`, `413`, `429` - see [Status Codes](#status-codes)

---

### POST /api/uninstall

Trigger the uninstall dialog for an application. Needs **Remote install** turned on in the settings overlay; otherwise `403`.

**Request:**

```http
POST /api/uninstall HTTP/1.1
Host: [device-ip]:9091
X-Access-Code: 123456
Content-Type: application/json

{
  "packageName": "com.example.app"
}
```

**Response:**

```json
{
  "success": true,
  "message": "Uninstall dialog opened"
}
```

**Important Notes:**
- The uninstall dialog appears **on the device screen**
- User must manually confirm uninstallation
- This is an Android security requirement

**Status Codes:**
- `200 OK` - Success or failure (check `success` field)
- `401`, `403`, `413`, `429` - see [Status Codes](#status-codes)

**Error Response:**

```json
{
  "success": false,
  "message": "Package name is required"
}
```

---

### POST /api/upload-apk

Upload and install an APK file. Needs **Remote install** turned on in the settings overlay; otherwise `403`.

**Request:**

```http
POST /api/upload-apk HTTP/1.1
Host: [device-ip]:9091
X-Access-Code: 123456
Content-Type: multipart/form-data; boundary=----WebKitFormBoundary

------WebKitFormBoundary
Content-Disposition: form-data; name="file"; filename="app.apk"
Content-Type: application/vnd.android.package-archive

[BINARY DATA]
------WebKitFormBoundary--
```

**cURL Example:**

```bash
curl -X POST http://192.168.1.100:9091/api/upload-apk -H 'X-Access-Code: 123456' -F "file=@/path/to/app.apk"
```

**Response:**

```json
{
  "success": true,
  "message": "Install dialog opened for uploaded APK"
}
```

**Important Notes:**
- The install dialog appears **on the device screen**
- User must manually confirm installation
- The uploaded file is saved under a name chosen by the device, and staged APKs are deleted after 10 minutes
- The APK may be up to 200 MiB; larger uploads get `413`
- One upload runs at a time; a second gets `409`

**Status Codes:**
- `200 OK` - Success or failure (check `success` field)
- `401`, `403`, `409`, `411`, `413`, `429` - see [Status Codes](#status-codes)

**Error Response:**

```json
{
  "success": false,
  "message": "No file uploaded"
}
```

---

## Examples

### cURL

Replace `123456` with your device's code.

```bash
# Get all apps
curl -H 'X-Access-Code: 123456' http://192.168.1.100:9091/api/apps

# Launch Chrome
curl -X POST http://192.168.1.100:9091/api/launch \
  -H 'X-Access-Code: 123456' \
  -H "Content-Type: application/json" \
  -d '{"packageName":"com.android.chrome"}'

# Open YouTube video
curl -X POST http://192.168.1.100:9091/api/launch-intent \
  -H 'X-Access-Code: 123456' \
  -H "Content-Type: application/json" \
  -d '{"packageName":"com.google.android.youtube","action":"android.intent.action.VIEW","data":"vnd.youtube://dQw4w9WgXcQ"}'

# Launch camera app with specific camera (comma-separated)
curl -X POST http://192.168.1.100:9091/api/launch-intent \
  -H 'X-Access-Code: 123456' \
  -H "Content-Type: application/json" \
  -d '{"packageName":"com.tpn.streamviewer","action":"android.intent.action.MAIN","data":"","extra_string":"camera_name:FRONTDOOR"}'

# Launch camera app with specific camera (individual parameters)
curl -X POST http://192.168.1.100:9091/api/launch-intent \
  -H 'X-Access-Code: 123456' \
  -H "Content-Type: application/json" \
  -d '{"packageName":"com.tpn.streamviewer","action":"android.intent.action.MAIN","data":"","extra_camera_name":"FRONTDOOR"}'

# Launch app with multiple extras
curl -X POST http://192.168.1.100:9091/api/launch-intent \
  -H 'X-Access-Code: 123456' \
  -H "Content-Type: application/json" \
  -d '{"packageName":"com.tpn.streamviewer","action":"android.intent.action.MAIN","extra_string":"camera_name:FRONT,protocol:mse,timeout:30"}'

# Uninstall app
curl -X POST http://192.168.1.100:9091/api/uninstall \
  -H 'X-Access-Code: 123456' \
  -H "Content-Type: application/json" \
  -d '{"packageName":"com.example.app"}'

# Upload APK
curl -X POST http://192.168.1.100:9091/api/upload-apk \
  -H 'X-Access-Code: 123456' \
  -F "file=@app.apk"
```

### Python

```python
import requests

BASE_URL = "http://192.168.1.100:9091"

session = requests.Session()
session.headers["X-Access-Code"] = "123456"  # the code from the device

# Get all apps
response = session.get(f"{BASE_URL}/api/apps")
apps = response.json()
print(apps)

# Launch app
response = session.post(
    f"{BASE_URL}/api/launch", json={"packageName": "com.android.chrome"}
)
print(response.json())

# Launch with intent
response = session.post(
    f"{BASE_URL}/api/launch-intent",
    json={
        "packageName": "com.google.android.youtube",
        "action": "android.intent.action.VIEW",
        "data": "vnd.youtube://dQw4w9WgXcQ",
    },
)
print(response.json())

# Launch camera app with extras (comma-separated)
response = session.post(
    f"{BASE_URL}/api/launch-intent",
    json={
        "packageName": "com.tpn.streamviewer",
        "action": "android.intent.action.MAIN",
        "data": "",
        "extra_string": "camera_name:FRONTDOOR",
    },
)
print(response.json())

# Launch camera app with extras (individual)
response = session.post(
    f"{BASE_URL}/api/launch-intent",
    json={
        "packageName": "com.tpn.streamviewer",
        "action": "android.intent.action.MAIN",
        "data": "",
        "extra_camera_name": "FRONTDOOR",
        "extra_protocol": "mse",
    },
)
print(response.json())

# Uninstall app
response = session.post(
    f"{BASE_URL}/api/uninstall", json={"packageName": "com.example.app"}
)
print(response.json())

# Upload APK
with open("app.apk", "rb") as f:
    files = {"file": f}
    response = session.post(f"{BASE_URL}/api/upload-apk", files=files)
    print(response.json())
```

### JavaScript (Node.js 18+)

Run this from a server or script. A web page on another origin cannot call the API: the server sends no CORS headers and refuses cross-origin `POST`s.

```javascript
const BASE_URL = 'http://192.168.1.100:9091';
const AUTH = { 'X-Access-Code': '123456' }; // the code from the device

// Get all apps
fetch(`${BASE_URL}/api/apps`, { headers: AUTH })
  .then(r => r.json())
  .then(apps => console.log(apps));

// Launch app
fetch(`${BASE_URL}/api/launch`, {
  method: 'POST',
  headers: { ...AUTH, 'Content-Type': 'application/json' },
  body: JSON.stringify({ packageName: 'com.android.chrome' })
})
.then(r => r.json())
.then(data => console.log(data));

// Launch with intent
fetch(`${BASE_URL}/api/launch-intent`, {
  method: 'POST',
  headers: { ...AUTH, 'Content-Type': 'application/json' },
  body: JSON.stringify({
    packageName: 'com.google.android.youtube',
    action: 'android.intent.action.VIEW',
    data: 'vnd.youtube://dQw4w9WgXcQ'
  })
})
.then(r => r.json())
.then(data => console.log(data));

// Launch camera app with extras (comma-separated)
fetch(`${BASE_URL}/api/launch-intent`, {
  method: 'POST',
  headers: { ...AUTH, 'Content-Type': 'application/json' },
  body: JSON.stringify({
    packageName: 'com.tpn.streamviewer',
    action: 'android.intent.action.MAIN',
    data: '',
    extra_string: 'camera_name:FRONTDOOR'
  })
})
.then(r => r.json())
.then(data => console.log(data));

// Launch camera app with extras (individual)
fetch(`${BASE_URL}/api/launch-intent`, {
  method: 'POST',
  headers: { ...AUTH, 'Content-Type': 'application/json' },
  body: JSON.stringify({
    packageName: 'com.tpn.streamviewer',
    action: 'android.intent.action.MAIN',
    data: '',
    extra_camera_name: 'FRONTDOOR',
    extra_protocol: 'mse'
  })
})
.then(r => r.json())
.then(data => console.log(data));

// Uninstall app
fetch(`${BASE_URL}/api/uninstall`, {
  method: 'POST',
  headers: { ...AUTH, 'Content-Type': 'application/json' },
  body: JSON.stringify({ packageName: 'com.example.app' })
})
.then(r => r.json())
.then(data => console.log(data));

// Upload APK
const { openAsBlob } = require('node:fs'); // Node.js 19.8+
openAsBlob('app.apk').then(blob => {
  const formData = new FormData();
  formData.append('file', blob, 'app.apk');
  return fetch(`${BASE_URL}/api/upload-apk`, { method: 'POST', headers: AUTH, body: formData });
})
.then(r => r.json())
.then(data => console.log(data));
```

### Home Assistant

```yaml
# Launch camera app with specific camera
action: rest_command.display_launcher_launch_intent
data:
  device_ip: "192.168.1.100"
  package_name: "com.tpn.streamviewer"
  action: "android.intent.action.MAIN"
  data: ""
  extra_string: "camera_name:FRONTDOOR"
```

---

## Error Handling

All endpoints return JSON with a `success` boolean field (except the `GET /api/apps` and `GET /api/settings` success responses). Check the HTTP status first, then this field.

**Common Errors:**

| Error | Cause | Solution |
|---|---|---|
| `401` Access code required / Wrong access code | No `X-Access-Code` header, wrong code, or the session ended | Send the code shown on the device; after **New code**, update every client |
| `403` Unrecognized Host header | The device was addressed by hostname | Use the device's IP address |
| `403` Remote install/uninstall is turned off | Upload, uninstall or an installer intent while **Remote install** is off | Turn on **Remote install** on the device |
| `429` Too many wrong codes | Lockout after wrong codes | Wait `Retry-After` seconds, then use the right code |
| `Package name is required` | Missing `packageName` in request | Include `packageName` field |
| `Failed to launch app` | App doesn't exist or can't be launched | Verify package name is correct |
| `No file uploaded` | Missing file in upload | Include file in multipart form data |
| Intent extras not working | Malformed `extra_string` or unsupported by target app | Verify format: `key:value,key2:value2` |

---

## Intent Extras Reference

### Format Specification

**Comma-Separated String:**

```text
key1:value1,key2:value2,key3:value3