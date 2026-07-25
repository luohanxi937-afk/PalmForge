#!/usr/bin/env python3

from pathlib import Path


workspace = Path.home() / "workspace" / "palmforge-runtime-smoke"
workspace.mkdir(parents=True, exist_ok=True)
result = workspace / "python-result.txt"
result.write_text("PALMFORGE_SMOKE_OK=42\n", encoding="utf-8")
print(result)
print(result.read_text(encoding="utf-8").strip())
