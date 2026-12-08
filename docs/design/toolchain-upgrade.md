# Toolchain upgrade: AGP, compileSdk and Compose BOM (issue #17)

Status: design. The steps below are commits on one branch, in this order, and one PR. The status of each is in the checkpoint list of #17.

## Why

Dependabot's PR #13 raises the Compose BOM from 2024.12.01 to 2026.12.00. Its build fails in `checkDebugAarMetadata` with 26 findings. They are two requirements, repeated for Compose UI, foundation, animation and tooling 1.13.1, Material3 and Material3 ripple 1.5.0, and `androidx.core` and `core-ktx` 1.19.0:

- `compileSdk` 37 or later, and the app uses 36;
- Android Gradle plugin 9.1.0 or higher, and the app uses 9.0.1.

The two Android TV smoke jobs on #13 also failed. Their logs were not read. They build their own debug APK, so the same cause is likely.

## What the other Dependabot PRs showed

| PR | Change | Result |
|---|---|---|
| #16 | Gradle 9.7.0 to 9.9.3, Gson 2.11.0 to 2.15.0 | All checks passed. Merged. |
| #15 | AGP 9.0.1 to 9.5.3 | Build, lint, unit tests and both smoke tests passed. Dependency review failed. |
| #14 | Compose compiler plugin 2.1.0 to 2.5.0 | Build and smoke tests passed. CodeQL (java-kotlin) failed. |

**#15, dependency review.** The only finding is `com.google.guava:guava@33.4.0-jre`, which the new AGP adds to the build classpath. It is flagged high severity under GHSA-xxph-c9ww-hj94, a deserialization denial of service. Versions up to 33.7.1 are affected and 33.7.2 is the first patched version. The old AGP's Guava 33.3.1 and 32.0.1 are in the same range, but dependency review only reports dependencies that a PR adds. The same report lists every Netty, gRPC and protobuf-java entry as removed and none as added, so AGP 9.5.3 should drop the Netty advisories listed in #2. That is read from the dependency list and is confirmed once the graph on `master` updates.

**#14, CodeQL.** The error is "Kotlin version 2.5.0 is too recent. CodeQL currently supports versions below 2.4.30." The normal build is not affected. Only the CodeQL extractor refuses the Kotlin compiler.

## Starting point (master 43b781b, before #16)

| Item | Now | Where |
|---|---|---|
| AGP | 9.0.1 | `gradle/libs.versions.toml` |
| Kotlin (Compose compiler plugin) | 2.1.0 | `gradle/libs.versions.toml` |
| Gradle | 9.7.0 (9.9.3 after #16) | `gradle/wrapper/gradle-wrapper.properties` |
| `compileSdk` | 36 | `app/build.gradle.kts` |
| `targetSdk` / `minSdk` | 35 / 29 | `app/build.gradle.kts` |
| Compose BOM | 2024.12.01 | `gradle/libs.versions.toml` |
| JDK | 17 | workflows and `compileOptions` |

The build also pins Bouncy Castle 1.87 for AGP's tooling, in the root `build.gradle.kts` and in `app/build.gradle.kts`. The comments there name AGP 9.0.1.

## What the AGP release notes say

- AGP 9.1.1 is the first version that supports API level 37.0. The Android Developers table lists 9.3.1 for 37.1 and 9.4.0 for 37.2.
- The Gradle each AGP needs: 9.1 needs 9.3.1, 9.2 needs 9.4.1, 9.3 needs 9.5.0, and 9.4 and 9.5 need 9.6.0. The wrapper is at 9.7.0 or later, so no Gradle change is needed for any of them.
- AGP 9.x has a runtime dependency on Kotlin Gradle plugin 2.2.10.

## Decisions

1. **Target AGP 9.5.3.** This is the version in #15. It builds with the current code and libraries and passes the smoke tests, it satisfies both library requirements (9.1.0 or higher, and API 37 support), and it removes Netty from the build classpath. This replaces the earlier choice of 9.1.1, which was only the smallest step.
2. **Pin Guava.** Add a buildscript constraint for `com.google.guava:guava` at 33.7.2-jre or later, next to the Bouncy Castle constraints in the root `build.gradle.kts`, so that dependency review passes. If the AGP tooling configurations still resolve the old version, add the same rule to `app/build.gradle.kts`. Whether the `-jre` build of 33.7.2 exists is confirmed by the build.
3. **Kotlin below 2.4.30.** CodeQL cannot run on 2.5.0, so the Compose compiler plugin stays below 2.4.30 for now. The candidate is 2.4.21. Moving off 2.1.0 is only done if the BOM commit needs it. A Dependabot `ignore` for 2.4.30 and later is a follow-up, so that #14 is not recreated, and is removed when CodeQL supports the next Kotlin version.
4. **`targetSdk` stays 35.** Only `compileSdk` changes. `compileSdk` is separate from `targetSdk`, which opts the app in to new runtime behavior. `minSdk` stays 29.
5. **Bouncy Castle pin.** After the AGP bump, check whether 9.5.3 still pulls Bouncy Castle 1.79 and keep or drop the pin. Update the comments that name 9.0.1.
6. **Compatibility note.** JetBrains' Kotlin table lists Kotlin plugins 2.4.x and 2.5.0 as fully supported only up to AGP 9.3.1 and 9.4.1. AGP 9.5.3 is beyond that range. It is a warning to watch for in the build output, not a known failure.
7. **One PR, several commits.** The commits are pushed one at a time, and CI runs after each push, so a failure points at one change. The PR is merged with a rebase merge, or a merge commit, so the commits stay separate on `master`. A squash merge would lose that.

## Commits

1. **AGP 9.5.3 and the Guava pin.** Change `agp` in the version catalog and add the constraint. Check Gradle, lint and unit tests, dependency review, CodeQL, and the smoke tests on API 29 and API 34. Review the Bouncy Castle pin and the comments.
2. **`compileSdk` 37.** Change `compileSdk` in `app/build.gradle.kts`. The CI image must have the API 37 platform. Check the same jobs.
3. **Compose BOM 2026.12.00.** Change `composeBom` in the version catalog, the same line Dependabot's #13 changes. If a Compose API changed, or the Compose compiler plugin has to move, fix that in a separate commit, keeping Kotlin below 2.4.30. Check the same jobs.

Afterwards close #13 and #15 with `@dependabot close`, because this PR replaces them, and close #14 the same way once the Kotlin version is decided. Then update #2, including the Netty follow-up if the advisories are gone.

## What the checks do not show

The emulator smoke test covers the HTTP API and login. It does not show how the Compose settings overlay looks or behaves on a TV, and a Compose jump of about two years can change it. Real hardware and Android 11 to 13 are not covered, as for #7. A look at the overlay on a device or emulator before the next release is a manual step.

## Release

The first release after this change should say that the app now builds with `compileSdk` 37 and a newer Compose. It does not change which Android versions can run it.
