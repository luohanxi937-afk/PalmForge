# Release Signing

## Release identity

The source repository contains no release private key and does not hard-code a signing certificate. A certificate fingerprint is authoritative only when obtained from the exact signed APK being published. Do not carry forward a fingerprint from an older local build unless that APK was deliberately signed with the same permanent release key.

Choose the permanent Android release identity before distributing the first public APK. Every later update for application ID `app.pforge` must use the same signing key. Rotating an API credential before release is required when it may have been exposed; rotating the Android signing key between ordinary releases would instead break update compatibility.

## External key custody

Keep all signing material outside the PalmForge repository. A local Windows installation may use a dedicated directory such as `%USERPROFILE%\.palmforge-signing`, but Gradle does not assume that path: the keystore location is supplied explicitly through the build environment.

Do not store a keystore, alias, password, recovery material or decrypted secret in repository files, `local.properties`, Gradle properties, shell scripts, release notes or CI logs. The repository ignores common keystore extensions as defense in depth, but an ignored in-repository file is still poor key custody and is not examined by the release-tree audit.

Maintain multiple encrypted offline backups of the permanent keystore and its recovery information. Losing either the key or its credentials prevents compatible updates. Disclosure allows an attacker to forge updates signed as PalmForge.

## Gradle interface

Release signing is configured only when all four variables are present:

- `PALMFORGE_RELEASE_KEYSTORE`: path to the external keystore
- `PALMFORGE_RELEASE_KEY_ALIAS`: alias of the release key
- `PALMFORGE_RELEASE_STORE_PASSWORD`: keystore credential supplied by a password manager or CI secret
- `PALMFORGE_RELEASE_KEY_PASSWORD`: key credential supplied by a password manager or CI secret

Do not write literal secret values into a committed command file. With all four variables provided to the Gradle process, build the release artifact:

~~~powershell
.\gradlew.bat clean :app:assembleRelease
~~~

~~~bash
./gradlew clean :app:assembleRelease
~~~

Supplying only part of the signing configuration fails immediately. Supplying none produces an unsigned release artifact; do not publish it as a signed release.

After a local build, remove password variables from the interactive environment without displaying their values:

~~~powershell
Remove-Item Env:PALMFORGE_RELEASE_STORE_PASSWORD -ErrorAction SilentlyContinue
Remove-Item Env:PALMFORGE_RELEASE_KEY_PASSWORD -ErrorAction SilentlyContinue
~~~

## Verify the certificate

Use Android SDK `apksigner` against the exact artifact selected for publication:

~~~bash
apksigner verify --verbose --print-certs path/to/PalmForge-release.apk
~~~

Record the signer certificate SHA-256 fingerprint and the APK SHA-256 checksum in the release notes. Compare the signer fingerprint with the previous public release before publishing an update, then install that exact artifact over the previous version on a clean test device.

The current repository has CI for audit, tests and a non-release debug build; it has no automated release-signing workflow. Public release signing therefore remains an explicit maintainer operation.
