# Contributing

## Before opening an issue

- Search existing issues.
- Reproduce on the newest build.
- State the PalmForge version, Android version, CPU architecture, API protocol, model ID and permission mode.
- Remove API keys, private URLs, prompts, personal files and account identifiers from screenshots and logs.
- Distinguish PalmForge UI failures from API-provider failures and Termux package failures when possible.

## Pull requests

Keep each pull request focused. Follow the existing Java and Android resource style and avoid unrelated package-wide rewrites.

Before submitting:

~~~bash
python scripts/check_repository.py
python scripts/prepare_bootstrap.py
./gradlew test
./gradlew :app:assembleDebug
~~~

Changes to runtime sources must update runtime/sources.lock.json with immutable version, commit, URL, license and SHA-256 information. Do not replace pinned downloads with mutable latest URLs.

## Secrets and signing

Never commit API keys, private endpoints, keystores, signing passwords, generated credential files or local proxy settings. PalmForge deliberately rejects the pattern of bundling a shared API key for end users.

## Licensing

Contributions to the Android derivative are accepted under GPL-3.0-only unless a file clearly carries another compatible license. New third-party code must include its provenance and license in THIRD_PARTY_NOTICES.md.
