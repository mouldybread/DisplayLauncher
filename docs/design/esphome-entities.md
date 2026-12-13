# ESPHome entities and state (CP3)

Part of the design for #38. This note covers the two entities, how their state reaches Home Assistant, and how a command runs. The messages are in `esphome-protocol.md`; the server is in `esphome-server.md`.

## Entities

| Object id | Name | Kind | Category | HTTP API it matches |
|---|---|---|---|---|
| `launch_app` | Launch app | select, one option per launchable app | none | `POST /api/launch`, options from `GET /api/apps` |
| `remote_install` | Remote install | binary sensor, read only | diagnostic | `GET /api/settings` `remotePackageOps` |

- The object ids are final. Home Assistant keeps an entity it has seen, so a rename leaves a dead one behind.
- The key is the FNV-1 hash of the object id (`EntityKeys`), so it is the same on every run. A test checks the hash against two published vectors and checks that the keys differ.
- Both entities are listed in this order: the select, then the sensor. `device_id` is never sent.

## The select

- The options come from `getInstalledApps()`, in its order (by name). An option is the app name. When two apps share a name, each option is `Name (package.name)`, so every option is unique. An empty name, a name over 255 bytes, or a name that clashes with an earlier option falls back to the package name.
- It is left out when there are no launchable apps.
- The app list is read when a client asks for the entity list, not polled: it queries `PackageManager`. A client keeps the list it was given until it asks again. The server closing a client when the list changes is CP5.
- The API has no foreground-app route, so the select has no state. Every state is sent with `missing_state` set, and Home Assistant shows it as unknown.
- The options together are kept under 30,000 bytes so the list message fits in the 32,768-byte frame cap. Apps after the cut are left out and the log says so (it never names an app). CP5 decides what to do about a very large list; the cut is the placeholder.

## The sensor

It reads the Remote install setting through the same preference the HTTP routes use (`RemoteSettings.remotePackageOps`). It cannot be changed over ESPHome.

## State

- A client that subscribes gets every state at once, then a state again whenever one changes. The server compares the encoded states about once a second (`Limits.statePollMs`) and after each command. Only the sensor can change.
- Listing again, while subscribed, sends every state again. A subscribe before the list sends the states once the list is known.
- The client's own thread and the state thread both write to its socket, so every write and every change of its list and sent states holds one lock per client.

## Commands

- A `SelectCommandRequest` (id 54) is looked up by key in the list that client was given. An option that is not in that list, an unknown key, a command before listing, and a command for the sensor are ignored, with no side effect.
- A valid option launches its package through `LauncherActions.launchApp`, the same call as `POST /api/launch` (`LauncherBackend`). There is no queue, because the HTTP API has none: `NotFound` and `Failed` are refused at once. The protocol has no answer message for a command.
- The log gets the outcome (`done`, `not_found`, `failed`, `ignored`) and nothing else: never the option text or the package name.

## Tests

- `EntityMessagesTest`: fixed byte examples for every message, the command decoder, limits.
- `EntitiesTest`: keys, options (duplicates, fallbacks, uniqueness, the cut), entity states and commands.
- `EsphomeEntitiesServerTest`: over loopback sockets with a fake backend. The list, the states, a pushed change, a later subscriber, commands that run and commands that are ignored, listing again, subscribing first, no backend, and the log.
- `EsphomeInteropTest`: the real `aioesphomeapi` client lists both entities, reads both states, sends a launch for `Beta`, and the fake backend must record `com.example.beta`.

## Not verified

- Nothing here has been built or run yet. CI is the first check.
- The `list_entities_services`, `subscribe_states` and `select_command` calls of `aioesphomeapi` 46.34.0 were not read in the library. They are used the way Stream Viewer's script and the library README use them, and the script awaits a result only when it can be awaited.
- The field numbers of the select list message were read in Stream Viewer's `EntityMessages.kt`, which cites the 2026.11.3 tag. The `api.proto` file at the tag was too large to read in full here; the binary-sensor messages were checked against it, the select messages against Stream Viewer and the 2026.6.2 and `dev` copies.
- Home Assistant's behaviour with a select whose state is always unknown is checked by hand in CP9.
