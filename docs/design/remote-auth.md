# Remote access control (issue #3)

Status: implemented in `feature/3-remote-auth`. This document covers checkpoint 1 of #3. It records the model, the parameters and the decisions taken in the review on #3. Statuses and results of the handlers are described in [http-api.md](./http-api.md).

## Threat model

The web server listens on port 9091 on every interface, over plain HTTP. Before this change, anyone who could reach the port could list apps, launch any app with any intent, open install and uninstall dialogs, and fill storage with uploads. A web page in a browser on the same network could do the same through cross-site requests or DNS rebinding.

After this change:

- Every request needs a six-digit access code, with two exceptions: the login endpoint and the static files the login page uses. `/api/health` also stays public, for liveness checks.
- Browser pages from other origins, and other hostnames pointed at the device, are refused before the code is checked.
- Install and uninstall from the network are a separate setting, off by default.

Out of scope (settled): HTTPS/TLS. The code and the session cookie travel in clear text, so anyone who can watch the network can read them. The README and API.md say so, and tell users to run the server only on a trusted network.

## Routes

| Route | Method | Access |
|---|---|---|
| `/api/health` | GET | Public (Host check still applies) |
| `/api/login` | POST | Public; checks the code and is rate limited |
| `/login.js`, `/session.js`, `/style.css` | GET | Public static assets for the login page |
| `/` | GET | Control panel when authenticated, login page otherwise |
| `/app.js` | GET | Protected |
| `/api/apps` | GET | Protected |
| `/api/settings` | GET | Protected; reports whether remote install/uninstall is on |
| `/api/launch` | POST | Protected |
| `/api/launch-intent` | POST | Protected; installer intents refused while remote install/uninstall is off |
| `/api/uninstall` | POST | Protected, and needs remote install/uninstall on |
| `/api/upload-apk` | POST | Protected, and needs remote install/uninstall on |
| `/api/logout` | POST | Protected |
| `/api/token` | GET | Protected; whether an API token exists |
| `/api/token/regenerate` | POST | Protected; makes a new API token |
| `/api/token/revoke` | POST | Protected; removes the API token |

No route turns settings on or off over the network. The web server, remote install/uninstall and code regeneration are controlled only on the device.

## Request pipeline

`LauncherWebServer.serve` runs these steps in order. No request body is read before step 6.

1. Host check. The `Host` header must name the port 9091 on one of the device's current interface addresses (IPv4 or bracketed IPv6, scope removed), `127.0.0.1`, `localhost` or `[::1]`. Anything else gets `403`. This also blocks DNS rebinding, and hostnames are refused (decision 11a).
2. Method check. `OPTIONS` and anything except `GET`, `HEAD` and `POST` get `405`. No CORS headers are ever sent. A known path called with the wrong one of those three methods is decided later, in step 7.
3. Size check, from `Content-Length` only:
   - `POST /api/upload-apk` needs a `Content-Length` (`411` without one) of at most 200 MiB plus 64 KiB of multipart overhead.
   - Every other `POST` needs a `Content-Length` of at most 16 KiB, or no body. A `POST` with `Transfer-Encoding` and no `Content-Length` gets `411`: NanoHTTPD does not decode chunked bodies, so it would otherwise be read as empty and answered with a misleading `400`.
   - A malformed, negative or oversized length gets `413`.
4. Origin check. A `POST` with an `Origin` header (or, when Origin is missing, a `Referer`) that is not `http://<Host>` gets `403`. Requests with neither header, such as `curl` and Home Assistant, pass and still need the code. This check is the CSRF control. Browsers do not separate cookies or SameSite by port, so a page on another port of the same device counts as same-site.
5. Authentication. The order is:
   - A valid session cookie authenticates.
   - Otherwise, an `Authorization: Bearer` header is checked against the API token. A match authenticates; anything else gets `401` without looking at the code or the rate limiter. Other `Authorization` schemes are ignored.
   - Otherwise, an `X-Access-Code` header is checked against the code, through the rate limiter.
   - If both are missing, the request gets `401`, or the login page for `GET /`.
   - A wrong code gets `401`. A locked-out client gets `429` with `Retry-After`.
6. Permission check. `/api/uninstall` and `/api/upload-apk` get `403` while remote install/uninstall is off.
7. Handler. A known path with the wrong method gets `405` with an `Allow` header, and an unknown path gets `404`; both come after authentication, so an unauthenticated client learns nothing about which paths exist. JSON bodies are read by the server itself, up to the declared length, without NanoHTTPD's temp-file path. Uploads use `parseBody` with an app-private temp directory.

Every response carries these headers:

- `X-Frame-Options: DENY`
- `Content-Security-Policy: default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'; object-src 'none'`
- `X-Content-Type-Options: nosniff`
- `Referrer-Policy: same-origin` (not `no-referrer`: with `no-referrer`, browsers send `Origin: null` on same-origin POSTs, which the Origin check would refuse)
- `Cache-Control: no-store`
- `Cross-Origin-Resource-Policy: same-origin`

