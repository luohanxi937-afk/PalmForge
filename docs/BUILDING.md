# Building PalmForge

## Requirements

- Git
- Python 3.10 or newer
- JDK 21; CI uses Temurin 21
- Android SDK Platform 36
- Android SDK Build Tools 36.0.0
- Android NDK 29.0.14206865
- An internet connection for Gradle dependencies and pinned runtime artifacts

The checked-in wrapper uses Gradle 9.2.1 with Android Gradle Plugin 8.13.2. `app/build.gradle` sets the effective minimum Android version to API 24, while the current Termux-derived baseline targets API 28 and compiles against API 36. The packaged runtime is ARM64 (`arm64-v8a`) only.

The current alpha is intended for GitHub sideloading and is not ready for Google Play submission.

## Configure the Android SDK

Create an ignored `local.properties` file:

~~~properties
sdk.dir=/absolute/path/to/android-sdk
~~~

On Windows, escape backslashes or use forward slashes. Do not place proxy credentials, API credentials or signing values in this file.

## Build the pinned runtime

The Android `preBuild` task invokes `scripts/prepare_bootstrap.py` automatically. To prepare or verify the runtime separately, run:

~~~bash
python scripts/prepare_bootstrap.py
~~~

The script downloads the artifacts locked by `runtime/sources.lock.json`, verifies SHA-256 values, applies the `app.pforge` prefix relocation, injects the runtime overlay and validates the result. It writes:

~~~text
app/src/main/cpp/bootstrap-aarch64.zip
app/src/main/cpp/bootstrap-sha256.h
~~~

These outputs and the download cache are ignored by Git. For an offline rebuild after the verified cache has been populated:

~~~bash
python scripts/prepare_bootstrap.py --offline --force
~~~

Set `PALMFORGE_RUNTIME_CACHE` to keep the verified download cache outside the repository. Gradle uses the `PYTHON` environment variable when set and otherwise invokes `python`.

## Build a debug APK

Windows PowerShell:

~~~powershell
$env:JAVA_HOME = "C:\path\to\jdk-21"
$env:PYTHON = "C:\path\to\python.exe"
.\gradlew.bat :app:assembleDebug
~~~

Linux/macOS:

~~~bash
export JAVA_HOME=/path/to/jdk-21
export PYTHON=/path/to/python3
./gradlew :app:assembleDebug
~~~

Debug builds enable the ARM64 ABI split by default. APKs are written under `app/build/outputs/apk/debug/` with a `PalmForge_..._arm64-v8a.apk` filename.

## Proxy configuration

Do not commit machine-specific proxy values. Configure `HTTP_PROXY` and `HTTPS_PROXY` for Python downloads. Configure Gradle proxy properties in the user's Gradle home, not this repository, when required.

## Release signing inputs

The build reads release signing only from these environment variables:

- `PALMFORGE_RELEASE_KEYSTORE`
- `PALMFORGE_RELEASE_KEY_ALIAS`
- `PALMFORGE_RELEASE_STORE_PASSWORD`
- `PALMFORGE_RELEASE_KEY_PASSWORD`

Keep the keystore and all credential sources outside the repository. If none of the four variables is set, `assembleRelease` produces an unsigned artifact. If only some are set, Gradle fails the build. See [SIGNING.md](SIGNING.md) for key custody and certificate verification.

Version overrides are also supplied through the build environment:

- `TERMUX_APP_VERSION_NAME`
- `TERMUX_APP_VERSION_CODE`
- `TERMUX_APK_VERSION_TAG` for the output filename tag

## Verification

For development changes:

~~~bash
python scripts/check_repository.py
./gradlew test
./gradlew :app:assembleDebug
~~~

For a candidate APK, scan the exact output and require its embedded runtime to match the prepared bootstrap:

~~~bash
python scripts/check_apk.py app/build/outputs/apk/release/your-release.apk --bootstrap app/src/main/cpp/bootstrap-aarch64.zip
~~~

`check_repository.py --release` additionally requires all release files to be tracked and the complete Git worktree to be clean. Run it only after the release commit is prepared:

~~~bash
python scripts/check_repository.py --release
~~~

An emulator or device test must cover first-run bootstrap installation, task creation and resume, file export, Python execution and a real request to a Responses API-compatible endpoint. Upgrade testing must also verify credential migration without printing the credential, removal of the legacy credential file, and that the Android document provider cannot browse outside the workspace.
