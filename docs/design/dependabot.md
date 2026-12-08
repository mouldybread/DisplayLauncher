# Dependabot version updates (issue #11)

Status: implemented. `.github/dependabot.yml` is on master and Dependabot security updates are on. The first update pull requests (#20 and #21, among others) ran the full `PR gate`. Auto-merge is off.

## Goals

1. Get a weekly pull request for outdated Gradle dependencies and GitHub Actions.
2. Run the same required `PR gate` on every update.
3. Keep updates reviewable: few, grouped pull requests, and no auto-merge.

Out of scope: auto-merge, the Netty advisories in AGP test tooling (a separate follow-up in #2, now closed), and turning on security updates (a repository setting, see below).

## Starting point (master dd52e51)

There was no `.github/dependabot.yml`. Dependency graph and Dependabot alerts were on. The `PR gate` runs the Gradle dependency graph submission and dependency review. Versions live in `gradle/libs.versions.toml`: at that commit AGP 9.0.1, Kotlin 2.1.0, Compose BOM 2024.12.01, and libraries such as NanoHTTPD 2.3.1 and Gson 2.11.0. The workflows pin actions by commit SHA.

## Design

| Ecosystem | Directory | Schedule | Groups |
|---|---|---|---|
| `gradle` | `/` | weekly, Monday | `androidx` (`androidx.*`), `kotlin` (`org.jetbrains.kotlin*`), `agp` (`com.android.*`), `other` (everything else) |
| `github-actions` | `/` | weekly, Monday | `actions` (all) |

- A dependency goes into the first group whose pattern matches, so the order in the file matters and `other` is last.
- At most 5 open pull requests per ecosystem.
- Commit prefixes are `deps` for Gradle and `ci` for Actions.
- Major versions of Kotlin and AGP are ignored by version updates. They are bumped by hand, together, because the Compose compiler plugin follows the Kotlin version and AGP has its own Gradle and Kotlin requirements.
- Kotlin 2.4.30 and later is also ignored (PR #19). CodeQL supports Kotlin below 2.4.30 only, so a newer Kotlin fails the required CodeQL check. This was needed because Kotlin 2.5.0 (#14) is a minor update from 2.1.0, which the major-version ignore does not cover. Remove the ignore when CodeQL supports the next Kotlin release.
- Dependabot pull requests run the same `PR gate`. None of its jobs use secrets, so they run in the restricted Dependabot context.

### Pinned actions

The workflows pin actions by commit SHA with a version comment. Dependabot updates the SHA and the comment together for this form.

## Repository settings

Set by the maintainer, not by files:

- Dependabot security updates: Settings, Advanced Security. On since 2026-12-08.
- Auto-merge: off.

## What the first runs showed

- The version-catalog plugin entries are picked up. The Kotlin plugin update (#20) arrived in the `kotlin` group, and Guava (#21) in the `other` group.
- Insights, Dependency graph, Dependabot shows no config errors.
- Not yet shown: that the Kotlin 2.4.30 ignore works. The first Monday run after PR #19 (2026-12-14) should open no Kotlin pull request for 2.4.30 or later. This is tracked in #2.

## Checkpoint plan

1. This document.
2. `.github/dependabot.yml`.
3. After the merge: turn on security updates and check the first run.
4. Update #2 (P2).
