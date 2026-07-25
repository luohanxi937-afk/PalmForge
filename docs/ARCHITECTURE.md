# Architecture

## Overview

PalmForge is a single Android application with three runtime layers:

1. Android UI, persistence and lifecycle management.
2. Codex app-server over newline-delimited JSON on local standard input/output.
3. A Termux-derived ARM64 userspace containing Codex CLI and installable command-line tools.

The Android application ID and namespace are `app.pforge`. PalmForge can coexist with official Termux because it does not use `com.termux` as its installed package name.

## Android layer

`CodexChatActivity` owns the touch-first task UI, task history, asynchronous attachments, permission/model/collaboration controls, streaming presentation, server-interaction dialogs, generated-file history and exports.

`CodexAppServerService` is a started and bound foreground service. It owns the Codex process, standard-input/output transport, initialization handshake, globally unique request IDs, reconnect loop, queued server interactions, dropped-listener response replay, task notifications and the partial WakeLock used while one or more turns can compute. Waiting only for human approval or input releases the WakeLock. Activity destruction detaches the listener but does not terminate the service process.

`RequestLedger`, selection epochs and `SyncIntentQueue` keep asynchronous responses tied to the service generation and selected task that created them. `PendingInteractionQueue` serializes server requests that need a user response and atomically claims either a manual response or a timeout response.

`CodexConfigActivity` stores provider settings in app-private preferences. Configuration schema 4 commits encrypted credential material and provider metadata together, rewrites legacy configuration and removes the former plaintext `$HOME/.codex/palmforge.env` file. `CodexAppServerService` regenerates `$HOME/.codex/config.toml` immediately before each process launch.

## Credential boundary

`ApiKeyStore` encrypts the API credential with AES-GCM. The encryption key is generated in Android Keystore; the same atomic preference commit stores provider metadata, ciphertext and IV. A successful legacy migration moves the earlier encrypted preference file or encrypts the old `palmforge_api/api_key` value, then removes legacy values.

At app-server launch, `CodexAppServerService` starts `ApiCredentialProxy` on an ephemeral loopback port. Codex receives only a random per-process proxy token and a local Responses API URL using `localhost`. The proxy accepts only authenticated `/responses` requests; the one-shot model discovery request also uses the same proxy boundary for `/models` aliases. Android's network security configuration permits cleartext only for this local hostname; external HTTP remains blocked unless the user explicitly enables it. The proxy strips hop-by-hop and local authentication headers, forwards to the immutable configured endpoint, and injects the real Bearer or custom-header credential inside the Android process. Redirect following is disabled.

The real credential is absent from the Codex environment, tool shells, MCP child processes and `config.toml`. The proxy session token is explicitly excluded from tool-shell inheritance, is not a provider credential and expires when the service process restarts. This boundary does not protect against a compromised PalmForge Android process, a rooted device or a maliciously modified APK.

## Endpoint validation

The configuration screen normalizes a host-only base URL by appending `/v1`. Saving accepts HTTPS endpoints, or HTTP loopback endpoints on `localhost`, `127.0.0.0/8` and IPv6 loopback. Other HTTP endpoints are rejected unless the user enables the explicit insecure-HTTP risk option. The option is a configuration guard, not transport security.

The configured provider uses the Responses wire API and supports Bearer-token, custom-header and no-auth modes.

## Agent protocol

The service starts Codex CLI in `app-server --stdio` mode and exchanges newline-delimited JSON requests, responses and notifications. Important operations include `thread/list`, `thread/start`, `thread/resume`, `thread/name/set`, `thread/archive`, `thread/unarchive`, `thread/fork`, `turn/start`, `turn/steer`, `turn/interrupt` and `item/tool/requestUserInput`. Experimental API capability is declared so `turn/start` can select Default or Plan collaboration mode.

`AppServerEventClassifier` normalizes provider errors, redacts sensitive values and prevents raw protocol JSON from being presented directly in the UI. Redaction is defense in depth and is not a substitute for credential revocation after disclosure.

## Runtime assembly

`scripts/prepare_bootstrap.py` combines:

- A pinned official Termux ARM64 bootstrap.
- A pinned Codex Termux release.
- PalmForge wrapper and package-relocation scripts.
- Complete release notices, dependency provenance and license texts under `share/doc/palmforge`.

Remote runtime inputs are locked by URL, source reference and SHA-256 in `runtime/sources.lock.json`. The build emits `app/src/main/cpp/bootstrap-aarch64.zip` and a generated hash header; both are generated artifacts and must not be committed.

## Prefix relocation

Termux packages are normally compiled for `/data/data/com.termux`. PalmForge uses `/data/data/app.pforge`. Both package identifiers have the same byte length, which permits deterministic in-place replacement in binaries and scripts.

The initial bootstrap is relocated during build. A dpkg pre-install hook relocates subsequently downloaded packages before installation, restores maintainer-script permissions, updates symlinks and regenerates package checksums.

This mechanism is Android/ARM64 specific and is a compatibility bridge, not a general package-rewriting framework.

## File boundaries

The private workspace is `$HOME/workspace`. Android Storage Access Framework imports are copied into the workspace on an I/O thread, after which no persistent source URI permission is retained. Generated output paths are indexed by thread and turn with bounded retention. Public exports use MediaStore on modern Android and Downloads/PalmForge on older supported Android versions. Open/share actions use unique cache copies and Android chooser-scoped temporary URI grants.

`TermuxDocumentsProvider` publishes only the workspace as its Storage Access Framework root. Document IDs, child creation, search and child checks use canonical paths and reject traversal outside that root. In particular, the provider does not expose `$HOME/.codex` or other app-private runtime files. This DocumentsProvider boundary is independent of the filesystem permissions granted to the local agent process.

## Trust boundaries

- The configured API endpoint receives agent requests and potentially user or workspace content.
- Codex CLI decides which tools and server interactions to request.
- PalmForge maps the selected permission mode to Codex approval and sandbox settings.
- The Android OS, app process and Termux userspace enforce the remaining process and filesystem boundaries.
- Android Keystore protects the credential encryption key at rest but does not defend a fully compromised runtime.
