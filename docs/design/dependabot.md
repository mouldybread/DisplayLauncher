# Dependabot version updates (issue #11)

Status: `.github/dependabot.yml` is on the branch for #11. Dependabot reads it from the default branch, so nothing has run yet.

## Goals

1. Get a weekly pull request for outdated Gradle dependencies and GitHub Actions.
2. Run the same required `PR gate` on every update.
3. Keep updates reviewable: few, grouped pull requests, and no auto-merge.

Out of scope: auto-merge, the Netty advisories in AGP test tooling (a separate follow-up in #2), and turning on security updates (a repository setting, see below).

## Starting point (master dd52e51)

There is no `.github/dependabot.yml`. Dependency graph and Dependabot alerts are on. The `PR gate` runs the Gradle dependency graph submission and dependency review. Versions live in `gradle/libs.versions.toml`: AGP 9.0.1, Kotlin 2.1.0, Compose BOM 2024.12.01, and libraries such as NanoHTTPD 2.3.1 and Gson 2.11.0. The workflows pin actions by commit SHA.

## Design

| Ecosystem | Directory | Schedule | Groups |
|---|---|---|---|
| `gradle` | `/` | weekly, Monday | `androidx` (`androidx.*`), `kotlin` (`org.jetbrains.kotlin*`), `agp` (`com.android.*`), `other` (everything else) |
| `github-actions` | `/` | weekly, Monday | `actions` (all) |

- A dependency goes into the first group whose pattern matches, so the order in the file matters and `other` is last.
- At most 5 open pull requests per ecosystem.
- Commit prefixes are `deps` for Gradle and `ci` for Actions.
- Major versions of Kotlin and AGP are ignored by version updates. They are bumped by hand, together, because the Compose compiler plugin follows the Kotlin version and AGP has its own Gradle and Kotlin requirements.
- Dependabot pull requests run the same `PR gate`. None of its jobs use secrets, so they run in the restricted Dependabot context.

### Pinned actions

The workflows pin actions by commit SHA with a version comment. Dependabot updates the SHA and the comment together for this form.

## Repository settings

Set by the maintainer, not by files:

- Dependabot security updates: Settings, Advanced Security. Not on at the time of writing.
- Auto-merge: leave off.

## Not verifiable before merge

- Whether the version-catalog plugin entries (`com.android.application`, `org.jetbrains.kotlin.plugin.compose`) are picked up and fall into the `agp` and `kotlin` groups. The first update pull requests show it.
- Whether the `ignore` patterns match as intended. A major Kotlin or AGP update PR would show that they do not.
- Config errors. Insights, Dependency graph, Dependabot shows the last check and any error for each ecosystem.

## Checkpoint plan

1. This document.
2. `.github/dependabot.yml`.
3. After the merge: turn on security updates and check the first run.
4. Update #2 (P2).
