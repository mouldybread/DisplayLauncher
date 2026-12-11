# HTTP API results and statuses (issue #32, P6 of #2)

Status: implemented in #33 (extraction, no behavior change) and the pull request that follows it (behavior). This note records the rules. `API.md` is the reference for clients.

## Layers

| File | Job |
|---|---|
| `LauncherWebServer.kt` | The guard pipeline (Host, method, size, Origin, authentication, package-operations setting), the route table, and turning results into responses |
| `Routes.kt` | `Route` and `RouteTable`: path, method kind, whether the route needs remote install |
| `ApiRequests.kt` | Reads and validates bodies into typed requests. No Android code, no I/O |
| `IntentExtras.kt` | The `extra_string` and `extra_*` rules |
| `WebAssets.kt` | Which browser files exist, and their content types |
| `LauncherActions.kt` | What the device can do, with a typed `ActionResult` |
| `AppLauncher.kt` | The Android side: intents, the package manager, the install and uninstall dialogs |

The guard pipeline in `docs/design/remote-auth.md` did not change.

## Statuses

Every response keeps the `{"success": ..., "message": ...}` body. Only the HTTP status changed.

| Case | Status |
|---|---|
| The action ran | `200` |
| A dialog was opened and the user must confirm it on the device | `202`, with `"status": "confirmation_requested"` |
| Invalid JSON, a missing or non-string `packageName`, a non-string `action` or `data`, bad extras, no file in an upload | `400` |
| Package not installed or not visible, nothing to launch, or no activity matches the intent | `404` |
| Anything else went wrong when the device acted, or an unexpected server error | `500` |
| A known path with the wrong method | `405` with `Allow` |
| Unknown path | `404` (plain text) |
| `401`, `403`, `409`, `411`, `413`, `429` | Unchanged |

Authentication still comes before the method check, so an unauthenticated request to a protected path gets `401` whatever its method.

## Confirmation vs completion

Uninstall, the APK upload and any launch-intent request that `IntentPolicy` recognizes as a package operation only open a system dialog. The server answers `202` with `"status": "confirmation_requested"` and `success: true`, meaning the request was accepted and the dialog is open. It does not say the package was installed or removed. The server has no way to see the result. A client that needs it can read `GET /api/apps` again after the user confirms.

## Intent rules

- `action` and `data` that are missing, `null` or blank count as omitted. `action` is trimmed.
- Data with no action is an `android.intent.action.VIEW` intent. Before #32 the data was dropped and the app's main screen opened.
- No action and no data launches the app's main entry. `android.intent.action.MAIN` with no data does the same.
- An action with data, or any other action, is sent as an intent aimed at the package. No matching activity is a `404`.
- A package-operation check uses the resolved action.

## Extras typing

`extra_string` is a comma-separated list of `key:value` pairs. The value is split at the first colon. Values are typed like this:

| Value | Type |
|---|---|
| `true`, `false` (any case) | Boolean |
| A canonical integer (`30`, `-4`) | Int, or Long if it does not fit an Int |
| A canonical decimal (`1.5`, `-0.25`) | Double |
| Anything else, including `007`, `1e3`, `NaN`, `.5`, `0x10` and integers too large for a Long | String |

An `extra_*` field keeps its JSON type: a string stays a string, which is how to send `"007"` as text. A whole number is an Int or a Long. A number with a fraction or an exponent is a Double. A whole number too large for a Long, or a number that is not finite, gets `400`. Arrays, objects and `null` get `400`. An `extra_*` field wins over an `extra_string` pair with the same name. `extra_string` itself must be a string, or `null`.

## Compatibility

- Request shapes in `HomeAssistant.md` and `API.md` are unchanged, and `scripts/ci/ha-contract.py` replays them. The examples that target apps which are not installed on the emulator now get `404`, so the contract check accepts `200` or `404` for them and still fails on `400`, `401`, `403` and `405`.
- A client that checks the HTTP status sees `4xx` or `5xx` where it used to see `200` with `success: false`. A client that reads only the body is unaffected.
- The web interface reads the JSON body whatever the status, so it needs no change.
- A request that sent data with no action used to open the app's main screen and report success. It now sends a VIEW intent and can get `404`.

## Tests

`ApiRequestsTest` and `IntentExtrasTest` cover the rules without Android. `LauncherWebServerTest` covers each status, the `Allow` header, the `202` body, and that a request that fails validation reaches no action. `ha-contract.py` checks the same statuses on the emulator.
