# Security Policy

## Supported versions

Security fixes are provided for the newest published PalmForge version. Alpha builds may contain breaking changes.

## Reporting a vulnerability

Use GitHub private vulnerability reporting in the PalmForge repository when available. Do not open a public issue for an unpatched vulnerability and never include a real API key, private file, or full private configuration.

Include the PalmForge version, Android version, device architecture, reproduction steps, impact, and a minimal redacted log.

## Security model

PalmForge runs an agent with local shell access. The selected permission mode changes approval behavior but cannot make an untrusted model or endpoint safe.

- Use read-only or confirmation-required modes for unfamiliar tasks.
- Treat “full access + automatic execution” as equivalent to granting the model control of the app workspace and installed command-line tools.
- Install APKs only from a release signed by a key you trust.
- Use a scoped, revocable API credential and monitor provider usage.
- Remove secrets from prompts, attachments, screenshots and issue reports.

PalmForge does not support compiling a shared API key into the APK. Release signing credentials must only be provided through local or CI secrets.

The provider API key is encrypted with Android Keystore and remains in the Android service boundary at runtime. Codex connects through an authenticated loopback proxy using an ephemeral token; neither Codex nor its tool subprocesses receive the provider key. This reduces accidental agent-side disclosure but does not defend a rooted device, compromised Android process or tampered APK.
