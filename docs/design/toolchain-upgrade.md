# Toolchain upgrade: AGP, compileSdk and Compose BOM (issue #17)

Status: implemented on this branch in four commits, all checks green on each push. Merge is pending. The status of each step is in the checkpoint list of #17.

## Why

Dependabot's PR #13 raises the Compose BOM from 2024.12.01 to 2026.12.00. Its build fails in `checkDebugAarMetadata`. The Compose and AndroidX libraries in the new BOM need two things the app did not have:

- API 37.1 or later to compile against (the app used API 36), and
- Android Gradle plugin 9.1.0 or higher (the app used 9.0.1).

The first draft of this note said "`compileSdk` 37". That was wrong. Compose 1.13.1 needs API 37.1, which is the first minor release of API 37, and a plain `compileSdk = 37` still fails with the same findings. Commit 2 below passed only because the BOM was not yet upgraded.

## What the other Dependabot PRs showed

| PR | Change | Result |
|---|---|---|
| #16 | Gradle 9.7.0 to 9.9.3, Gson 2.11.0 to 2.15.0 | All checks passed. Merged. |
| #15 | AGP 9.0.1 to 9.5.3 | Build, lint, unit tests and both smoke tests passed. Dependency review failed on Guava. |
| #14 | Compose compiler plugin 2.1.0 to 2.5.0 | Build and smoke tests passed. CodeQL (java-kotlin) failed: "Kotlin version 2.5.0 is too recent. CodeQL currently supports versions below 2.4.30." |

The Guava finding on #15 is `com.google.guava:guava@33.4.0-jre` (GHSA-xxph-c9ww-hj94, a deserialization denial of service, fixed in 33.7.2). Dependency review only reports dependencies that a PR adds, so the older Guava versions that were already in the graph were not flagged. The same report lists all Netty, gRPC and protobuf-java entries as removed and none added, so AGP 9.5.3 should drop the Netty advisories listed in #2. That is read from the dependency list and is confirmed once the graph on `master` updates.

## Final state of the build

| Item | Before | After | Where |
|---|---|---|---|
| AGP | 9.0.1 | 9.5.3 | `gradle/libs.versions.toml` |
| Compose BOM | 2024.12.01 | 2026.12.00 | `gradle/libs.versions.toml` |
| Compile API level | 36 | 37.1 | `app/build.gradle.kts` |
| Guava on the AGP tooling classpath | 33.3.1 and 32.0.1 | 33.7.2-jre or later (pinned) | `build.gradle.kts` and `app/build.gradle.kts` |
| Gradle | 9.7.0 | 9.9.3, from #16 | wrapper |
| Kotlin Compose compiler plugin | 2.1.0 | 2.1.0, unchanged | `gradle/libs.versions.toml` |
| `targetSdk` / `minSdk` | 35 / 29 | 35 / 29, unchanged | `app/build.gradle.kts` |

## Decisions

1. **AGP 9.5.3.** This is the version in #15. It satisfies the 9.1.0 requirement, supports API 37.1 (first supported in AGP 9.3.1) and removes Netty from the build classpath. Gradle 9.9.3 is above the 9.6.0 that AGP 9.4 and 9.5 need.
2. **Pin Guava in two places.** A buildscript constraint in the root `build.gradle.kts` was not enough, because dependency review still flagged 33.4.0-jre. A resolution rule in `app/build.gradle.kts`, next to the Bouncy Castle rule, cleared it. The rule only matches `-jre` versions, which is the flavor AGP uses. Guava is not on the app's runtime classpath. Drop both pins once AGP ships a fixed version.
3. **Kotlin stays at 2.1.0.** Kotlin 2.5.0 (#14) does not work with CodeQL, which supports versions below 2.4.30. The new BOM compiled and passed with the 2.1.0 plugin, so no Kotlin change was needed. A Dependabot `ignore` for 2.4.30 and later is a follow-up so that #14 is not recreated. Remove it once CodeQL supports the next Kotlin release.
4. **`targetSdk` stays 35.** Only the compile API level changed. It is separate from `targetSdk`, which opts the app in to new runtime behavior. `minSdk` stays 29.
5. **API 37.1 and not 37.2.** The Compose findings ask for 37.1 or later and suggest 37.2. 37.1 is the minimum that works. The syntax is `compileSdk { version = release(37) { minorApiLevel = 1 } }`.
6. **Bouncy Castle pin.** Kept. Whether AGP 9.5.3 still pulls Bouncy Castle 1.79 was not checked, because the pin hides it. Checking it is a follow-up.
7. **One PR, several commits.** The commits are merged with a rebase merge or a merge commit so that the steps stay separate on `master`. A squash merge would lose that.

## Commits

1. Design note, then its revision.
2. AGP 9.5.3 and the Guava constraint in the root `build.gradle.kts`.
3. Guava resolution rule in `app/build.gradle.kts`, which made dependency review pass.
4. Compile API level 37.
5. Compose BOM 2026.12.00. It failed on the API 37.1 requirement.
6. Compile API level 37.1. All checks green.

After the merge, close #13 and #15 with `@dependabot close`, because this PR replaces them, and close #14 once the Dependabot ignore is in. Then update #2, including the Netty follow-up if the advisories are gone.

## What the checks do not show

The emulator smoke test covers the HTTP API and login. It does not show how the Compose settings overlay looks or behaves on a TV, and a Compose jump of about two years can change it. Real hardware and Android 11 to 13 are not covered, as for #7. A look at the overlay on a device or emulator before the next release is a manual step.

## Release

The first release after this change should say that the app now builds with a newer Compose and API 37.1. It does not change which Android versions can run it.
