# ESPHome integration: design note

Tracking issue: #38. Integration branch: `feature/esphome-integration`. Template: mouldybread/android-stream-viewer#42 (final PR mouldybread/android-stream-viewer#56).

## Goal

The app speaks the ESPHome native API and advertises itself over mDNS, so Home Assistant finds it as an ESPHome device and shows the controls the HTTP API has today (launch an app). The app is not an ESP device and claims nothing beyond what the protocol needs. The HTTP API on port 9091 does not change, except for the four `/api/esphome/*` routes added in CP8.

## Decisions

- Minimum Android stays at API 29.
- X25519 is written in Kotlin (RFC 7748) and tested with the RFC vectors. ChaCha20-Poly1305, SHA-256 and HMAC come from the platform. No new dependency.
- The key shown in the page is the ESPHome Noise key: 32 random bytes, base64. `Noise_NNpsk0_25519_ChaChaPoly_SHA256`. No password login.
- Release builds accept encrypted connections only. Plaintext is for debug builds and the CI interop job.
- The feature is off by default (`EsphomeSettings.enabled`). Turning it off closes port 6053 and removes the mDNS record.
- The setting, the device name and MAC, and the key live in the private preferences file `remote_access` (`RemoteSettings`), which `BackupRulesTest` already checks is excluded from backup and device transfer.
- Commands go through `LauncherActions` and `ActionResult`, the same code the HTTP routes use.
- How a build is told apart (debug or release): a runtime check of `ApplicationInfo.FLAG_DEBUGGABLE`, not `BuildConfig.DEBUG`. `app/build.gradle.kts` does not turn on `buildFeatures.buildConfig`, so `BuildConfig` does not exist. The runtime check needs no Gradle change, and the server takes `allowPlaintext` as a plain argument, so tests set it directly (the release-configuration interop test passes `false`).

## Pinned versions

Read on 13 December 2026.

| Item | Value | Where it was read |
|---|---|---|
| ESPHome release followed | 2026.11.3 (latest release, 10 December 2026, commit `f8a417f`) | github.com/esphome/esphome/releases |
| Server API version in `HelloResponse` | **1.19** | `send_hello_response_` in `api_connection.cpp`, ESPHome API docs for 2026.11.3 (`resp.api_version_minor = 19`) |
| CI client | `aioesphomeapi` 46.34.0 | Pinned to the version Stream Viewer's interop tests ran against; the 2026.12.0b2 notes show ESPHome itself bumping to 46.34.0. CP2 checks PyPI for a newer release before pinning it in `pr.yml`. |

Notes:

- 2026.12.0b3 exists as a pre-release. It is not followed.
- The API 1.19 value comes from the generated source documentation for 2026.11.3, not from the tag's file. CP9 confirms it against a real Home Assistant, as in Stream Viewer, where 1.20 (a dev bump after `2026.11.0b1`) was reported first by mistake.
- `api.proto` field numbers are read at the 2026.11.3 tag in the checkpoint that uses them (CP1 for base messages, CP3 for entities, CP4 for services), not on `dev`.

## What is supported

- One TCP server on port 6053, a few clients at most.
- Encrypted connections (Noise), and plaintext in debug builds.
- Two entities (table below), pushed to every subscribed client when they change.
- One user-defined service: `launch_app`.
- Discovery through mDNS (`NsdManager`).
- An ESPHome button in the page header that shows a box with the settings and four routes (CP8).

## What is not supported

- Password login. Message ids 3 and 4 are reserved and never used.
- ESP-only features: Bluetooth proxy, voice assistant, OTA, log streaming, camera frames, crash reports, and any entity kind not in the table.
- `launch_intent`, `uninstall` and `upload_apk`. See Threat model.
- Acting as an ESPHome client (outgoing connections).
- Setting the key from a client (messages 124 and 125), and the all-zero provisioning key.
- Go home and a foreground-app sensor: the HTTP API has no route for them.

## What the HTTP API has today

Read from `API.md`, `LauncherWebServer.kt` and `Routes.kt` on `master` at `20e019c`.

