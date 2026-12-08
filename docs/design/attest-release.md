# Attest the release APK (issue #9)

Status: the workflow change is on the branch for #9. The attest and publish jobs run only on a tag, so they have not run yet. A trial tag after the merge is the first test.

## Goals

1. Give each release APK a signed build provenance attestation, so a user can check which repository and workflow built it.
2. Keep each permission in one job: the signing secrets in the job that builds, the signing identity and attestation write in the job that attests, and release write in the job that publishes.
3. Check the exact asset on the draft release, not only the file the build produced.

Out of scope: SBOM attestations, attesting the checksum file, and publishing the release from the workflow (a draft stays a draft).

## Starting point (master d45f152)

`build-release.yml` had one job, `build`, with `contents: write` and the signing secrets together. It built and checked the APK and then created the draft release. There was no attestation. This replaces the single-job choice recorded in `release-and-smoke-tests.md`.

## Design

The repository is public, so artifact attestations are available. `actions/attest` needs `id-token: write` and `attestations: write`, and `contents: read` for the job.

| Job | Runs on | Permissions | Secrets | Does |
|---|---|---|---|---|
| `build` | tag and dispatch | `contents: read` | signing secrets | Builds and signs the APK, checks certificate and version, uploads the APK and `.sha256` as an artifact |
| `attest` | tag only | `contents: read`, `id-token: write`, `attestations: write` | none | Downloads the artifact, checks the checksum, attests the APK |
| `publish` | tag only | `contents: write` | none | Creates the draft release, downloads the asset back from it, and verifies it |

The `build` job exposes two outputs, the version name and whether this is a tag build. `attest` and `publish` need both, and skip on a dispatch from a branch. A dispatch is still a build-only dry run.

Actions are pinned by commit SHA: `actions/attest` v4.2.2 and `actions/download-artifact` v8.0.2. The `upload-artifact` v7 already in use pairs with `download-artifact` v8.

### What `publish` checks

A draft release is not returned by the release-by-tag endpoint, so the job reads the release by the id that `softprops/action-gh-release` outputs, finds the APK asset in it, and downloads that asset. It then checks that:

- the asset is byte for byte the APK the build job produced;
- the asset is signed by the certificate in `EXPECTED_CERT_SHA256`;
- `gh attestation verify <apk> --repo mouldybread/DisplayLauncher` accepts it.

If a check fails, the run fails and the draft stays unpublished. Delete the draft before tagging again.

### What an attestation shows

The attestation says that this workflow, in this repository, built this file from a given commit. It does not show the code is safe. Anyone with write access to the repository can still change the workflow. Signature continuity, from `EXPECTED_CERT_SHA256`, is what lets installed copies update.

## Not verifiable before merge

A manual dispatch from a branch only runs `build`. These parts first run on a tag:

- the artifact hand-off between jobs;
- the attestation step;
- reading the draft release by id and downloading its asset with `gh api`;
- `gh attestation verify` inside the workflow.

A trial tag by the maintainer after the merge checks them, as for #5. Delete the trial tag and its draft afterwards.

## Checkpoint plan

1. This document.
2. `build-release.yml` split into `build`, `attest` and `publish`.
3. `docs/releasing.md`, the README and `release-and-smoke-tests.md` brought up to date, with the `gh attestation verify` command.
4. After the trial tag, update #2.
