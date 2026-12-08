# Toolchain upgrade: AGP, compileSdk and Compose BOM (issue #17)

Status: design. The three steps below are commits on one branch, in this order, and one PR. The status of each is in the checkpoint list of #17.

## Why

Dependabot's PR #13 raises the Compose BOM from 2024.12.01 to 2026.12.00. Its build fails in `checkDebugAarMetadata` with 26 findings. They are two requirements, repeated for Compose UI, foundation, animation and tooling 1.13.1, Material3 and Material3 ripple 1.5.0, and `androidx.core` and `core-ktx` 1.19.0:

- `compileSdk` 37 or later, and the app uses 36;
- Android Gradle plugin 9.1.0 or higher, and the app uses 9.0.1.

The two Android TV smoke jobs on #13 also failed. Their logs were not read. They build their own debug APK, so the same cause is likely.

## Starting point (master 43b781b)

| Item | Now | Where |
|---|---|---|
| AGP | 9.0.1 | `gradle/libs.versions.toml` |
| Kotlin (Compose compiler plugin) | 2.1.0 | `gradle/libs.versions.toml` |
| Gradle | 9.7.0 | `gradle/wrapper/gradle-wrapper.properties` |
| `compileSdk` | 36 | `app/build.gradle.kts` |
| `targetSdk` / `minSdk` | 35 / 29 | `app/build.gradle.kts` |
| Compose BOM | 2024.12.01 | `gradle/libs.versions.toml` |
| JDK | 17 | workflows and `compileOptions` |

The build also pins Bouncy Castle 1.87 for AGP's tooling, in the root `build.gradle.kts` and in `app/build.gradle.kts`. The comments there name AGP 9.0.1.

## What the AGP release notes say

- AGP 9.1.1 supports API level 37.0 and lower, and is the first version that does. It needs Gradle 9.3.1, SDK Build Tools 36.0.0, JDK 17 and a Kotlin Gradle plugin runtime dependency of 2.2.10.
- The Android Developers table of minimum AGP versions lists 9.1.1 for API 37.0, 9.3.1 for 37.1 and 9.4.0 for 37.2.
- The Gradle each AGP needs: 9.1 needs 9.3.1, 9.2 needs 9.4.1, 9.3 needs 9.5.0, and 9.4 and 9.5 need 9.6.0. The wrapper is at 9.7.0, so no Gradle change is needed for any of them.
- Gradle's own notes say it is tested with AGP 9.0 through 9.5.0-alpha10.

## Decisions

1. **Target AGP 9.1.1.** It is the smallest step that satisfies both library requirements: 9.1.0 or higher, and API 37.0 support. A later AGP is a separate change. This answers open decision 1 of #17.
2. **Kotlin.** AGP 9.x has a runtime dependency on Kotlin Gradle plugin 2.2.10, which is above the 2.1.0 in the version catalog. The project builds with that mix today. Whether the Compose BOM 2026.12.00 needs a newer Compose compiler plugin, which follows the Kotlin version, is not known. The BOM commit finds out. If it fails there, the Kotlin version moves to the version AGP uses or newer, as its own commit.
3. **`targetSdk` stays 35.** Only `compileSdk` changes. `compileSdk` is separate from `targetSdk`, which opts the app in to new runtime behavior. `minSdk` stays 29.
4. **Netty.** The AGP bump might change the Netty advisories listed in #2. It is checked after the bump, with the dependency tree, and not assumed.
5. **Bouncy Castle pin.** After the AGP bump, check whether 9.1.1 still pulls Bouncy Castle 1.79 and keep or drop the pin. Update the comments that name 9.0.1.
6. **One PR, three commits.** The commits are pushed one at a time, and CI runs after each push, so a failure points at one change. The PR is merged with a rebase merge, or a merge commit, so the three commits stay separate on `master`. A squash merge would lose that.

## Commits

1. **AGP 9.1.1.** Change `agp` in the version catalog. Check Gradle, lint and unit tests, and the smoke tests on API 29 and API 34. Review the Bouncy Castle pin and the comments.
2. **`compileSdk` 37.** Change `compileSdk` in `app/build.gradle.kts`. The CI image must have the API 37 platform. Check the same jobs.
3. **Compose BOM 2026.12.00.** Change `composeBom` in the version catalog, the same line Dependabot's #13 changes. If a Compose API changed, fix the code in a separate commit. Check the same jobs. Then close #13 with `@dependabot close`, because this PR replaces it.

Then update #2 and, if resolved, the Netty follow-up.

## What the checks do not show

The emulator smoke test covers the HTTP API and login. It does not show how the Compose settings overlay looks or behaves on a TV, and a Compose jump of about two years can change it. Real hardware and Android 11 to 13 are not covered, as for #7. A look at the overlay on a device or emulator before the next release is a manual step.

## Release

The first release after this change should say that the app now builds with `compileSdk` 37 and a newer Compose. It does not change which Android versions can run it.
