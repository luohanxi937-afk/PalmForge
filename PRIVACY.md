# Privacy

PalmForge has no project-operated account system, analytics service, advertising SDK or API relay. The Android application talks directly to the API endpoint configured by the user.

## Data stored on the device

- API endpoint, model, authentication mode, optional custom header name and the insecure-HTTP preference are stored in app-private Android preferences.
- The API credential is encrypted with AES-GCM before storage. The AES key is generated and held by Android Keystore; only the ciphertext and IV are kept in app-private preferences.
- `$HOME/.codex/config.toml` stores only an ephemeral loopback proxy URL and the name of a per-process proxy-token environment variable. It contains neither the provider endpoint nor the provider credential and is written with mode `0600`.
- Task history, workspaces and generated outputs remain in PalmForge's app-private environment unless the user exports them.
- Files explicitly exported by the user remain in public storage, normally under Downloads/PalmForge, until the user deletes them.

Clearing PalmForge application data removes its private preferences, configuration, task data and workspace. It does not remove files that were already exported to public storage or copied elsewhere.

## Credential migration

Configuration schema 4 migrates a credential previously stored in the legacy `palmforge_api/api_key` preference or the earlier encrypted preference file into `ApiKeyStore`. Provider metadata, ciphertext and IV are committed together. Rewriting the Codex configuration also deletes the legacy plaintext `$HOME/.codex/palmforge.env` file; failure to delete that file makes the save or migration fail instead of silently leaving it in use.

Migration cannot erase copies in backups, device images, logs created outside PalmForge or previously exported files. Removal of the legacy value is conditional on a successful migration, so users upgrading from an older build should reopen and save the API configuration before relying on the new storage layout.

## Credential use at runtime

PalmForge decrypts the credential only inside the Android service and uses it in a loopback HTTP proxy. Codex receives a random per-process proxy token and sends Responses API requests to `127.0.0.1`; the proxy injects the provider credential immediately before forwarding to the configured endpoint. Codex, tool shells and MCP child processes do not receive the provider credential. PalmForge no longer creates or loads a credential environment file.

Credentials are not bundled in source code or release APKs. Android Keystore and app-private storage reduce accidental disclosure; they do not protect a rooted or compromised device, malicious debugging or accessibility software, a tampered application build, or an API provider that mishandles credentials.

## Network data

Prompts, attachments, relevant workspace content and tool results may be sent to the configured endpoint as required by the agent protocol. The endpoint operator's terms and privacy policy apply.

When configuration is saved, HTTPS is accepted by default. Plain HTTP is accepted automatically only for loopback hosts (`localhost`, `127.0.0.0/8` and IPv6 loopback). A non-loopback HTTP endpoint requires the user to enable the explicit insecure-HTTP option. That option only permits the connection; it does not encrypt traffic, and credentials and task data may be intercepted or modified in transit.

On first use, PalmForge may contact the pinned Termux package sources needed by its runtime. Android, Codex CLI, Termux packages and the selected API provider can have behavior outside PalmForge's application layer.

## Android file access

PalmForge's Storage Access Framework DocumentsProvider exposes only `$HOME/workspace`. It canonicalizes document paths and rejects paths that resolve outside that directory, so `$HOME/.codex` and the rest of the private home directory are not available through this provider. The provider allows compatible Android file-picker clients to read, create, modify and delete items inside the workspace.

This boundary applies to the Android DocumentsProvider. It does not restrict the local agent itself, whose filesystem access is controlled separately by the selected PalmForge permission mode and the Codex sandbox configuration.
