# LauncherService: idempotent starts and one retry path (issue #28, P5 of #2)

Status: implemented in the PR that closes #28.

## Why

`LauncherService.kt` on master had three problems:

- Every `onStartCommand` called `startWebServer()`, which stopped the server and bound port 9091 again. `MainActivity.onCreate`, the settings overlay (`ACTION_APPLY_SETTINGS`) and `BootReceiver` all start the service, so a healthy listener was restarted each time. The remote install setting and the access code are read live from `RemoteSettings`, so nothing needed a restart except switching the server on or off.
- A failed start posted a new `Handler.postDelayed` retry that was never cancelled. `onDestroy` removed only the 60-second monitor, so a retry could fire after the service was gone. Retries and the monitor were two separate ways to start a server.
- A failed `startForeground` was logged and the server started anyway, in a service that Android could kill a few seconds later.

## Design

The lifecycle moved into `ServerSupervisor`, a plain Kotlin class with no Android types, so it is tested on the JVM. `LauncherService` supplies the Android parts: the notification, the boot receiver repair, a `Handler`-backed scheduler and the real `LauncherWebServer`.

`reconcile()` is the only entry point. The service start, `ACTION_APPLY_SETTINGS`, the 60-second check and the retry all call it.

1. If the supervisor is shut down, do nothing.
2. Cancel the pending retry, so at most one retry is ever pending.
3. Run `prepare()`, which puts the service in the foreground and refreshes the notification. If it throws, that is a failed attempt.
4. If the web server is turned off, stop it and reset the attempt count.
5. If the server is alive, leave it alone and reset the attempt count.
6. Otherwise stop the stale server and bring up a new one. If binding fails, that is a failed attempt.

A failed attempt schedules one retry after 5, 10, 20, 40 and then 80 seconds, with at most 5 attempts. Success resets the count.

When attempts run out:

- **Foreground promotion failed:** the supervisor shuts down and the service stops itself, and `onStartCommand` returns `START_NOT_STICKY`. A service that can never go to the foreground would be killed by Android anyway. `MainActivity` and `BootReceiver` start it again later.
- **Binding failed:** quick retries stop. The 60-second check still calls `reconcile()`, which tries once more. This is the same behavior as before.

`shutdown()` cancels the pending retry and stops the server. A retry task that was already queued and fires afterwards finds the supervisor closed and does nothing. `onDestroy` also clears the handler.

## Decisions

1. **No restart for settings.** `packageOpsEnabled` and the access code are read live, so `ACTION_APPLY_SETTINGS` only has to reconcile. Switching the server off or on works through `enabled()`.
2. **Promotion failure uses the same retry path.** It is the first step of `reconcile()`, so it gets the same cancellation and backoff as a bind failure and cannot start a server in a service that is not in the foreground.
3. **The notification is refreshed on every reconcile.** Its text depends on whether the web server is on, and calling `startForeground` again from a service that is already in the foreground only updates the notification.
4. **`onTaskRemoved` restarts the service with an alarm below Android 12 only.** From Android 12 the alarm is not allowed to start a foreground service, so it is not set there.
5. **`BootReceiver` also starts the service when the app is updated.** Android does not restart an updated app's service, so without `MY_PACKAGE_REPLACED` the web server and ESPHome API stayed down after an update until the app was opened. Like `BOOT_COMPLETED`, it is exempt from the Android 12 limit on starting a foreground service from the background.

## Tests

`ServerSupervisorTest` runs in `testDebugUnitTest` with a fake scheduler and a fake server:

- repeated starts keep one healthy server, and a dead server is replaced;
- bind failure retries with backoff, and stops quick retries at the cap;
- the backoff levels off, and success resets the attempt count;
- failed foreground promotion retries and then succeeds, or gives up at the cap;
- disabling cancels a pending retry and stops the server;
- a reconcile cancels the pending retry;
- teardown with a retry pending starts nothing, even if the queued callback fires late.

The emulator smoke test on API 29 and API 34 starts the real service and calls `/api/health`.

## What the checks do not show

The supervisor is tested with fakes. Real bind failures, a real `ForegroundServiceStartNotAllowedException` and real service teardown on a device are not tested in CI.
