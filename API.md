# Display Launcher REST API Reference

Complete REST API documentation for Display Launcher.

## Base URL

```text
http://[device-ip]:9091
```

Default port: `9091`

Use the device's IP address. The server refuses any request whose `Host` header is not one of the device's own addresses (or `localhost`/`127.0.0.1`) on port 9091, which protects against DNS rebinding. Hostnames such as `tv.lan` are refused with `403`.

---

An OpenAPI 3 description of every route is in [docs/openapi.json](./docs/openapi.json), for generating clients or checking requests. A unit test keeps it in step with the server's routes.

## Authentication

Every endpoint except `GET /api/health` and `POST /api/login` needs the device's six-digit access code, a session made with it, or an API token. The code is shown in the settings overlay on the device (press D-pad down three times on the home screen). **New code** in the overlay replaces it, ends every browser session and removes the API token.

There are three ways to authenticate:

- **API token (Home Assistant, scripts):** send `Authorization: Bearer <token>` on every request. Make the token on the control panel (**API Token**, **Make token**) or with `POST /api/token/regenerate`. It is 64 hex characters and shown once; the device keeps only its hash. It is not rate limited, so it keeps working while wrong codes have locked other clients out. A wrong token gets `401` and never falls back to the code. Other `Authorization` schemes are ignored.
- **Header:** send `X-Access-Code: 123456` on every request.
- **Session (browsers):** `POST /api/login` with the code. The response sets a `dl_session` cookie (`HttpOnly`, `SameSite=Strict`, valid for one year). The built-in web interface does this for you.

Wrong codes are rate limited by source address. Five wrong codes lock that address out for 60 seconds; each further lockout doubles, up to one hour. A correct code clears the record. Twenty wrong codes from any addresses within ten minutes lock everyone out until the oldest falls out of the window; someone on the network can keep that going for as long as they keep sending wrong codes. An address that repeats the same wrong code, such as a script with a stale code, counts towards its own lockout but only once towards the twenty. While locked out, even the right code gets `429` with a `Retry-After` header in seconds. Requests with a session cookie or the API token are not affected.

Up to 20 browser sessions are kept. A 21st login ends the oldest session, so a script that logs in for a cookie can be logged out by logins elsewhere; scripts should use the API token instead.

> [!WARNING]
> The server uses plain HTTP. The code and session cookies cross the network unencrypted, so use it only on a network you trust and never expose port 9091, or the ESPHome port 6054, to the internet.

## Request Rules

These checks run before the code is checked and before any request body is read:

- `Host` must be a device address on port 9091, or the request gets `403`.
- Only `GET`, `HEAD` and `POST` are accepted; other methods (including `OPTIONS`) get `405`. No CORS headers are sent, so pages on other origins cannot read responses.
- A `POST` that carries an `Origin` header, or a `Referer` when there is no `Origin`, must come from `http://<device-ip>:9091`, or it gets `403`. Requests without either header, such as `curl` and Home Assistant, are allowed and still need the code.
- JSON and form bodies may be at most 16 KiB (`413` otherwise). A `POST` with `Transfer-Encoding` and no `Content-Length` (a chunked body) gets `411`. `POST /api/upload-apk` needs a `Content-Length` (`411` otherwise) and may carry an APK of up to 200 MiB (`413` otherwise).

## Status Codes

