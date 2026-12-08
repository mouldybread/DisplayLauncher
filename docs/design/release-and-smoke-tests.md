# Release workflow and CI smoke tests (issue #5)

Status: all six checkpoints of #5 (P1 in #2) are implemented and the PR gate passed with all of them in place. The release workflow itself only runs on a tag or a manual dispatch. A manual dispatch passed with the real certificate variable, and the fingerprint matched the published v0.3.3 APK. The tag path first runs after merge. The release workflow was later split into three jobs to attest the APK (#9, P3); see `attest-release.md`. This document describes the workflow as built in #5.

## Goals

1. Run the smoke test that #3 left manual (browser login, and a Home Assistant style call with `X-Access-Code`) in the required `PR gate`, on an Android TV emulator.
2. Replace the overlapping triggers in `build-release.yml` with one tag-driven release path.
3. Make the `PR gate` failure message name the failing job.

Out of scope: APK attestation (P3), Dependabot (P2), minSdk change (P4), service refactor (P5), HTTP refactor (P6), HTTPS/TLS.

## Starting point (master 0632572)

`build-release.yml` ran on three triggers: a `v*` tag push, a release created event, and manual dispatch. It had `contents: write` for the whole workflow, used actions by tag (`checkout@v4`, `setup-java@v4`, `upload-artifact@v4`, `softprops/action-gh-release@v1`), decoded the keystore in the job that builds, and set `versionCode` to `GITHUB_RUN_NUMBER`. A run from a non-tag ref built version `1.0.<run number>`. `app/build.gradle.kts` defaulted to versionCode 5 and versionName 0.3.2.

## Emulator smoke test (checkpoint 2)

### Job

A job `smoke` in `pr.yml`, with the same draft-skipping `if` as the other jobs, `permissions: contents: read`, no secrets, and a 45 minute timeout. It is a mandatory input of `PR gate`. It does not depend on the `build` job: it builds its own debug APK (`:app:assembleDebug`) so that it starts in parallel with the other jobs.

- Runner: `ubuntu-latest`. KVM is enabled first with a udev rule for `/dev/kvm`, as the emulator action documents.
- Emulator: `api-level: 34`, `target: android-tv`, `arch: x86`, `profile: tv_1080p`, `disable-animations: true`, through `reactivecircus/android-emulator-runner` pinned to the v2.38.0 commit. The `x86` image booted on the hosted runner in every gate run. Whether an `x86_64` image of this target exists or boots was not tested, so `x86` is the recorded choice. An informational step lists the Android TV images the SDK offers.
- The script is `scripts/ci/smoke-test.sh`. It exits non-zero if any check fails, and the step fails with it.

Not implemented, deliberately: an AVD cache, and a retry for emulator boot. Every run so far booted on the first attempt. Test failures are never retried.

### Reading the access code

The code is stored in `remote_access.xml` (see `remote-auth.md`). The debug APK is debuggable, so the script runs `adb shell run-as com.tpn.displaylauncher cat shared_prefs/remote_access.xml` and parses the six digit code. This needs no change to app code, and the release build is untouched. The code is never printed. If the preference key or format changes, the script and the unit tests fail together.

### Starting the service

Install the APK, launch the main activity with `adb shell am start`, and wait for `GET /api/health` to answer through `adb forward tcp:9091 tcp:9091`. The script waits up to 180 seconds and starts the activity again every fifth attempt. Port 9091 is the app's fixed port.

### Request matrix

All requests go to `http://127.0.0.1:9091` through the forward, so the Host header is `127.0.0.1:9091`. The script also checks response shape (the `apps` array, a `success` field, `remotePackageOps` being false) and the cookie attributes.

| # | Request | Expect |
|---|---|---|
| 1 | `GET /api/health`, no code | 200 |
| 2 | `GET /api/apps`, no code | 401 |
| 3 | `GET /api/apps` with `X-Access-Code: <code>` | 200 (Home Assistant path) |
| 4 | `POST /api/launch` with the header and a JSON body from `HomeAssistant.md` | 200 and `success` in the body |
| 5 | `POST /api/login` with the code | 200 and a `dl_session` cookie with HttpOnly and SameSite=Strict |
| 6 | `GET /api/apps` with that cookie only | 200 |
| 7 | `POST /api/logout` with the cookie, then `GET /api/apps` with it | 401 |
| 8 | `GET /api/apps` with `X-Forwarded-For` set and no code | 401 |
| 9 | five wrong codes, then the right code | 401 five times, then 429 with `Retry-After` |
| 10 | `POST /api/launch` with a foreign `Origin` | 403 |
| 11 | `GET /api/apps` with `Host: evil.example:9091` | 403 |
| 12 | `POST /api/launch-intent` with `android.intent.action.DELETE`, remote install off | 403 |
| 13 | `POST /api/uninstall` and `/api/upload-apk`, remote install off | 403 |
| 14 | `PUT /api/launch` | 405 |
| 15 | `POST /api/launch` declaring a body over 16 KiB | 413 |

