# Minimum Android version 29 (issue #7)

Status: superseded by `min-sdk-28.md`, which lowers `minSdk` to 28. Implemented in the PR for #7. P4 in #2.

## Decision

`minSdk` goes from 24 (Android 7.0) to 29 (Android 10). `targetSdk` stays 35 and `compileSdk` stays 36. The first version to ship it is the next release after v0.3.3.

Android 7.0 to 9 devices cannot install releases after v0.3.3. v0.3.3 is the last release for them. It has no access code (authentication arrived in the next version, see `remote-auth.md`), so it is for trusted networks only. Devices on Android 10 or newer update normally: the signing certificate and the versionCode scheme are unchanged.

## Why 29

The maintainer's older devices run Android 10 or newer, and 29 is the lowest level they need. The earlier plan was 34, which would have dropped them.

## Review of master (d749a44)

| Place | Finding | Action |
|---|---|---|
| `app/build.gradle.kts` | `minSdk = 24` | Set to 29 |
| `README.md` | Requirements said Android 7.0 (API 24) or higher | Say Android 10 (API 29), and name v0.3.3 as the last release for Android 7 to 9 |
| `MainActivity.kt` | Two `SDK_INT >= O` branches around `startForegroundService` are always true at 29 | Removed. `startForegroundService` is called directly, and the unused `Build` import is gone |
| `LauncherService.kt` | `SDK_INT >= O` around notification channel creation is always true at 29. The `TIRAMISU` check for POST_NOTIFICATIONS is still needed | The `O` check is removed. The `TIRAMISU` check stays |
| `AndroidManifest.xml` | The `specialUse` service type and its permission only apply on Android 14 and newer; earlier versions ignore them | None |
| `pr.yml` | The smoke test ran on one emulator, Android TV API 34 | Matrix of API 29 and API 34. `PR gate` still reads one `smoke` result |
| `build-release.yml`, `docs/releasing.md` | Not tied to `minSdk` | None |
| `API.md`, `HomeAssistant.md`, `SECURITY.md` | No Android version statements found | None |
| `docs/design/release-and-smoke-tests.md` | Lists the minSdk change as out of scope for #5, which stays true | None |

## Source file size

`MainActivity.kt` (about 21 KB) and `LauncherService.kt` (about 9 KB) were edited in place and not split. The service is restructured in P5, and the overlay UI in `MainActivity` has no automated test, so splitting it here would change behavior with nothing to catch a mistake. Splitting `MainActivity` is a separate piece of work if it is wanted.

## Smoke test on API 29

The PR gate runs `scripts/ci/smoke-test.sh` on an Android TV emulator at API 29 and at API 34. The API 29 leg is new, and no run of it existed before this PR. If the API 29 TV image is missing or does not boot on the hosted runner, the PR run shows it in the `List Android TV system images` step and the emulator step. The fix then goes into this PR before it is merged.

## Not tested

- Real Android 10 hardware. The emulator does not reproduce vendor TV firmware.
- Android 11 to 13 are covered by neither emulator leg.
- Background activity launch limits that began in Android 10 apply to launches from the service. The smoke test checks that `/api/launch` answers with success, and not that the target app opened on screen.