| Status | Meaning |
|---|---|
| `200` | The action ran. |
| `202` | The device opened an install or uninstall dialog and is waiting for someone to confirm it on the screen. The body has `"success": true` and `"status": "confirmation_requested"`. Nothing has been installed or removed yet. |
| `400` | The request is invalid: the body is not a JSON object, `packageName` is missing or not a string, `action` or `data` is not a string, an extra is an array, an object or `null`, or the upload has no file. |
| `401` | The code is missing or wrong, the session has ended, or the API token is wrong, replaced or removed. |
| `403` | Unrecognized `Host`, cross-origin `POST`, or a package operation while **Remote install** is off. |
| `404` | The package is not installed (or not visible to the launcher), has nothing to launch, or no activity in it handles the intent. Also an unknown path. |
| `405` | A known path with the wrong method (the `Allow` header lists the right ones), or a method other than `GET`, `HEAD` or `POST`. |
| `409` | Another APK upload is already running, or (with `"status": "probably_blocked"`) Android probably blocked a launch, install or uninstall because Display Launcher was in the background. See [Background launches](#background-launches). |
| `411` | APK upload without `Content-Length`, or a chunked `POST` body. |
| `413` | Body or upload too large. |
| `429` | Too many wrong codes. Wait for the number of seconds in `Retry-After`. Requests with a session cookie or the API token are not affected. |
| `500` | The device could not carry out the action, or the server hit an unexpected error. |

Every `POST` response keeps the same JSON shape: `{"success": true or false, "message": "..."}`. A `202` adds `"status": "confirmation_requested"`, and a blocked start adds `"status": "probably_blocked"`. Messages never include the code, tokens or internal error details; unexpected errors return `"Internal error. Check the device log."`. An unknown path returns the plain text `Not Found`.

## Background launches

From Android 10, Android drops an activity start made by an app in the background, without an error. Every launch, install and uninstall request reaches the device while Display Launcher is in the background, unless its own screen is showing. Android lets the start through when one of these is true:

- Display Launcher is on screen.
- Android 12 or newer: Display Launcher is the default home app.
- Android 10 and 11: **Display over other apps** is allowed for Display Launcher (Settings, Apps, Special app access). The permission is only declared up to Android 11.

Android 9 has no such limit, but some Android 9 firmware adds one, which the same permission lifts. When none of these hold, the device still makes the start, since another exemption may apply, but answers `409` with `"success": false` and `"status": "probably_blocked"` instead of claiming success. Over ESPHome the same case is reported as a failed action.

## Migrating from 0.3.x

Versions before this change had no authentication. After upgrading, the web server stays on, but every client needs the code:

1. Read the code from the settings overlay on the device.
2. Add `X-Access-Code: <code>` to every script and Home Assistant `rest_command` (see [HomeAssistant.md](./HomeAssistant.md)). Use a separate code per device.
3. Address the device by IP address, not hostname.
4. Check the HTTP status, not only `"success"`: failures now return `4xx` or `5xx` (see Status Codes). A client that only read the body is unaffected.
5. Remote APK upload and uninstall are now off by default. Turn on **Remote install** in the settings overlay if you use them.
6. Browser pages on other origins can no longer call the API directly. Use the built-in web interface or call the API from a server or script.
7. Do not treat `202` as "done". Install and uninstall only open a dialog on the device.
8. A `launch-intent` request with `data` and no `action` is now a `VIEW` intent. Before, the data was dropped and the app's main screen opened.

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

Get a list of all installed launchable applications: apps with a launcher activity, including Android TV apps that only declare the TV launcher category (`LEANBACK_LAUNCHER`). A launch opens the app's launcher activity, or its TV one when it has no other.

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
- `401`, `405`, `429`, `500` - see [Status Codes](#status-codes)

---

### GET /api/icon

Returns an app's launcher icon as a PNG image, 96 by 96 pixels. The web interface shows it at the left of each app. Name the app in the `package` query parameter, using a `packageName` from `GET /api/apps`.

**Request:**

```http
GET /api/icon?package=com.android.chrome HTTP/1.1
Host: [device-ip]:9091
X-Access-Code: 123456
```

**Response:** `200` with `Content-Type: image/png` and the image as the body. Unlike every other response, it carries `Cache-Control: private, max-age=600`, so a browser keeps the icon for ten minutes. An app that is updated gets a fresh icon once that time has passed.

**Status Codes:**
- `200 OK` - The icon
- `400` - The `package` parameter is missing or is not a package name (letters, digits, dots and underscores, up to 255 characters)
- `404` - The app is not installed or not visible to the launcher
- `500` - The device could not read the icon
- `401`, `405`, `429` - see [Status Codes](#status-codes)

**Error Response (`404`):**

```json
{
  "success": false,
  "message": "No icon for this app"
}
```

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
- `200 OK` - The app was launched
- `400` - Invalid JSON, or `packageName` is missing, empty or not a string
- `404` - The app is not installed or has nothing to launch
- `500` - The device failed to start the app
- `409` - Android probably blocked the start (`"status": "probably_blocked"`, see [Background launches](#background-launches))
- `401`, `403`, `405`, `413`, `429` - see [Status Codes](#status-codes)

**Error Response (`404`):**

```json
{
  "success": false,
  "message": "App not found or it has nothing to launch"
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
| `action` | string | No | Android intent action. Blank counts as omitted. When omitted: `android.intent.action.VIEW` if `data` is set, otherwise the app's main entry (same as `android.intent.action.MAIN`) |
| `data` | string | No | Intent data URI (e.g., YouTube video ID, URL, deep link). Blank counts as omitted |
| `extra_string` | string | No | Comma-separated key:value pairs for intent extras |
| `extra_*` | string, number or boolean | No | Individual intent extras (e.g., `extra_camera_name`). Keeps its JSON type |

While **Remote install** is off, this endpoint refuses with `403` any intent whose action is `android.intent.action.DELETE`, `android.intent.action.UNINSTALL_PACKAGE` or `android.intent.action.INSTALL_PACKAGE`, and any intent aimed at the system package installer. While it is on, those intents answer `202` because they only open a dialog.

Apart from that, this endpoint can start any exported activity with any action, data and extras; that is what it is for. It is protected by the access code, not by a list of allowed intents. Some intents open screens that can lead to a package change, for example `android.settings.APPLICATION_DETAILS_SETTINGS`, which has an Uninstall button; anything destructive there still needs someone to confirm it on the device.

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

See [Intent Extras Reference](#intent-extras-reference) for how values are typed.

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
- `200 OK` - The intent was started
- `202` - A package-operation intent opened a dialog on the device; it needs confirming there
- `400` - Invalid JSON, a missing or non-string `packageName`, a non-string `action`, `data` or `extra_string`, or an extra that is an array, an object, `null` or a number that does not fit
- `404` - The app is not installed or has nothing to launch, or no activity in it handles the intent
- `500` - The device failed to start the intent
- `409` - Android probably blocked the start (`"status": "probably_blocked"`, see [Background launches](#background-launches))
- `401`, `403`, `405`, `413`, `429` - see [Status Codes](#status-codes)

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

**Response (`202`):**

```json
{
  "success": true,
  "status": "confirmation_requested",
  "message": "Uninstall dialog opened on the device. Confirm it there."
}
```

**Important Notes:**
- The uninstall dialog appears **on the device screen**
- User must manually confirm uninstallation
- This is an Android security requirement
- `202` means the dialog is open. The server cannot see whether the user confirms, so read `GET /api/apps` again if you need to know

**Status Codes:**
- `202` - The dialog was opened
- `400` - Invalid JSON, or `packageName` is missing, empty or not a string
- `500` - The device could not open the dialog
- `409` - Android probably blocked the start (`"status": "probably_blocked"`, see [Background launches](#background-launches))
- `401`, `403`, `405`, `413`, `429` - see [Status Codes](#status-codes)

**Error Response (`400`):**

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

**Response (`202`):**

```json
{
  "success": true,
  "status": "confirmation_requested",
  "message": "Install dialog opened on the device for the uploaded APK. Confirm it there."
}
```

**Important Notes:**
- The install dialog appears **on the device screen**
- User must manually confirm installation
- `202` means the dialog is open, not that the app is installed
- The uploaded file is saved under a name chosen by the device, and staged APKs are deleted after 10 minutes
- The APK may be up to 200 MiB; larger uploads get `413`
- One upload runs at a time; a second gets `409`

**Status Codes:**
- `202` - The dialog was opened
- `400` - The request has no file part
- `500` - The device could not open the dialog
- `409` - Another upload is running, or Android probably blocked the dialog (`"status": "probably_blocked"`)
- `401`, `403`, `405`, `409`, `411`, `413`, `429` - see [Status Codes](#status-codes)

**Error Response (`400`):**

```json
{
  "success": false,
  "message": "No file uploaded"
}
```

---

### GET /api/esphome/status

Shows whether the ESPHome server (the native API that Home Assistant connects to, on port 6054, or the next free port) is on and what it is doing. The control panel's ESPHome box reads this every 5 seconds while it is open. It never contains the encryption key.

```json
{
  "enabled": true,
  "running": true,
  "name": "display-launcher-1a2b",
  "port": 6054,
  "clients": 1
}
```

`enabled` is the on-device setting. `running` is whether the server is listening now, so `enabled: true` with `running: false` means the port could not be opened and the app is retrying. `clients` is the number of connected ESPHome clients.

**Status Codes:**
- `200 OK` - Success
- `401`, `405`, `429` - see [Status Codes](#status-codes)
- `503` - ESPHome control is not available

---

### POST /api/esphome/settings

Turns the ESPHome server on or off. The setting is saved first, then the server is started or stopped to match, so the answer says what is running now.

```http
POST /api/esphome/settings HTTP/1.1
Host: [device-ip]:9091
X-Access-Code: 123456
Content-Type: application/json

{
  "enabled": true
}
```

`enabled` must be the JSON value `true` or `false`. A missing field, a string, a number or `null` is refused with `400` and changes nothing.

**Response:**

```json
{
  "success": true,
  "message": "ESPHome turned on",
  "enabled": true,
  "running": true,
  "name": "display-launcher-1a2b",
  "port": 6054,
  "clients": 0
}
```

**Status Codes:**
- `200 OK` - The setting was saved
- `400` - Invalid JSON, or `enabled` is not `true` or `false`
- `401`, `403`, `405`, `413`, `429` - see [Status Codes](#status-codes)
- `503` - ESPHome control is not available

---

### GET /api/esphome/key

Returns the encryption key that Home Assistant asks for when it adds the device. The key is made on first use. It works whether or not ESPHome is turned on. The response is sent with `Cache-Control: no-store`.

```json
{
  "key": "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA="
}
```

> [!WARNING]
> The key opens the ESPHome API. It is the only route that returns it besides `POST /api/esphome/regenerate-key`, and it crosses the network unencrypted like every other response. Do not log it or keep it in scripts.

**Status Codes:**
- `200 OK` - Success
- `401`, `405`, `429` - see [Status Codes](#status-codes)
- `503` - ESPHome control is not available

---

### POST /api/esphome/regenerate-key

Replaces the key and closes every connected ESPHome client. The new key is saved before any client is closed, so a client that reconnects at once is held to the new key. Home Assistant needs the new key before it can connect again. The body is ignored.

**Response:**

```json
{
  "success": true,
  "message": "New key saved",
  "key": "ZGVmZ2hpamtsbW5vcHFyc3R1dnd4eXphYmNkZWZnaGk=",
  "disconnected": 1
}
```

`disconnected` is the number of clients that were closed.

**Status Codes:**
- `200 OK` - The new key was saved
- `401`, `403`, `405`, `429` - see [Status Codes](#status-codes)
- `503` - ESPHome control is not available

---

### GET /api/token

Whether an API token exists. It never returns the token.

**Response:**

```json
{"exists": true}
```

**Status Codes:**
- `200 OK` - Success
- `401`, `403`, `405`, `429` - see [Status Codes](#status-codes)

---

### POST /api/token/regenerate

Makes a new API token, replacing any old one, which stops working at once. This is the only answer that holds the token. The body is ignored.

**Response:**

```json
{
  "success": true,
  "message": "New API token made. It is shown once",
  "token": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
}
```

**Status Codes:**
- `200 OK` - The new token was saved
- `401`, `403`, `405`, `429` - see [Status Codes](#status-codes)

---

### POST /api/token/revoke

Removes the API token. Requests that send it get `401` from then on. The body is ignored.

**Response:**

```json
{"success": true, "message": "API token removed"}
```

**Status Codes:**
- `200 OK` - The token was removed (or there was none)
- `401`, `403`, `405`, `429` - see [Status Codes](#status-codes)

---

## Examples

### cURL

Replace `123456` with your device's code.

```bash
# Get all apps
curl -H 'X-Access-Code: 123456' http://192.168.1.100:9091/api/apps

# Save an app's icon as a PNG file
curl -H 'X-Access-Code: 123456' -o chrome.png 'http://192.168.1.100:9091/api/icon?package=com.android.chrome'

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

# Uninstall app (202 means the dialog is open on the device)
response = session.post(
    f"{BASE_URL}/api/uninstall", json={"packageName": "com.example.app"}
)
print(response.status_code, response.json())

# Upload APK
with open("app.apk", "rb") as f:
    files = {"file": f}
    response = session.post(f"{BASE_URL}/api/upload-apk", files=files)
    print(response.status_code, response.json())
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

// Uninstall app (202 means the dialog is open on the device)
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

All endpoints return JSON with a `success` boolean field (except the `GET /api/apps` and `GET /api/settings` success responses, the `GET /api/icon` success response, which is a PNG image, and the plain text `Not Found` for an unknown path). Check the HTTP status first, then this field.

**Common Errors:**

| Error | Cause | Solution |
|---|---|---|
| `401` Access code required / Wrong access code | No `X-Access-Code` header, wrong code, or the session ended | Send the code shown on the device; after **New code**, update every client |
| `403` Unrecognized Host header | The device was addressed by hostname | Use the device's IP address |
| `403` Remote install/uninstall is turned off | Upload, uninstall or an installer intent while **Remote install** is off | Turn on **Remote install** on the device |
| `405` Method not allowed | A known path called with the wrong method | Use the method in the `Allow` header |
| `429` Too many wrong codes | Lockout after wrong codes | Wait `Retry-After` seconds, then use the right code |
| `400` Package name is required | Missing or empty `packageName` in request | Include `packageName` field |
| `400` ... must be a string | `packageName`, `action`, `data` or `extra_string` has another type | Send a JSON string |
| `400` extra_... must be a string, number or boolean | An extra is an array, an object or `null` | Send a string, number or boolean |
| `404` App not found or it has nothing to launch | The package is not installed, or has no launcher activity | Verify the package name; check `GET /api/apps` |
| `404` App or matching activity not found | No activity in the app handles the intent | Check the action and data the app supports |
| `500` Failed to launch app | The device failed to start the app | Check the device log |
| `400` No file uploaded | Missing file in upload | Include file in multipart form data |
| Intent extras not working | Malformed `extra_string` or unsupported by target app | Verify format: `key:value,key2:value2` |

---

## Intent Extras Reference

### Format Specification

**Comma-Separated String:**

```text
key1:value1,key2:value2,key3:value3
```

Each pair is split at its first colon, so a value can contain colons. Pairs without a colon are ignored. Keys and values are trimmed.

**Individual Parameters:** every field named `extra_<key>` becomes an extra named `<key>`. An individual parameter overrides a comma-separated pair with the same key.

### Value Types

| Where | Value | Type sent to the app |
|---|---|---|
| `extra_string` | `true` or `false` (any case) | Boolean |
| `extra_string` | A canonical integer such as `30` or `-4` | Int, or Long if it does not fit an Int |
| `extra_string` | A canonical decimal such as `1.5` | Double |
| `extra_string` | Anything else, such as `007`, `1e3`, `NaN`, `.5` or `0x10` | String |
| `extra_*` | A JSON string | String, even if it looks like a number: `"007"` stays `"007"` |
| `extra_*` | A JSON boolean | Boolean |
| `extra_*` | A JSON whole number | Int, or Long if it does not fit an Int |
| `extra_*` | A JSON number with a fraction or an exponent | Double |
| `extra_*` | An array, an object or `null` | Refused with `400` |

To send a value as text when it looks like a number, use an individual parameter with a JSON string. A whole number too large for a Long, or a number that is not finite, is refused with `400`.