Rejected requests close the connection, because their body may be unread.

## Access code and sessions

- **Code:** six decimal digits from `SecureRandom`, created on first start. It is stored in plain form in the private preferences file `remote_access.xml`, because the device has to show it. It appears only in the on-device settings screen (D-pad down ×3), never on the idle display or in the notification.
- **Comparison:** whitespace is removed, then `MessageDigest.isEqual` compares the codes in constant time.
- **Generate new code:** this on-device button needs a second press to confirm. It replaces the code (never with the same value) and deletes every session.
- **Sessions:** `POST /api/login` with the code (form field `code` or JSON `{"code": ...}`) issues a fresh 256-bit token from `SecureRandom` on every login. A cookie sent by the client is never reused, so there is no session fixation. Only SHA-256 hashes of the tokens are stored, at most 20 (the oldest is dropped). A 21st login therefore ends the oldest session, which can log out a script that uses a cookie; scripts should use the API token.
- **Cookie:** `dl_session=<token>; Max-Age=31536000; Path=/; HttpOnly; SameSite=Strict`. The name is deliberately different from adb-auto-enable's `adb_session`, because both apps can run on the same device.
- **Lifetime and logout:** sessions last one year and survive reboots and app restarts (decision 3a). `POST /api/logout` revokes the current session.

## Rate limiting (decision 2a)

- **Key:** the socket peer address (`IHTTPSession.getRemoteIpAddress()`). NanoHTTPD sets this from the socket, and it reports loopback as `127.0.0.1`. `X-Forwarded-For`, `Forwarded`, `X-Real-IP` and client-sent `remote-addr` headers are ignored. Reverse proxies are not supported.
- **Per address:** five wrong codes lock the address out for 60 s. Each further lockout doubles the wait (120 s, 240 s …) up to 3600 s. A correct code clears the address's record. At most 1000 addresses are tracked, and expired entries are pruned first.
- **Global:** 20 wrong codes within 10 minutes, from any addresses, lock out header and login authentication for everyone until the window clears.
- **Repeats:** an address that sends the same wrong code again (whitespace removed) counts towards its own lockout but not again towards the global limit. It is not a new guess. Before this rule, one client with a stale code, retrying after each lockout at 0, 60, 180 and 420 s, made twenty failures inside the window and locked everyone out at about seven minutes.
- **Response while locked out:** even the right code gets `429` with `Retry-After` in seconds. Requests with a valid session cookie are not affected.
- **Known cost:** an attacker on the network can trigger the global limit and block header-based calls for as long as they keep sending new wrong codes. This was accepted in the review. The API token is not affected, which is why Home Assistant uses it.
- **Persistence:** limiter state is held in memory and resets when the app process restarts.

## API token

- Optional, for Home Assistant and scripts. There is none until one is made on the control panel or with `POST /api/token/regenerate`.
- 256 bits from `SecureRandom`, sent as 64 hex characters in `Authorization: Bearer <token>`. Only its SHA-256 hash is stored, under `api_token_hash` in `remote_access.xml`, which is excluded from backup. The control panel shows a new token once and cannot show it again.
- It skips the rate limiter, because it cannot be guessed, and a wrong token is not counted as a wrong code. This is why it exists: the global limit can be kept up by an attacker on the network, and Home Assistant would otherwise be locked out with everyone else.
- One token at a time. Replacing or removing it takes effect on the next request. **New code** on the device removes it, so whoever knew the old code cannot keep a way in through a token made with it.
- Any authenticated client can make, replace or remove the token, the same as the ESPHome key.
- The token is never logged and is returned only by `POST /api/token/regenerate`. The control panel holds it only until Hide, a new action or leaving the page.

## Remote install/uninstall (off by default)

- **Setting:** `remote_package_ops`, default `false`, changed only on the device.
- **While off:**
  - `/api/uninstall` and `/api/upload-apk` get `403` before the body is read.
  - `/api/launch-intent` refuses `android.intent.action.DELETE`, `android.intent.action.UNINSTALL_PACKAGE` and `android.intent.action.INSTALL_PACKAGE`. It also refuses any intent whose target package is a package installer (found through the package manager, with `com.android.packageinstaller` and `com.google.android.packageinstaller` as fallbacks).
  - The web UI hides the upload section and the Uninstall buttons.
- **Uploads:**
  - The cap is 200 MiB (decision 12a), and only one upload runs at a time (a second gets `409`).
  - NanoHTTPD temp files go to `cacheDir/http-tmp` and are deleted after each request.
  - The staged APK goes to `cacheDir/apk` under a server-generated name; the client's filename is never used.
  - Staged APKs older than 10 minutes are deleted on every upload and on every service monitor pass (every 60 s).
- **Dialogs:** install and uninstall still need confirmation on the device's screen. The API answers `202` with `"status": "confirmation_requested"` when the dialog is open, not `200`.

## Web server setting

`web_server_enabled` defaults to `true`, on upgrade and on fresh installs (decision 4a). Existing clients get `401` until they send the code. That is the documented migration step.

