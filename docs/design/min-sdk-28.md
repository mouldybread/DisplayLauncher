# Minimum Android version 28

Status: implemented on `feature/min-sdk-28`, which merges `android9-minsdk28`.

## Decision

`minSdk` goes from 29 (Android 10) to 28 (Android 9). `targetSdk` stays 35. Releases v0.4.0 to v0.4.4 needed Android 10; the next release installs on Android 9 again. The signing certificate and the versionCode scheme are unchanged, so Android 9 devices on v0.3.3 update in place. This replaces `min-sdk-29.md`.

## Review

| Place | Finding | Action |
|---|---|---|
| `app/build.gradle.kts` | `minSdk = 29` | Set to 28 |
| Lint at minSdk 28 | No `NewApi` or `InlinedApi` finding. The only version check left is the Android 13 one for POST_NOTIFICATIONS | None |
| `AndroidManifest.xml` | The `specialUse` service type is ignored before Android 14, as before | None |
| Background launches | Android 9 has no limit in AOSP, but some Android 9 firmware adds one | See `background-launch.md` |
| `pr.yml` | Smoke test matrix was API 29 and 34 | API 28, 29 and 34 |
| `README.md` | Requirements said Android 10 | Android 9, with the home app and Display over other apps steps |

## Not tested

- Real Android 9 hardware in CI. The emulator does not reproduce vendor firmware, which is where the Android 9 launch limit comes from.
