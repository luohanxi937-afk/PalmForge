# Changelog

All notable PalmForge changes are documented here.

## 0.3.0-alpha.6

- Replaced the launcher and TV banner artwork with the PF monogram icon direction.
- Added an Android 13 monochrome launcher mark for themed icons.

## 0.3.0-alpha.5

- Hardened model discovery against HTML fallback pages and compatible HTTP error responses.
- Added regression coverage for trying the next model-list endpoint after a non-JSON response.
- Fixed Android cleartext-policy blocking of the local credential proxy during model discovery.

## 0.3.0-alpha.4

- Added provider model discovery from standard and common compatible model-list endpoints.
- Added a manual model fallback, cached model metadata, and configuration-page model suggestions.

## 0.3.0-alpha.3

- Persisted queued user prompts with stable client message IDs so Activity recreation no longer duplicates or loses a pending turn.
- Prevented restored activities from submitting a second `turn/start` while the original request is still awaiting the app-server response.
- Added Android package-visibility declarations and explicit read grants for generated-file open and share actions.
- Verified MediaStore publication before reporting a generated file as saved to Downloads.

## 0.3.0-alpha.2

- Serialized concurrent approval and user-input requests so no interaction is lost, duplicated or answered twice.
- Preserved pending sends and task steering across Activity recreation while moving workspace scans off the UI thread.
- Released the active-task WakeLock whenever every running task is waiting for human input.
- Encrypted API credentials with Android Keystore, migrated legacy preferences and removed shell-visible credential files.
- Added a loopback credential proxy so Codex and tool processes never receive the provider API key; runtime TOML now contains only an ephemeral local endpoint and session token name.
- Restricted Android document access to the workspace and added canonical path traversal checks.
- Limited file URI grants to the app selected by the Android chooser, generated unique share copies and narrowed hidden Termux components to app-internal use.
- Embedded complete release notices, dependency provenance and attribution-sensitive license texts in the generated runtime.
- Blocked remote plaintext HTTP endpoints unless users explicitly acknowledge the risk.
- Redacted startup diagnostics, removed stale error logs and strengthened repository and APK secret audits.
- Replaced inherited Termux launcher and TV artwork with PalmForge branding.

## 0.3.0-alpha.1

- Added Default and Plan collaboration modes, including native multi-question Agent prompts and background auto-resolution.
- Allowed active tasks to continue in the background while users switch threads or create another task.
- Persisted generated-file cards by thread and turn so open, download and share actions survive background completion and history reloads.
- Added background response replay and service-side thread persistence to prevent duplicate empty tasks after Activity detachment.
- Paused WakeLock ownership while a task waits for human input and added periodic renewal for long silent commands.
- Moved attachment imports off the UI thread, enforced a 64 MB per-file limit and prevented duplicate tool installation after recreation.
- Added visible task action menus, a working Settings entry and common source/configuration files to the workspace browser.
- Stopped streaming updates from forcing the conversation to the bottom while the user is reviewing earlier messages.

## 0.2.0-alpha.1

- Moved Codex app-server ownership into a sticky foreground Android service.
- Added background task survival, active-turn WakeLock handling, completion notifications and deferred approval delivery.
- Added transport-generation and task-selection request scoping to reject stale responses.
- Added tested stream-error classification, credential redaction and state-sync intent serialization.
- Added task search, cursor pagination, archived-task view, rename, archive, restore and full-thread fork actions.
- Added phase-specific running text and preserved elapsed time across Activity recreation.
- Added Markdown rendering for completed Agent responses.

## 0.1.0-alpha.1

- Added an Android-native, touch-first task interface backed by Codex app-server.
- Added independent task creation, history loading and task switching.
- Added file attachments, four permission modes, model selection and reasoning-effort selection.
- Added running-task steering, stop controls, animated activity state and elapsed time.
- Collapsed verbose reasoning, commands and tool details by default.
- Added generated-file discovery and export to Downloads/PalmForge.
- Added configurable bearer, custom-header and no-auth API modes.
- Added friendly stream-disconnect handling and active-turn state recovery.
- Added reproducible ARM64 runtime assembly from pinned Termux and Codex Termux artifacts.
- Added package-prefix relocation for Termux packages installed under app.pforge.
- Removed bundled credential support and the upstream public test signing key.
