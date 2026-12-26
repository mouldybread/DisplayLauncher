# Background launches

Status: implemented on `feature/min-sdk-28`.

## Problem

Launch, install and uninstall requests arrive over HTTP or ESPHome while Display Launcher is usually in the background. From Android 10, Android drops an activity start from a background app unless an exemption applies, and `startActivity` returns without an error. The API then said the app had launched, or that a dialog had opened, when nothing appeared.

## What Android allows

Read from the AOSP sources (`ActivityStarter` in android10 and android11, `BackgroundActivityStartController` in android14):

| Android | Home app exempt | Display over other apps exempt | Visible window exempt |
|---|---|---|---|
| 9 (28) | No limit in AOSP | No limit in AOSP | No limit in AOSP |
| 10, 11 (29, 30) | No | Yes | Yes |
| 12 and newer (31+) | Yes | Yes | Yes |

Seen on the maintainer's devices: the Android 14 Chromecast with Google TV launches without the permission because Display Launcher holds the home role. The Android 10 and 9 devices needed Display over other apps. The Android 9 case is from firmware, not AOSP.

## Decisions

- `SYSTEM_ALERT_WINDOW` is declared with `maxSdkVersion="30"`: Android 9 to 11 can grant it, and Android 12 and newer do not see it, since the home app exemption covers them. Play Protect may still weigh the declaration, because the manifest is the same file on every version.
- `BackgroundLaunch.probablyBlocked` checks the exemptions this app can hold: Android 10 or newer, launcher not on screen (`MainActivity.isVisible`, set from onStart to onStop), no Display over other apps, and on Android 12+ not the default home app. Other exemptions exist, so the start is still made and the answer is "probably".
- The web API answers `409` with `"status": "probably_blocked"`. `409` already meant a busy upload; the `status` field tells them apart. ESPHome reports a failed action, as its outcomes have no closer match.
- The overlay's own launches run with the launcher on screen and are never reported as blocked.

## Tests

- `BackgroundLaunchTest` covers the table above.
- `LauncherWebServerTest`, `EntitiesTest` and `ServicesTest` cover the new result.
- The emulator smoke test presses Home, denies Display over other apps, and expects `409` on API 29 and 34 and `200` on API 28. Opening TV Settings does not work for this: it is a side panel, so the launcher stays visible and Android allows the start.

## Not tested

- Vendor firmware limits on Android 9. The check treats Android 9 as unlimited, so a blocked start there is still reported as a success.
