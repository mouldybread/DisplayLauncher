# ESPHome server and interop test (CP2)

Part of the design for #38. This note covers the server on port 6053 and the CI job that checks it with the real client. The messages are in `esphome-protocol.md`.

## Server

- `EsphomeServer` (no Android types) listens on the port it is given (the service passes the first free port from 6053 on, see `PortFallback`) and serves up to 4 clients, one thread each.
- A client must say hello first. Then it can ask for device info and capabilities, ping, list entities (always empty in CP2), subscribe to states (nothing to send), and disconnect. A message id the server does not know is ignored.
- A client is closed without being told why when it sends anything but a hello first, a second hello, a frame that is not valid or too large, a bad payload for a known message, anything but a plaintext frame, or when it is silent too long (30 seconds before the hello, 120 seconds after; Home Assistant pings every 20). A fifth client is refused.
- Before closing, the server shuts down its own side and reads for up to 200 ms, so the client does not lose the last frame to a reset.
- The log holds no client data. A test sends a marker string and checks that it never appears.
- The client set is copied with `ArrayList(clients)`, never `toList()`, because a client thread removes its own socket from it.

## Plaintext

Plaintext is allowed only when the app is debuggable (`ApplicationInfo.FLAG_DEBUGGABLE`, the check chosen in CP0). In a release build the server accepts nobody until encryption exists (CP6). The feature is off by default, so nothing listens on port 6053 unless the user turns it on.

## Device identity

- Name: `display-launcher-` and four hex digits, made once. Home Assistant shows the name it gets in the hello, so it must not change between restarts.
- MAC address: random, with the locally administered bit set and the multicast bit clear, made once. Android does not give the real one.
- Both are kept in `remote_access` (excluded from backup) by `EsphomeIdentityStore`, under one lock shared by every store object in the process. A stored value in the wrong form is replaced.
- Model `Android app`, manufacturer and friendly name `Display Launcher`, ESPHome version `2026.11.3`. API version 1.19.

## Service

`LauncherService` has two `ServerSupervisor` objects. The ESPHome one runs when `EsphomeSettings.enabled` is true, whatever the web server setting is. It has nothing to prepare (the web supervisor puts the service in the foreground, and goes first) and nothing to give up. A busy port is retried with the same backoff as port 9091. The foreground notification names both servers.

## Interop job

- Job `esphome-interop` in `pr.yml`, listed in the `needs` of `gate`. It installs `aioesphomeapi` 46.34.0 in a virtual environment and checks the installed version.
- 46.34.0 was the latest release on PyPI on 13 December 2026 (uploaded 7 December 2026), so the pin from CP0 stands.
- `EsphomeInteropTest` starts the server on the JVM and runs `scripts/ci/esphome_client.py` against it. Two cases: connect, read the API version and device info, list no entities, disconnect; and a server in the release configuration (`allowPlaintext = false`), which the client must fail to connect to.
- A skipped JUnit test counts as passed. The job therefore runs `scripts/ci/check-interop-results.py`, which reads the test report and fails unless exactly the expected number of tests (2) ran, none was skipped and none failed. The build job runs the same tests without `ESPHOME_INTEROP` and they skip there.
- CP6 adds the encrypted cases and a wrong key. CP9 completes the job.

## Not verified

- Nothing here has been built or run yet. CI is the first check.
- The exceptions the client raises for a refused connection were not read. The script accepts any exception for the refusal case and fails if the client connects.
- The `aioesphomeapi` calls were read in Stream Viewer's script for v46.34.0 and reused unchanged. If one is wrong, the script fails and names it.
- Android's `ServerSocket` and the service wiring run for real only in the emulator job of the final PR and in CP9.