The lockout case (9) runs last, because it locks the loopback address for 60 seconds. The global limit (20 wrong codes in 10 minutes) also blocks header and login authentication for everyone, so the script sends only five wrong codes. Order and timing are fixed in the script and recorded in a comment there. Case 15 uses a raw socket in Python, because curl can fail while sending a body that the server refuses early.

### What the emulator cannot show

- `adb forward` makes every request arrive from loopback, so per-source-address lockout is tested for one address only, and case 8 shows only that `X-Forwarded-For` grants no access, not that it cannot change the lockout address.
- The Host check against a real interface address needs the emulator's own address (usually 10.0.2.15). It is not tested in the emulator and stays a JVM unit test.
- D-pad navigation to the settings overlay is not tested. Toggling remote install on is a settings change on the device, so a second pass with it on is a follow-up, not required by the gate.
- The emulator does not reproduce vendor TV firmware. A real-device check stays an optional pre-release step.

### Artifacts

Logcat, the response log of the request matrix (`results.log`), and a screenshot are uploaded on every run as `smoke-test-results`, with 14 day retention, as for the other jobs.

## Home Assistant contract tests (checkpoint 3)

There is no separate fixture file. `scripts/ci/ha-contract.py`, run from the smoke script just before the lockout cases, reads the `rest_command` examples in `HomeAssistant.md`, fills in the placeholders the way Home Assistant would (`{{ name }}` and `| default('...')` only), and sends the resulting requests to the emulator. A change to a documented example, or to what the server does with it, then fails CI.

It checks that:

- each of the three REST commands has a URL on port 9091, a method, a content type, the `X-Access-Code` header and a payload that renders to valid JSON;
- each command's endpoint has a matching `### METHOD path` heading in `API.md`, and the package example matches the main example;
- the `launch_app`, `launch_intent` (defaults, YouTube, camera extra) and `uninstall` examples get the documented answers (200 with a `success` field, and 403 with "turned off" for uninstall while remote install is off);
- three `launch-intent` bodies in the `API.md` curl examples are still in the file and are accepted;
- an address by hostname gets 403 with "Unrecognized Host";
- `HomeAssistant.md` and `API.md` refer only to defined `rest_command` names. `API.md` used to refer to `rest_command.launch_app_with_intent`, a name from before the commands got the `display_launcher_` prefix (the rewrite in d536174). It now uses `display_launcher_launch_intent`, and an undefined name in either file fails the check.

Existing request shapes must not change (P6 keeps this rule).

## PR gate message (checkpoint 4)

The aggregate job prints each mandatory job's result, lists failed or cancelled jobs by name, and lists skipped jobs separately. It prints the draft hint only when the PR is a draft; otherwise a skipped job is reported as skipped because a job it depends on did not succeed. Behavior is otherwise unchanged: it fails unless every mandatory job succeeded, now with `smoke` in the mandatory set. Dependency review is only required on pull requests. The failure path has not yet run on a real failing job.

## Release workflow (checkpoint 5)

The workflow follows the setup of `mouldybread/adb-auto-enable`. The release steps are in `docs/releasing.md`.

### One trigger

`build-release.yml` runs on a push of a tag matching `v[0-9]+.[0-9]+*`, and on manual dispatch, which builds and checks but never creates a release. The `release: created` trigger is removed. A release is created by the workflow as a draft, which the maintainer reviews and publishes.

For a tag build the job requires the strict form `vMAJOR.MINOR[.PATCH]`, a minor and patch of at most 99, no higher existing `v*` tag, and a tagged commit that is an ancestor of `origin/master`. A tag ruleset on `v*` limits who can create, move or delete release tags. It is a repository setting, and the maintainer has created it.

### Job and permissions

