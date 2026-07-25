#!/usr/bin/env python3

import argparse
import json
import os
import re
import subprocess
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
FORBIDDEN_FILES = {
    "app/testkey_untrusted.jks",
}
FORBIDDEN_SUFFIXES = {
    ".jks",
    ".keystore",
    ".p12",
    ".pfx",
}
FORBIDDEN_BYTES = {
    b"CODEX_MOBILE_" + b"BUNDLED_API_KEY": "bundled API key support",
    b"systemProp.http." + b"proxyHost=127.0.0.1": "machine-specific Gradle proxy",
    b"systemProp.https." + b"proxyHost=127.0.0.1": "machine-specific Gradle proxy",
}
REQUIRED_RELEASE_FILES = {
    "CHANGELOG.md",
    "CONTRIBUTING.md",
    "LICENSE.md",
    "LICENSES/Animal-Sniffer-MIT.txt",
    "LICENSES/Apache-2.0.txt",
    "LICENSES/Checker-Framework-2.0.0-LICENSE.txt",
    "LICENSES/Codex-NOTICE.txt",
    "LICENSES/CommonMark-BSD-2-Clause.txt",
    "LICENSES/Commons-IO-LICENSE.txt",
    "LICENSES/Commons-IO-NOTICE.txt",
    "LICENSES/Creative-Commons-Attribution-2.5.txt",
    "LICENSES/GPL-2.0-with-Classpath-exception.txt",
    "LICENSES/GPL-3.0-only.txt",
    "LICENSES/JSR305-1.3.9-ATTRIBUTION.txt",
    "LICENSES/MIT.txt",
    "NOTICE",
    "PRIVACY.md",
    "README.md",
    "README.en.md",
    "SECURITY.md",
    "THIRD_PARTY_NOTICES.md",
    "docs/ARCHITECTURE.md",
    "docs/BUILDING.md",
    "docs/DEPENDENCY_SOURCES.md",
    "docs/RELEASING.md",
    "docs/SIGNING.md",
    "runtime/sources.lock.json",
}
API_KEY_PATTERN = re.compile(rb"\b(?:sk|rk|pk)-[A-Za-z0-9_-]{24,}\b", re.IGNORECASE)


def repository_files() -> list[str]:
    result = subprocess.run(
        ["git", "ls-files", "--cached", "--others", "--exclude-standard", "-z"],
        cwd=ROOT,
        check=True,
        capture_output=True,
    )
    return [entry for entry in result.stdout.decode("utf-8").split("\0") if entry]


def tracked_files() -> set[str]:
    result = subprocess.run(
        ["git", "ls-files", "-z"],
        cwd=ROOT,
        check=True,
        capture_output=True,
    )
    return {entry for entry in result.stdout.decode("utf-8").split("\0") if entry}


def validate_lock(errors: list[str]) -> None:
    lock_path = ROOT / "runtime" / "sources.lock.json"
    try:
        lock = json.loads(lock_path.read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        errors.append(f"Invalid runtime lock: {error}")
        return

    if lock.get("application", {}).get("packageName") != "app.pforge":
        errors.append("Runtime lock packageName must be app.pforge")
    for section in ("termuxBootstrap", "codexTermux"):
        item = lock.get(section, {})
        if not str(item.get("url", "")).startswith("https://"):
            errors.append(f"{section}.url must use HTTPS")
        if not re.fullmatch(r"[0-9a-f]{64}", str(item.get("sha256", ""))):
            errors.append(f"{section}.sha256 must be a lowercase SHA-256 digest")
    for section in ("termuxApp", "termuxBootstrap", "codexTermux"):
        item = lock.get(section, {})
        if not str(item.get("repository", "")).startswith("https://"):
            errors.append(f"{section}.repository must use HTTPS")
        if not re.fullmatch(r"[0-9a-f]{40}", str(item.get("commit", ""))):
            errors.append(f"{section}.commit must be a lowercase Git commit")


def private_markers() -> dict[bytes, str]:
    markers = dict(FORBIDDEN_BYTES)
    for marker in os.environ.get("PALMFORGE_PRIVATE_MARKERS", "").splitlines():
        if marker:
            markers[marker.encode("utf-8")] = "caller-provided private marker"
    return markers


def main() -> int:
    parser = argparse.ArgumentParser(description="Audit PalmForge source for private release data")
    parser.add_argument("--release", action="store_true", help="also require a clean, fully tracked release tree")
    args = parser.parse_args()
    errors: list[str] = []
    files = repository_files()
    tracked = tracked_files()
    markers = private_markers()

    for relative in files:
        normalized = relative.replace("\\", "/")
        path = ROOT / relative
        if not path.is_file():
            continue
        if normalized in FORBIDDEN_FILES:
            errors.append(f"Forbidden file: {normalized}")
        if path.suffix.lower() in FORBIDDEN_SUFFIXES:
            errors.append(f"Signing material must not be committed: {normalized}")
        data = path.read_bytes()
        if API_KEY_PATTERN.search(data):
            errors.append(f"Possible API key in {normalized}")
        for marker, description in markers.items():
            if marker in data:
                errors.append(f"Found {description} in {normalized}")

    if "app/src/main/cpp/bootstrap-aarch64.zip" in tracked:
        errors.append("Generated bootstrap must not be tracked")
    if "local.properties" in tracked:
        errors.append("local.properties must not be tracked")

    if args.release:
        missing = sorted(REQUIRED_RELEASE_FILES - tracked)
        for relative in missing:
            errors.append(f"Required release file is not tracked: {relative}")
        status = subprocess.run(
            ["git", "status", "--porcelain"], cwd=ROOT, check=True, capture_output=True, text=True
        ).stdout.strip()
        if status:
            errors.append("Release tree must be clean and fully committed")
        for forbidden in sorted(FORBIDDEN_FILES & tracked):
            errors.append(f"Forbidden file remains in Git index: {forbidden}")

    build_gradle = (ROOT / "app" / "build.gradle").read_text(encoding="utf-8")
    if 'applicationId "app.pforge"' not in build_gradle:
        errors.append("Android applicationId must be app.pforge")
    if "CODEX_MOBILE_" + "BUNDLED" in build_gradle:
        errors.append("Bundled credential configuration is forbidden")

    validate_lock(errors)
    if errors:
        print("Repository audit failed:")
        for error in errors:
            print(f"- {error}")
        return 1

    print(f"Repository audit passed ({len(files)} files checked)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
