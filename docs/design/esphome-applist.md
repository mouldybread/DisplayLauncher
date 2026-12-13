# ESPHome app list changes (CP5)

Part of the design for #38. A client reads the entity list once, when it connects, so the Launch app select it holds goes out of date when an app is installed, removed or renamed. This note covers how the server notices and how it makes the client read the list again. The select itself is in `esphome-entities.md`.

## What the server does

While at least one client is subscribed to states, about every 5 seconds (`Limits.appCheckMs`) the state thread reads the app list, turns it into options (`AppOptions.build`) and computes its digest (`AppListDigest.of`). It compares that with the digest each subscribed client was given when it listed the entities, and asks every client with a different one to reconnect.

- **Digest**: SHA-256 (lowercase hex) over each option and the package behind it, each written with its length, and a flag for a list that was cut. It covers what the client could see and what a command would launch, so a rename, an added or removed app, a different package behind the same name, and the first app after an empty list each change it. The Remote install setting does not.
- **Asking**: the server sends a `DisconnectRequest`. Home Assistant answers with a `DisconnectResponse`, closes, and reconnects, and then reads the new list. A client that has not answered after 2 seconds (`CLOSE_GRACE_MS`) is closed by the server. A client that has been asked gets no more states.
- **Who is checked**: only a client that has listed and subscribed. A client that listed and did not subscribe is left alone, and so is a client that subscribed before it listed (it has no list to be out of date). A client that lists again gets the digest of the new list, so it is not closed for a change it has already read.
- **When nobody is subscribed** the app list is not read at all, so an idle device does not query the package manager. A test counts the reads.

## Bursts of installs

`AppListWatcher` decides who to close. It has no threads or sockets, and its tests use a fake clock.

- **Settled**: it acts only on a list that has been the same on two checks in a row. Fifty installs, one every second, close the client once, a check or two after the last one, not at the first.
- **Rate limit**: after a close it does not close again for `Limits.closeIntervalMs` (30 seconds). A client that is out of date when the limit ends is closed then; a change is delayed and never lost. A check that is held back does not start the interval again.

The issue said "at most one close every 30 seconds". The settled rule is an addition: with the limit alone, the first install of a burst would close the client at once, it would reconnect and read a list that is out of date a few seconds later, and be closed again 30 seconds on.

## Open questions of the issue, decided here

- **A list too big for one frame.** Kept as in CP3: the options stop at 30,000 bytes, the apps after the cut are left out, and the log says `The app list was cut to fit one frame` each time a client lists. The digest covers the cut list and its flag, so the client is closed when the list it was given changes, not when an app beyond the cut does. Splitting the select in several was not done: Home Assistant would show several entities that change as apps are installed, and each would be a dead entity when it shrinks.
- **Package change broadcasts or a poll.** A poll, only while a client is subscribed. It needs no receiver, no permission and no service lifecycle code, it is covered by tests on the JVM, and the cost is one package manager query every 5 seconds with a client connected. A broadcast receiver was not evaluated; it can replace the poll later without changing the digest or the watcher.

## Failure

A failure of the check (`apps()` throws) is logged as `The app list check failed: <exception class>` and the state thread goes on. The log never holds an app name or a package name. A close is logged as `The app list changed: N client(s) were asked to reconnect`.

## Tests

- `AppListDigestTest`: what changes the digest and what does not.
- `AppListWatcherTest`: settling, the interval, the first close, only stale clients, a burst of 50 changes.
- `EsphomeAppListServerTest`: over loopback sockets. An added, removed and renamed app and the first app; no change; a client that did not subscribe; two clients in one decision; no reads with nobody subscribed; the second change waiting for the interval; a client that does not answer; a failing check; the log.
- `EsphomeInteropTest`: the real `aioesphomeapi` client subscribes, the test adds the app Gamma, the server disconnects the client, and the reconnected client lists Alpha, Beta and Gamma. The number of interop tests is still 2.

## Not verified

- Nothing here has been built or run yet. CI is the first check.
- That `aioesphomeapi` replies to a `DisconnectRequest` from the device and closes, and that the interop script's polling of `is_connected` sees it. If it does not reply, the server closes it after the grace period and the script sees the same result.
- That Home Assistant keeps the entity and its history across the reconnect, and how fast it reconnects, is checked by hand in CP9.
