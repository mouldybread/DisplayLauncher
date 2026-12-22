# ESPHome next launch intent

Part of the design for #38. This note covers the one text entity that lets Home Assistant attach an intent to the next launch, and why it exists next to the rule that `launch_intent` is not a service (`esphome-services.md`).

## The entity

| Object id | Name | Kind | Category |
|---|---|---|---|
| `next_intent` | Next launch intent | text | none |

The object id is final, like the others. The entity is listed only for a backend that can hold an intent (`supportsNextIntent`), which the real one does.

## The value

The text is the body of `POST /api/launch-intent` without `packageName`:

```json
{"action":"android.intent.action.VIEW","data":"https://example.com","extra_string":"camera_name:FRONTDOOR"}
```

It is read by `ApiRequests.launchIntent`, the same code as the HTTP route, so both accept and refuse the same bodies. Home Assistant keeps a text value to 255 characters, which is also this server's limit (`MAX_TEXT_VALUE_BYTES`).

## What a set does

- A valid value is kept. Blank text clears it. A value that is not valid is ignored, and the earlier one stays.
- Nothing launches when it is set.
- The next launch, from the `launch_app` select or the `launch_app` service, takes the intent: it runs as `POST /api/launch-intent` for that launch's package, through `LauncherActions.launchAppWithIntent`. The package of the launch always wins over a `packageName` in the text.
- The intent is used once. It is cleared by the launch, whether or not the launch works, and it expires after 60 seconds, so a forgotten intent cannot reach a later launch.
- An intent that is a package operation (`IntentPolicy`) is refused while Remote install is off, as on the HTTP side. The launch then does nothing, and the intent is gone.

## State

The entity has no state: it is always sent with `missing_state` set, as the select does. The intent can carry a URL with a secret, and Home Assistant records the state of an entity in its history, so it is never reported back.

## Messages

List (id 97), state (98) and command (99) of the text entity are in `EntityMessages.kt`. The field numbers were written from memory of `api.proto` and are checked by the interop test, not yet by reading the file at the tag.

## Not verified

- Nothing here has been built or run yet. CI is the first check.
- The interop test (`EsphomeInteropTest`) does not yet set the text. Home Assistant's behaviour with a text entity that has no state is checked by hand.
