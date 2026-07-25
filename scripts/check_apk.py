#!/usr/bin/env python3

import argparse
import os
import re
import zipfile
from pathlib import Path


API_KEY_PATTERN = re.compile(rb"\b(?:sk|rk|pk)-[A-Za-z0-9_-]{24,}\b", re.IGNORECASE)
FORBIDDEN_BYTES = {
    b"CODEX_MOBILE_" + b"BUNDLED_API_KEY": "bundled API key support",
    b"PALMFORGE_" + b"API_KEY": "legacy provider credential environment variable",
    b"proxyHost=127.0.0.1": "machine-specific proxy",
    b"C:\\Users\\": "Windows developer path",
}


def private_markers() -> dict[bytes, str]:
    markers = dict(FORBIDDEN_BYTES)
    for marker in os.environ.get("PALMFORGE_PRIVATE_MARKERS", "").splitlines():
        if marker:
            markers[marker.encode("utf-8")] = "caller-provided private marker"
    return markers


def main() -> int:
    parser = argparse.ArgumentParser(description="Scan a PalmForge APK for release-blocking private data")
    parser.add_argument("apk", type=Path)
    parser.add_argument("--bootstrap", type=Path, help="Require this bootstrap to be embedded byte-for-byte")
    args = parser.parse_args()

    apk = args.apk.resolve()
    errors: list[str] = []
    bootstrap_library = None
    markers = private_markers()
    with zipfile.ZipFile(apk) as archive:
        corrupt = archive.testzip()
        if corrupt is not None:
            errors.append(f"Corrupt ZIP entry: {corrupt}")
        for info in archive.infolist():
            if info.is_dir():
                continue
            data = archive.read(info)
            if info.filename == "lib/arm64-v8a/libtermux-bootstrap.so":
                bootstrap_library = data
            if API_KEY_PATTERN.search(data):
                errors.append(f"Possible API key in {info.filename}")
            for marker, description in markers.items():
                if marker in data:
                    errors.append(f"Found {description} in {info.filename}")

    if args.bootstrap is not None:
        bootstrap = args.bootstrap.resolve().read_bytes()
        if bootstrap_library is None:
            errors.append("ARM64 bootstrap library is missing")
        elif bootstrap_library.find(bootstrap) < 0:
            errors.append("Embedded bootstrap does not match the requested source archive")

    if errors:
        print("APK audit failed:")
        for error in errors:
            print(f"- {error}")
        return 1

    suffix = " with matching bootstrap" if args.bootstrap is not None else ""
    print(f"APK audit passed{suffix}: {apk.name}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
