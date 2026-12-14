# ESPHome on the control panel (CP8 of #38)

The control panel at `http://<device-ip>:9091` has an **ESPHome** button. It opens a box that shows
whether the ESPHome server is on, switches it, and shows, copies or replaces the encryption key that
Home Assistant asks for. This note says how the page, the routes and the service fit together and
what the key rules are.

## The routes

All four are authenticated by the same pipeline as every other route (see `remote-auth.md`): the
Host check, the method check, the size limit, the same-origin check for a `POST`, then the access
code or the session cookie. They are listed in `LauncherWebServer.routes`, so a wrong method gets
`405` with an `Allow` header and an unauthenticated request gets `401` before anything is read.

| Route | Answer |
|---|---|
| `GET /api/esphome/status` | `enabled`, `running`, `name`, `port`, `clients`. Never a key. |
| `POST /api/esphome/settings` | Body `{"enabled": true or false}`. Answers `success`, `message` and the same five status fields. |
| `GET /api/esphome/key` | `{"key": "<44 characters of base64>"}`. |
| `POST /api/esphome/regenerate-key` | `success`, `message`, the new `key` and `disconnected`, the number of clients that were closed. |

`enabled` must be the JSON value `true` or `false`. A missing field, a string, a number and `null` are
`400`, so the setting changes only on purpose. With no control passed to the server (older callers
and tests) all four answer `503`.

## How a route reaches the ESPHome server

The web server has no Android types and does not know the ESPHome server. It is given an
`EsphomeControl` (`EsphomeControl.kt`), four functions: `status`, `setEnabled`, `key` and
`regenerateKey`. `LauncherService` implements it, because only the service holds the running
ESPHome server (through `EsphomeHandle`) and the supervisor that starts and stops it.

- `setEnabled` saves the setting first, then calls `esphomeSupervisor.reconcile()`, which starts or
  stops the server to match, and then reads the status again. The answer therefore says what is
  running now, and a port that could not be bound shows as `enabled: true, running: false`. The call
  runs on an HTTP worker thread. Stopping the server waits up to about a second for each of its
  threads.
- `regenerateKey` saves the new key through `EsphomeKeyStore.regenerate()` first and only then
  closes every client (`EsphomeServer.disconnectClients()`), so a client that reconnects at once is
  held to the new key. The ESPHome server reads the key at the start of every handshake.
- `clients` is `EsphomeServer.clientCount`, the clients that have connected and are not yet closed.

## Where the key can be

The key is a secret that opens the ESPHome API, so it is kept in as few places as possible.

- It leaves the device only in the answers of `GET /api/esphome/key` and
  `POST /api/esphome/regenerate-key`. Every response carries `Cache-Control: no-store`.
- It is never logged. The server logs the route and a client count. `KeyChange`, the value that
  carries a new key, is not a data class, so its text form has no key in it.
- In the page it is held only while it is shown, for at most 60 seconds. Hide, closing the box, a
  hidden tab, `pagehide` and a new key each clear it. A key that arrives after the box was hidden or
  closed is thrown away. It is not written to storage and never put in a message.
- **Copy** reads the key, copies it and drops it, without showing it. The page is served over plain
  HTTP, where `navigator.clipboard` does not exist, so the page falls back to a hidden text area and
  the copy command; the text area is emptied and removed at once.
- The page copies the status answer field by field, so a key that should never be there is dropped.
- **Regenerate key** needs a second press within 3 seconds, because it ends every Home Assistant
  connection until the new key is entered.

## The page

`esphome.js` is the logic and has no DOM: it is given a `request` function, a `copyText` function and
the timers, so Node can load it. `app.js` reads and draws the box. It is served after login, like
`app.js`, and not as a public file, because the login page does not need it. The page reads the status
once when the box opens and then every 5 seconds, and only while the box is open and the tab is
visible. The CSS uses only the existing colour variables, so the day and night themes apply.

## Tests

- `LauncherWebServerEsphomeTest` (JVM): access, methods, the exact status fields, the settings body,
  the key staying out of every answer but two, the cross-origin refusal, and `503` without a control.
- `EsphomeClientCountTest` (JVM): the count follows real connections.
- `scripts/ci/web-esphome-test.js` (Node, no packages): the real `esphome.js` and `app.js` against a
  fake clock, server and page. It writes the timings out, so a change to 60 seconds, 5 seconds or
  3 seconds fails a check.

## Not verified

- The page has been run only against the fake page of the Node test, not in a browser.
- The service wiring has no unit test, because it uses Android types. It is covered by the build and
  by trying it on a device (CP9).
- The copy fallback relies on the browser's copy command; a browser that refuses it gets the message
  "Could not copy. Use Show and copy it by hand."
