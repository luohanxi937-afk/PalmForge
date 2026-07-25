# Releasing PalmForge

## Release policy

Publish only source-corresponding, project-signed APKs. Never publish a debug-signed APK as a stable release, never use the public Termux test key, and never bundle an API credential for convenience.

The Android signing key is a long-lived release identity and must remain stable across updates. API credentials used for development or acceptance testing are operational secrets: revoke and replace any that were pasted into chats, issues, logs, screenshots, build environments or otherwise exposed before a public release.

## Prepare the source

1. Choose `TERMUX_APP_VERSION_NAME` and a monotonically increasing `TERMUX_APP_VERSION_CODE`; use `TERMUX_APK_VERSION_TAG` when a specific artifact filename is required.
2. Update `CHANGELOG.md` and all release-facing documentation.
3. Confirm `runtime/sources.lock.json` identifies immutable runtime inputs and valid SHA-256 values.
4. Confirm `LICENSE.md`, `NOTICE`, `THIRD_PARTY_NOTICES.md` and corresponding-source information cover the shipped runtime.
5. Remove local endpoints, proxy settings, developer paths and credentials from the source tree. Revoke exposed API credentials rather than relying on redaction or scanning.
6. Run the normal repository audit and tests, commit the complete release source, then run the release audit against the clean tree.

~~~bash
python scripts/check_repository.py
./gradlew test
git diff --check
python scripts/check_repository.py --release
~~~

The normal audit scans tracked and non-ignored untracked files for key-like values, forbidden signing formats, bundled-credential support, machine-specific proxy markers, application ID errors and invalid runtime locks. `--release` also requires the designated release files to be tracked and `git status --porcelain` to be empty.

The audit does not scan ignored files, external directories, backups or prior Git history. `PALMFORGE_PRIVATE_MARKERS` can add project-specific strings to source and APK scans through a trusted environment or CI secret, with one marker per line; do not commit the marker values. Passing an audit never makes revocation unnecessary after a credential has been disclosed.

## Rotate test credentials

Before public testing or publication:

1. Revoke API credentials that were used in development when their confidentiality is uncertain.
2. Create a least-privilege temporary credential for final endpoint testing.
3. Configure it manually on the test device; do not inject it into source, runtime overlays or APK resources.
4. Revoke the temporary credential after acceptance testing and provide no default credential in the release.

This rotation applies to API and service credentials. Do not replace the established Android release signing key unless performing a separately planned signing-key migration supported by the distribution channel.

## Build and sign

Prepare the exact runtime that will be embedded:

~~~bash
python scripts/prepare_bootstrap.py --force
~~~

Provide all four `PALMFORGE_RELEASE_*` variables described in [SIGNING.md](SIGNING.md) from external key storage, along with the selected version variables, then run:

~~~bash
./gradlew clean :app:assembleRelease
~~~

If no release-signing variables are provided, this command can produce an unsigned APK. If only some are provided, the build fails. Publication requires the signed output.

## Audit the artifact

Run all checks against the exact APK selected for publication:

~~~bash
python scripts/check_apk.py app/build/outputs/apk/release/your-release.apk --bootstrap app/src/main/cpp/bootstrap-aarch64.zip
apksigner verify --verbose --print-certs app/build/outputs/apk/release/your-release.apk
~~~

`check_apk.py` verifies ZIP integrity, scans entries for key-like data and forbidden private markers, and, with `--bootstrap`, checks that the prepared bootstrap is embedded in the ARM64 bootstrap library. It does not prove that every possible secret format is absent.

Generate and record a SHA-256 checksum without modifying the artifact. Verify that the package name is `app.pforge`, the version is the intended release version and the signer certificate matches the established release identity.

## Device acceptance

Test the exact signed artifact on a clean ARM64 Android emulator or device and as an upgrade over the previous public version. Cover at least:

- First-run bootstrap installation and app-server startup.
- A real Responses API-compatible request using the temporary test credential.
- Python, Git and ripgrep execution in the local runtime.
- Task creation, history resume, Plan-mode input, interruption and concurrent tasks.
- Attachment import, generated-file discovery, download/export, open/share and workspace access through Android's file picker.
- Upgrade migration to encrypted `ApiKeyStore` storage and deletion of the legacy `$HOME/.codex/palmforge.env` file.
- Confirmation, without printing the environment, that tool shells do not receive `PALMFORGE_API_KEY`.
- Confirmation that the DocumentsProvider exposes `$HOME/workspace` but cannot browse `$HOME/.codex` or escape through a crafted path.
- Background notification behavior and process recovery after the activity is recreated.

Revoke the temporary API credential after these checks.

## Publish

Create the source tag only from the audited release commit. Attach the exact signed APK, its SHA-256 checksum and release notes to that tag. GPL-3.0 requires corresponding source availability; do not publish an APK whose exact source and runtime lock are unavailable.

Release notes must identify:

- Version name and version code.
- Supported Android version and ARM64-only CPU requirement.
- Alpha or stable status, first-run network requirements and known provider limitations.
- APK SHA-256 checksum and signer certificate SHA-256 fingerprint.
- Material security or migration changes, including the credential-storage migration when applicable.

After upload, download the public attachment, verify its checksum and signer again, and install that downloaded file over the previous release before announcing completion.
