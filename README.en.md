# PalmForge

PalmForge is an unofficial Android interface for running a local coding agent backed by Codex CLI and a Termux-derived Linux environment.

The project is currently an ARM64-only alpha. It provides a touch-first task UI, task history, file attachments, permission controls, model and reasoning controls, mid-task steering, generated-file handling, and local Python/Git/ripgrep tools.

Users provide their own OpenAI Responses API-compatible endpoint and credentials. No API key is bundled in source code or release APKs. At runtime, Codex connects through an authenticated loopback proxy, so the provider key is not placed in the Codex or tool-process environment.

See the [Chinese README](README.md), [user guide](docs/USER_GUIDE.md), [build guide](docs/BUILDING.md), and [architecture](docs/ARCHITECTURE.md).

PalmForge is a GPL-3.0-only derivative of Termux app. The bundled Codex CLI is distributed under Apache-2.0 with its required notice. PalmForge is not affiliated with or endorsed by OpenAI or Termux.