- Port 9091 (`LauncherService.PORT`). Every route except `GET /api/health` needs the access code (`X-Access-Code` header or the `dl_session` cookie).
- `GET /api/apps`, `POST /api/launch`, `POST /api/launch-intent`, `POST /api/uninstall`, `POST /api/upload-apk`, `GET /api/settings`, `POST /api/login`, `POST /api/logout`, `GET /api/health`.
- `POST /api/uninstall` and `POST /api/upload-apk` need Remote install (`RemoteSettings.remotePackageOps`, off by default).
- A launch has no queue: `ActionResult.NotFound` is a 404, `ActionResult.Failed` is a 500, and a dialog request is a 202.

## Entities

Keys come from a fixed object id for each entity, so they do not change between runs.

| Object id | Name | Kind | Category | HTTP API it matches |
|---|---|---|---|---|
| `launch_app` | Launch app | select, options are the launchable app names | none | `POST /api/launch` (options from `GET /api/apps`) |
| `remote_install` | Remote install | binary sensor, read only | diagnostic | `GET /api/settings` `remotePackageOps` |

Service: `launch_app(package_name)`, the same as `POST /api/launch`.

The select has no state the API can give, so its state is always sent as missing (unknown in Home Assistant). A launch that cannot run is refused at once, like the HTTP route. If two apps have the same name the option is `Name (package.name)`.

Dropped, and why:

- Go home: no route, and the HTTP API stays as it is.
- Foreground app text sensor: no route, and Android needs a new permission to read it.
- A button for each app: a launcher can have hundreds. The select and the service cover it.
- Number of apps: not useful, and the plan builds no numeric sensor.

## Threat model

- Port 6053 is open to the local network. The Noise key is the only protection, and it is required in release builds.
- Every frame and field has a size limit. A client that has not finished the handshake can do nothing and times out.
- Not exposed, on purpose:
  - `launch-intent`: `data` and `extra_*` can carry tokens or URLs with secrets, Home Assistant keeps service calls in its logs and history, and the action decides whether the call opens an installer (`IntentPolicy` guards that on the HTTP side).
  - `uninstall` and `upload-apk`: destructive or large, off by default, and they only open a dialog that needs someone at the screen.
  - The access code, session tokens, and any way to change Remote install.
- The key is in no log line, status answer or error message. Only `GET /api/esphome/key` and `POST /api/esphome/regenerate-key` return it, and both need the access code.
- The key and the access code cross the network over plain HTTP on port 9091. `API.md` already warns against exposing that port; CP8 adds port 6053 to the warning.

## CI

- `.github/workflows/pr.yml` ran only for pull requests into `master`. CP0 adds `feature/esphome-integration` to `pull_request.branches`, so checkpoint PRs get the checks. Remove it again when the integration branch is merged.
- The emulator job (`smoke`) is skipped when the PR base is not `master`. The `gate` job counts a skipped job as a failure, so it accepts a skipped `smoke` only for a non-draft PR whose base is not `master`. Every other job, including `build`, `codeql` and `dependency-review`, still has to succeed.
- The interop job (`esphome-interop`) and its skip guard start in CP2 and are completed in CP9.

## Tests that touch this work

- `WebRoutesTest` asserts that `WebAssets.PROTECTED.keys` is exactly `/` and `/app.js`. CP8 adds `/esphome.js` and must change that assertion.
- `BackupRulesTest` checks that `remote_access.xml` is excluded from backup and device transfer. The ESPHome settings, name, MAC and key are stored in that file, so they are covered.
- Neither test compares the route table with `API.md`. `LauncherWebServerTest` was not read in this checkpoint; CP8 reads it before it changes the route table. `scripts/ci/ha-contract.py` reads `API.md` and `HomeAssistant.md` and must keep passing.

## Not verified

- This checkpoint's Kotlin and workflow change have not been built or run. CI is the first check.
- The 1.19 value is read from documentation of the source, not from the tag's file. Home Assistant is the final check (CP9).