Superseded in #9: the workflow is now three jobs, `build`, `attest` and `publish`, each with its own permissions. See `attest-release.md`. The rest of this section describes the single job built in #5.

One job, `build`, with `contents: write` to create the draft release, and top-level `permissions: contents: read`. It uses the signing secrets in the same job. Actions are pinned by commit SHA, and the JDK, Gradle setup and `bash ./gradlew` calls match `pr.yml`. The job runs the unit tests, decodes the keystore, builds the release APK, verifies it, renames it, writes a SHA-256 checksum, uploads the artifact, and for tag builds creates the draft release with `softprops/action-gh-release` pinned to a commit. The keystore file is removed in a final `if: always()` step.

### Version rules

The tag is the only version input. `versionName` and `versionCode` are derived in `app/build.gradle.kts`: `versionCode = major * 1000000 + minor * 10000 + patch * 100 + build`, where `build` is the number of commits since the tag in a `git describe` name, capped at 99, and 0 for a tag build. For a tag build the workflow computes the expected code in shell too and fails if the built APK differs. Without any version input and without git tags the build is `0.0.0-dev` with code 1.

Releases up to 0.3.3 used `GITHUB_RUN_NUMBER` as the code, a small number. The new codes (0.3.4 is 30400) are far above it, so no floor or offset is needed and existing installs update normally.

### Certificate continuity

The job compares the SHA-256 of the APK's signing certificate with the repository variable `EXPECTED_CERT_SHA256` and fails on a mismatch or if the variable is missing. The variable was set from the signing certificate and checked against the published v0.3.3 APK. This replaces the earlier plan to download the previous release APK and compare against it.

### Differences from the first plan

- One job instead of separate `verify`, `build` and `publish` jobs. The signing secrets and `contents: write` share a job, and there is no protected `release` environment. (Split into three jobs in #9.)
- The smoke test does not run again on the tag commit. The tag must be on `master`, and the push to `master` runs the PR checks.
- Manual dispatch is kept, as a build-only dry run that also uses the signing secrets.
- The release is a draft, not published by the workflow.
- No build provenance attestation in #5. It was added in #9 (P3).

### Not in this PR

This PR does not tag, publish or deploy. The tag path is first exercised by a pre-release tag after merge, decided by the maintainer.

## Version rule tests (checkpoint 6)

`scripts/ci/test-version-rules.sh` runs the real build logic. It calls Gradle with `-PCI_VERSION_NAME=<version>` and the `:app:printVersion` task, which prints the resolved `versionName` and `versionCode`, and runs in the `build` job of the PR gate. It checks the release versions (0.3.3, 0.3.4, 0.3.5, 0.4.0, 1.0, 1.2.3, 0.99.99), untagged builds (5 and 99 commits since the tag, a count above 99 being capped, and a suffix that is not a describe name), and refused versions (minor or patch above 99, text that is not a version, a leading `v`). It also checks that codes increase across the sequence of releases and untagged builds.

Not covered until the first tag: the tag format, highest-tag and master-ancestry checks in `build-release.yml`, the shell code that computes the expected `versionCode`, and the `git describe` path with no `-PCI_VERSION_NAME`.

## Decisions

Resolved:

- **Emulator image.** `android-tv`, API 34, `x86`, on the hosted runner. An `x86_64` image was not tried. If the image ever stops booting, fall back to `google_apis` API 34 with the same script and record the change here.
- **Required check naming.** `smoke` is required only through `PR gate`, so the ruleset is unchanged.
- **versionCode floor.** No floor or offset: the new formula is far above the old run-number codes.
- **Certificate continuity.** A repository variable, `EXPECTED_CERT_SHA256`.
- **Tag protection.** A tag ruleset on `v*`, created by the maintainer.

Open:

1. **Dispatch with secrets.** Manual dispatch from any branch can read the signing secrets. Removing the dispatch trigger would close that, at the cost of the dry run.

## Checkpoint plan

Each checkpoint is a commit on one branch and one PR. CI runs when the PR is marked ready, as in #3, and again on each push after that.

1. This document. Done.
2. `smoke` job and `scripts/ci/smoke-test.sh`. Done.
3. Home Assistant contract check, `scripts/ci/ha-contract.py`. Done.
4. `PR gate` message and mandatory set. Done.
5. `build-release.yml` rebuild and the derived `versionCode`, without tagging. Done.
6. Version rule tests, `docs/releasing.md`, and this document brought up to date. Done.
