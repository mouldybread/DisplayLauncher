# Release workflow and CI smoke tests (issue #5)

Status: draft. This document covers checkpoint 1 of #5 (P1 in #2). Nothing here is implemented yet. Later checkpoints change `pr.yml` and `build-release.yml`.

## Goals

1. Run the smoke test that #3 left manual (browser login, and a Home Assistant style call with `X-Access-Code`) in the required `PR gate`, on an Android TV emulator.
2. Replace the overlapping triggers in `build-release.yml` with one protected, tag-driven release path.
3. Make the `PR gate` failure message name the failing job.

Out of scope: APK attestation (P3), Dependabot (P2), minSdk change (P4), service refactor (P5), HTTP refactor (P6), HTTPS/TLS.

## Current state (master 0632572)

`build-release.yml` runs on three triggers: a `v*` tag push, a release created event, and manual dispatch. It has `contents: write` for the whole workflow, uses actions by tag (`checkout@v4`, `setup-java@v4`, `upload-artifact@v4`, `softprops/action-gh-release@v1`), decodes the keystore in the same job that builds, and sets `versionCode` to `GITHUB_RUN_NUMBER`. A run from a non-tag ref builds version `1.0.<run number>`. `app/build.gradle.kts` defaults to versionCode 5 and versionName 0.3.2 when no CI properties are given.

`pr.yml` runs build/lint/unit tests, CodeQL, dependency submission, dependency review and the aggregate `PR gate`.

## Emulator smoke test (checkpoint 2)

### Job

A new job `smoke` in `pr.yml`, with the same draft-skipping `if` as the other jobs, `needs: build`, `permissions: contents: read`, no secrets, and a job timeout. It becomes a mandatory input of `PR gate`.

- Runner: `ubuntu-latest`. Enable KVM first (udev rule for `/dev/kvm`), as the emulator action documents.
- Emulator: pinned `api-level: 34`, `target: android-tv`, `arch: x86_64`, `disable-animations: true`, via a SHA-pinned `reactivecircus/android-emulator-runner`. The pin and the system image are chosen at implementation time and recorded here.
- AVD cache keyed on the api level, target and arch.
- The debug APK comes from the `build` job as an artifact, or is rebuilt in the job if reuse is not practical.
- One retry for emulator boot only. Test failures are never retried.

### Reading the access code

The code is stored in `remote_access.xml` (see `remote-auth.md`). The debug APK is debuggable, so the script runs `adb shell run-as com.tpn.displaylauncher cat shared_prefs/remote_access.xml` and parses the code. This needs no change to app code, and the release build is untouched. If the preference key or format changes, the script and the unit tests fail together.

### Starting the service

Install the APK, launch the main activity with `adb shell am start`, and wait for `GET /api/health` to answer through `adb forward tcp:9091 tcp:9091`. Port 9091 is the app's fixed port.

### Request matrix

All requests go to `http://127.0.0.1:9091` through the forward, so the Host header is `127.0.0.1:9091`.

| # | Request | Expect |
|---|---|---|
| 1 | `GET /api/health`, no code | 200 |
| 2 | `GET /api/apps`, no code | 401 |
| 3 | `GET /api/apps` with `X-Access-Code: <code>` | 200 (Home Assistant path) |
| 4 | `POST /api/launch` with the header and a JSON body from `HomeAssistant.md` | 200 and `success` in the body |
| 5 | `POST /api/login` with the code | 200 and a `dl_session` cookie with HttpOnly and SameSite=Strict |
| 6 | `GET /api/apps` with that cookie only | 200 |
| 7 | `POST /api/logout` with the cookie, then `GET /api/apps` with it | 401 |
| 8 | `GET /api/apps` with `X-Forwarded-For` set and no code | 401, and five wrong codes from the loopback address still lock out |
| 9 | five wrong codes, then the right code | 429 with `Retry-After` |
| 10 | `POST /api/launch` with a foreign `Origin` | 403 |
| 11 | `GET /api/apps` with `Host: evil.example:9091` | 403 |
| 12 | `POST /api/launch-intent` with `android.intent.action.DELETE`, remote install off | refused |
| 13 | `POST /api/uninstall` and `/api/upload-apk`, remote install off | 403 |
| 14 | `PUT /api/launch` | 405 |
| 15 | `POST /api/launch` with a body over 16 KiB | 413 |

The lockout cases (8 and 9) run last, because they lock the loopback address for 60 seconds. The global limit (20 wrong codes in 10 minutes) also blocks header and login authentication for everyone, so the script counts its wrong codes and stays below it before the lockout case. Order and timing are fixed in the script and recorded in a comment there.

### What the emulator cannot show