When the setting is turned off on the device, the service stops the server. The service's 60-second monitor does not restart it while it is off. The notification text shows whether the server is on.

## Concurrency and resource limits

- A bounded executor (8 worker threads, queue of 16) replaces NanoHTTPD's thread-per-connection runner. Connections beyond that are closed straight away.
- The socket read timeout stays at NanoHTTPD's 5 s.

## Logging and errors

- Logs never contain the code, session tokens, cookies, `X-Access-Code`, intent data or intent extras.
- Request logs show the method and the path only; NanoHTTPD's `uri` excludes the query string.
- Login and auth logs show the outcome only.
- Client-visible errors never include `e.message`. Unexpected failures return a generic "Internal error. Check the device log." Parse failures return "Invalid JSON body".
- Failure statuses of the handlers changed in #32 (P6 of #2): invalid requests are `400`, a package that is not installed or an intent nobody handles is `404`, a device failure or an unexpected error is `500`, a known path with the wrong method is `405` with `Allow`, and an install or uninstall dialog is `202`. The body shape `{"success", "message"}` is unchanged. The guard and auth responses keep `401`, `403`, `405`, `409`, `411`, `413` and `429`. See [http-api.md](./http-api.md).

## Backup

`remote_access.xml` holds the code, the session hashes and the two settings. It is excluded from:

- full backup through `android:fullBackupContent="@xml/backup_rules"` (API 24–30), and
- cloud backup and device-to-device transfer through `android:dataExtractionRules="@xml/data_extraction_rules"` (API 31+).

A restored device therefore gets a new code, no sessions, the web server on and remote install/uninstall off. `allowBackup` stays `true` for the remaining preferences.

## Web UI (decision 5a)

Only the security-relevant parts changed:

- Markup, script and styles moved to `app/src/main/assets/web/`, so the CSP can forbid inline script.
- App labels and package names are inserted as text nodes.
- Inline `onclick` handlers were replaced with `addEventListener`.
- A login page was added.

The look and layout are unchanged. The routing, validation and asset code was separated in #32 (P6); see [http-api.md](./http-api.md).

## Upgrade path for clients

- **Browsers:** open `http://<device-ip>:9091`, enter the code shown on the device, and stay logged in for a year or until the code is regenerated.
- **Home Assistant and scripts:** add `Authorization: Bearer <token>` (or `X-Access-Code: <code>`) to every `rest_command`. Each device has its own code. Use the device's IP address, not a hostname.
- **Uninstall and upload automations:** these stop working until remote install/uninstall is turned on on that device.
- **Error checking:** request shapes are unchanged. Clients must treat `401`, `403` and `429` as failures, and since #32 also `400`, `404`, `405` and `500`. A `202` means a dialog is open on the device, not that the app was installed or removed.

## Differences from adb-auto-enable

| Topic | adb-auto-enable | DisplayLauncher | Why |
|---|---|---|---|
| Request body limit | 1023 bytes for everything | 16 KiB for JSON; 200 MiB for APK upload | Intent extras and APK uploads |
| Body parsing | NanoHTTPD `parseBody` (form fields) | Server reads JSON itself; `parseBody` only for uploads, with an app-private temp manager | Keeps existing JSON request shapes; avoids default temp files |
| Cookie name | `adb_session` | `dl_session` | Cookies are shared across ports on one host |
| Storage | Device-protected prefs, `allowBackup=false` | Credential-encrypted prefs file excluded from backup, `allowBackup` unchanged | The app is not direct-boot aware; other prefs keep backup |
| Package operations | n/a | Separate off-by-default setting, including the launch-intent path | Remote install/uninstall risk |
| Worker threads | NanoHTTPD default | Bounded executor | Upload and connection exhaustion |
| Remote settings toggles | `/api/webserver` | None; on-device only | Turning on package operations remotely would defeat the setting |
| Code display | App main screen | Hidden settings screen | The idle screen is public signage |

## Tests

These are JVM unit tests (`testDebugUnitTest`, decision 6a) against Android-free classes, with a fake `IHTTPSession` and a fake launcher:

- **Routes:** every protected route with a missing code, a wrong code, a valid header, a valid cookie and a revoked cookie.
- **Codes:** rotated codes, lockout escalation, expiry and the cap, the global limit, and repeated wrong codes.
- **API token:** format and hash-only storage, replace, remove, removal by a new code, the token during the global lockout, no fallback to the code, bearer parsing. The emulator smoke test makes and uses a token, checks it is not stored or logged, uses it during the address lockout and removes it.
- **Client address:** `X-Forwarded-For` and `remote-addr` spoofing are ignored.
- **Request checks:** Host and Origin rejection, the request and upload size limits, and that the body is not read before auth.
- **Cookies and backup:** cookie attributes, and backup exclusion (by parsing the XML resources and the manifest).
- **Package operations:** remote install/uninstall is off by default, and the launch-intent installer intents are refused.
- **Errors:** no exception messages appear in responses.

Browser and Home Assistant smoke tests on Android TV need the maintainer's device.
