# Releasing Display Launcher

A release is made by pushing a version tag. The workflow `.github/workflows/build-release.yml` builds, signs and checks the APK, attests its build provenance, then creates a draft release and checks the asset on it. Nothing is published until you publish the draft yourself.

Three jobs run for a tag: `build` (holds the signing secrets, read-only), `attest` (writes the build provenance attestation) and `publish` (writes the draft release). A manual dry run only runs `build`. The design is in `docs/design/attest-release.md`.

## One-time repository setup

- **Secrets** (Settings, Secrets and variables, Actions, Secrets): `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`.
- **Variable** (same page, Variables tab): `EXPECTED_CERT_SHA256`, the SHA-256 fingerprint of the release signing certificate, in hex (colons are fine). Get it from a published release APK with `apksigner verify --print-certs <apk>`. It is a variable, not a secret, because a fingerprint is public.
- **Tag protection** (recommended): a tag ruleset on `v*` that limits who can create release tags.

## Version rules

The tag is the only version input. The tag `vMAJOR.MINOR[.PATCH]` gives versionName `MAJOR.MINOR[.PATCH]`, with no suffixes, and minor and patch must be at most 99. The `versionCode` is derived from it:

```text
versionCode = major * 1000000 + minor * 10000 + patch * 100 + build
```

`build` is 0 for a tag build. For an untagged build made from a git checkout it is the number of commits since the last tag, capped at 99, so builds on top of a release have a higher code and install over it. Examples:

| Version | versionCode |
|---|---|
| 0.3.3 | 30300 |
| 0.3.4 | 30400 |
| 0.3.4-5-gabc1234 | 30405 |
| 0.4.0 | 40000 |
| 1.0 | 1000000 |

Releases up to 0.3.3 used the number of the workflow run as the code. Those numbers are far below the codes above, so existing installs update normally. A build with no tags available is `0.0.0-dev` with code 1.

`scripts/ci/test-version-rules.sh` tests these rules, and the PR gate runs it. Run it locally with `bash scripts/ci/test-version-rules.sh`.

## Dry run

Start the workflow by hand: Actions, Build and Release APK, Run workflow, and pick a branch. A manual run builds, signs and checks the APK but never attests it and never creates a release. The log of the step "Verify signature and version" shows the signing certificate fingerprint and the APK's `versionName` and `versionCode`.

## Making a release

1. Merge the changes to `master` and wait for the PR gate to pass.
2. Tag the merge commit and push the tag:

   ```bash
   git tag v0.3.4
   git push origin v0.3.4
   ```

3. Wait for all three jobs to pass. The `publish` job creates a draft release with the APK and a `.sha256` file, downloads the APK back from the draft, and checks its signing certificate and its attestation.
4. Open the draft on the Releases page, check the generated notes, and publish it as a pre-release or as the latest release.
5. Check a downloaded APK against the checksum file with `sha256sum -c DisplayLauncher-v0.3.4.apk.sha256`.

## Verifying a downloaded APK

Every release made with this workflow carries a build provenance attestation. Releases up to v0.3.3 do not. With the [GitHub CLI](https://cli.github.com/) installed and signed in:

```bash
gh attestation verify DisplayLauncher-v0.3.4.apk --repo mouldybread/DisplayLauncher
```

The command passes when GitHub holds a signed attestation that this repository's workflow built that exact file. It does not say the code is safe, only where the file came from. To see the signing certificate as well, run `apksigner verify --print-certs <apk>` and compare the SHA-256 with `EXPECTED_CERT_SHA256`.

## What the workflow refuses

- A tag that is not `vMAJOR.MINOR[.PATCH]`, or has a minor or patch above 99.
- A tag lower than an existing `v*` tag.
- A tagged commit that is not on `master`.
- An APK that is not signed by the certificate in `EXPECTED_CERT_SHA256`. This keeps installed copies able to update, because Android only installs updates signed with the same certificate.
- An APK whose `versionName`, or for tag builds `versionCode`, differs from what the tag implies.
- A missing `EXPECTED_CERT_SHA256` variable.
- A release asset that differs from the built APK, is not signed by the expected certificate, or has no valid attestation. The draft stays unpublished.

A failed run publishes nothing. Fix the cause and push the tag again after deleting it and any draft release it created, or tag the next version.
