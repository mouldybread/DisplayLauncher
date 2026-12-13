# ESPHome service (CP4)

Part of the design for #38. This note covers the one service the app offers to Home Assistant and why it offers no other. The messages are in `esphome-protocol.md`, the entities in `esphome-entities.md`.

## The service

`launch_app(package_name)`: launches an app by its package name. It is for automations that know the package name, and it works when two apps share a name (the select option for those is `Name (package)`). Home Assistant shows it as the action `esphome.<device name>_launch_app`.

- One argument, `package_name`, type text, not optional.
- It goes through `LauncherActions.launchApp`, the same call as `POST /api/launch` (`LauncherBackend`). It does not need the package to be in the select list: like the HTTP route, it launches anything that has a launch intent, and answers `NotFound` for anything else.
- The result is only logged (`done`, `not_found`, `failed` or `refused`). The protocol has an answer message (`ExecuteServiceResponse`, id 131), but a service must say it supports a response, this one says it does not, and so a client never asks for one. There is no queue: a launch that cannot run is refused at once, as in the HTTP API.

## Argument checks

The package name rule is `ApiRequests.checkPackageName`: a missing or empty name is refused. `POST /api/launch`, `POST /api/launch-intent` and `POST /api/uninstall` call it, and so does the service, so they cannot drift. A test runs the same names through the route rule and the service and checks that both refuse the same ones.

A call is refused, with no launch and no other side effect, when it:

- has another key than the service's;
- has more values than the listing (one);
- has no value, an empty value, or a value that is not text (a number or a flag): a value of zero, false or empty text is not on the wire in proto3, so a call with an empty name arrives as an empty element, and a call with fewer values than the listing gets empty text for the rest.

A refused call leaves the connection open. A call whose message is not valid (a truncated argument, text that is not UTF-8, more than 8 arguments) closes the connection like any other bad message.

The writer keeps an empty element (`ProtoWriter.element`) so that tests, and a client, can send an argument with no fields; a plain `bytes` field leaves an empty value out.

## Keys

The key of a service is the FNV-1 hash of `service.` and the name, not of the name alone. The design note said the key is the hash of the name, but the service and the select are both called `launch_app`: with the name alone they would have the same key, and the plan says no entity or service key is shared. A client treats a key as an opaque number, and a test checks that the two entity keys and the service key are all different.

## Not exposed, on purpose

- `launch_intent` (`POST /api/launch-intent`): `data` and the `extra_*` fields can carry tokens or URLs with secrets, Home Assistant stores service calls in its logs and history, and the call decides whether an installer opens (`IntentPolicy` guards that on the HTTP side).
- `uninstall` and `upload_apk`: destructive or large, they work only when Remote install is on, and they only open a dialog (HTTP 202) that someone at the screen must confirm.
- Arrays and the response message: no service uses them.

A test checks that the only service is `launch_app`.

## List

The services are listed after the entities and before the end marker, to a client that asks for the entity list. They do not depend on that list: a call is accepted whether or not the client listed, because the service does not change while the app runs.

## Tests

- `ServiceMessagesTest`: the list message in fixed bytes, call decoding (a string, an empty element, every value kind, zigzag integers, floats, the argument limit, bad payloads).
- `ProtoWriterExtrasTest`: `element`, `sint32`, `float`.
- `PackageNameRuleTest`: the shared rule and the routes.
- `ServicesTest`: the service, its key, valid and refused calls, parity with the route rule.
- `EsphomeServicesServerTest`: over loopback sockets. The list, a call, a call without listing, refused calls, a call that closes the connection, a launch that cannot run, no backend, and the log.
- `EsphomeInteropTest`: the real `aioesphomeapi` client lists the service, calls it for `com.example.alpha`, calls it with an empty name, and the fake backend must have recorded the select's launch of Beta and the call for Alpha, and nothing else.

## Not verified

- Nothing here has been built or run yet. CI is the first check.
- The fields of the service list message (description, example, optional, default value) are the ones Stream Viewer's CP4 sends, and its CI client read them. The `api.proto` file at the 2026.11.3 tag was too large to read in full here, so the numbers were not checked against it.
- The `execute_service` call of `aioesphomeapi` 46.34.0, and the attributes of its service objects (`name`, `key`, `args`, `type`), were not read in the library. The script awaits a result only when it can be awaited.
- How Home Assistant shows the service, and whether it keeps a call with an empty text value, is checked by hand in CP9.