- `adb forward` makes every request arrive from loopback, so per-source-address lockout is tested for one address only.
- The Host check against a real interface address needs the emulator's own address (usually 10.0.2.15). If the runner cannot reach it, that case stays a JVM unit test and is listed in `smoke-tests.md`.
- D-pad navigation to the settings overlay is checked with `adb shell input keyevent` only if it proves stable. Toggling remote install on is a settings change on the device, so a second pass with it on is optional and recorded as a follow-up, not required by the gate.
- The emulator does not reproduce vendor TV firmware. A real-device check stays an optional pre-release step.

### Artifacts

Logcat, the response log of the request matrix, and a screenshot are uploaded on every run, with a 14 day retention, as for the other jobs.

## Home Assistant contract tests (checkpoint 3)

The request shapes in `HomeAssistant.md` and `API.md` are extracted into a fixture file (method, path, headers, body, expected status and `success` value). The smoke script replays that file. A change to a documented example then fails CI until the docs and behavior agree. Existing request shapes must not change (P6 keeps this rule).

## PR gate message (checkpoint 4)

The aggregate job lists each failing job by name and result. It prints the draft hint only when the mandatory jobs were skipped. Behavior is unchanged: it fails unless every mandatory job succeeded, with `smoke` added to the mandatory set.

## Release workflow (checkpoint 5)

### One trigger

`build-release.yml` runs only on a push of a tag matching `v<major>.<minor>.<patch>` (with an optional pre-release suffix). The `release: created` trigger and `workflow_dispatch` are removed. A release is created by the workflow, never by hand, so there is one path.

The tag must be on master (the job checks that the tagged commit is an ancestor of `origin/master`). A tag ruleset limits who can create `v*` tags. That is a repository setting, recorded in #5 once done.

### Jobs and permissions

- `verify`: runs the unit tests, lint and the emulator smoke test on the tagged commit. Read-only, no secrets.
- `build`: builds the signed release APK. It is the only job that gets the signing secrets, through a protected `release` environment with required reviewers, and it has `contents: read`.
- `publish`: downloads the build artifact and creates the GitHub release. It is the only job with `contents: write`, and it has no signing secrets.
- Actions are pinned by commit SHA, with the version in a comment, as in `pr.yml`. `softprops/action-gh-release@v1` is replaced with a pinned version, or with `gh release create` using `GITHUB_TOKEN`.
- Top-level `permissions: contents: read`.

### Version rules

- The tag is the only version input: `v1.2.3` gives versionName `1.2.3`. A tag that does not match the pattern fails the job before any build.
- `versionCode` is derived from the version, not from `GITHUB_RUN_NUMBER`: `major * 1_000_000 + minor * 1_000 + patch`. Each of minor and patch must be below 1000. This is monotonic for any increasing tag, and a re-run of the same tag produces the same code.
- The job reads the latest published release's `versionCode` (recorded in the release notes by this workflow, and read from the APK for older releases with `aapt2`/`apkanalyzer` where possible) and fails unless the new code is greater.
- Existing releases were built with `GITHUB_RUN_NUMBER` as the code. The first release under the new rule must exceed the highest code ever published. The implementation checks this against the release history and, if needed, the first tag sets a floor. This is an open decision (see below).

### Certificate continuity

The job downloads the previous release APK and compares the signing certificate SHA-256 (`apksigner verify --print-certs`) with the new APK. A different certificate fails the job, because installed copies would not update. The first release after a key change needs an explicit, reviewed override, which this design does not provide.

### Signing

The keystore is decoded to a file in the runner's temporary directory, outside the workspace, with `umask 077`, and removed in a final step that runs `if: always()`. Secrets are never echoed. The APK is verified with `apksigner verify` before upload.

### Not in this PR

This PR does not tag, sign, publish or deploy. The release workflow is first exercised by a pre-release tag after merge, decided by the maintainer.

## Open decisions

1. **versionCode floor.** Past releases used `GITHUB_RUN_NUMBER`. Options: start the new formula above the highest published code, or keep an offset. Needs the release history.
2. **Tag protection.** Whether to use a tag ruleset or the protected `release` environment alone to limit who can release.
3. **Emulator image.** Confirm that an `android-tv` x86_64 API 34 image boots reliably on the hosted runner. If it does not, fall back to `google_apis` API 34 with the same smoke script, and record the change here.
4. **Required check naming.** Whether `Smoke test` joins the required checks directly or only through `PR gate`. The design assumes only through `PR gate`, so the ruleset stays unchanged.

## Checkpoint plan

Each checkpoint is a commit on one branch and one PR. CI runs once, when the PR is marked ready, as in #3.

1. This document.
2. `smoke` job and `scripts/ci/smoke-test.sh`.
3. Contract fixture and its replay in the smoke script.
4. `PR gate` message and mandatory set.
5. `build-release.yml` rebuild, without tagging.
6. Tests for the version and versionCode rules, and the docs.
