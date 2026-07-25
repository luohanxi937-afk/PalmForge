#!/usr/bin/env python3

import argparse
import hashlib
import json
import os
import shutil
import stat
import tarfile
import tempfile
import urllib.request
import zipfile
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
LOCK_PATH = ROOT / "runtime" / "sources.lock.json"
OVERLAY_PATH = ROOT / "runtime" / "overlay"
LICENSES_PATH = ROOT / "LICENSES"
DEFAULT_OUTPUT = ROOT / "app" / "src" / "main" / "cpp" / "bootstrap-aarch64.zip"
DEFAULT_STAMP_OUTPUT = ROOT / "app" / "src" / "main" / "cpp" / "bootstrap-sha256.h"
DEFAULT_CACHE = ROOT / ".cache" / "runtime"
MANIFEST_PATH = "share/doc/palmforge/runtime-sources.json"
DOC_ROOT = "share/doc/palmforge"
DISTRIBUTION_FILES = {
    "LICENSE.md": f"{DOC_ROOT}/LICENSE.md",
    "LICENSES/Animal-Sniffer-MIT.txt": f"{DOC_ROOT}/Animal-Sniffer-MIT.txt",
    "LICENSES/Apache-2.0.txt": f"{DOC_ROOT}/LICENSE-Apache-2.0.txt",
    "LICENSES/Checker-Framework-2.0.0-LICENSE.txt": f"{DOC_ROOT}/Checker-Framework-2.0.0-LICENSE.txt",
    "LICENSES/Codex-NOTICE.txt": f"{DOC_ROOT}/Codex-NOTICE.txt",
    "LICENSES/CommonMark-BSD-2-Clause.txt": f"{DOC_ROOT}/CommonMark-BSD-2-Clause.txt",
    "LICENSES/Commons-IO-LICENSE.txt": f"{DOC_ROOT}/Commons-IO-LICENSE.txt",
    "LICENSES/Commons-IO-NOTICE.txt": f"{DOC_ROOT}/Commons-IO-NOTICE.txt",
    "LICENSES/Creative-Commons-Attribution-2.5.txt": f"{DOC_ROOT}/Creative-Commons-Attribution-2.5.txt",
    "LICENSES/GPL-2.0-with-Classpath-exception.txt": f"{DOC_ROOT}/LICENSE-GPL-2.0-with-Classpath-exception.txt",
    "LICENSES/GPL-3.0-only.txt": f"{DOC_ROOT}/LICENSE-GPL-3.0-only.txt",
    "LICENSES/JSR305-1.3.9-ATTRIBUTION.txt": f"{DOC_ROOT}/JSR305-1.3.9-ATTRIBUTION.txt",
    "LICENSES/MIT.txt": f"{DOC_ROOT}/LICENSE-MIT.txt",
    "NOTICE": f"{DOC_ROOT}/NOTICE",
    "THIRD_PARTY_NOTICES.md": f"{DOC_ROOT}/THIRD_PARTY_NOTICES.md",
    "docs/DEPENDENCY_SOURCES.md": f"{DOC_ROOT}/DEPENDENCY_SOURCES.md",
}
FIXED_TIMESTAMP = (1980, 1, 1, 0, 0, 0)


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def verify_file(path: Path, expected_sha256: str) -> bool:
    return path.is_file() and sha256_file(path) == expected_sha256.lower()


def write_stamp(path: Path, bootstrap_sha256: str) -> None:
    content = f'#define PALMFORGE_BOOTSTRAP_SHA256 "{bootstrap_sha256}"\n'
    if path.is_file() and path.read_text(encoding="ascii") == content:
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(content, encoding="ascii", newline="\n")


def download(url: str, destination: Path, expected_sha256: str, offline: bool) -> None:
    if verify_file(destination, expected_sha256):
        return
    if destination.exists():
        destination.unlink()
    if offline:
        raise RuntimeError(f"Missing verified cached artifact: {destination}")

    destination.parent.mkdir(parents=True, exist_ok=True)
    temporary = destination.with_suffix(destination.suffix + ".part")
    request = urllib.request.Request(url, headers={"User-Agent": "PalmForge-bootstrap-builder/1"})
    try:
        with urllib.request.urlopen(request, timeout=60) as response, temporary.open("wb") as output:
            shutil.copyfileobj(response, output, length=1024 * 1024)
        if not verify_file(temporary, expected_sha256):
            raise RuntimeError(f"SHA-256 mismatch for {url}")
        temporary.replace(destination)
    finally:
        if temporary.exists():
            temporary.unlink()


def validate_distribution_files() -> None:
    mapped_licenses = {
        source_name
        for source_name in DISTRIBUTION_FILES
        if source_name.startswith("LICENSES/")
    }
    repository_licenses = {
        path.relative_to(ROOT).as_posix()
        for path in LICENSES_PATH.rglob("*")
        if path.is_file()
    }
    if mapped_licenses != repository_licenses:
        missing = sorted(repository_licenses - mapped_licenses)
        stale = sorted(mapped_licenses - repository_licenses)
        raise RuntimeError(
            f"Distribution license mapping mismatch; missing={missing}, stale={stale}"
        )
    targets = list(DISTRIBUTION_FILES.values())
    if len(targets) != len(set(targets)):
        raise RuntimeError("Distribution files contain duplicate target paths")


def input_digest(lock_bytes: bytes) -> str:
    validate_distribution_files()
    digest = hashlib.sha256(lock_bytes)
    digest.update(Path(__file__).read_bytes())
    for path in sorted(OVERLAY_PATH.rglob("*")):
        if path.is_file():
            digest.update(path.relative_to(ROOT).as_posix().encode("utf-8"))
            digest.update(path.read_bytes())
    for source_name in sorted(DISTRIBUTION_FILES):
        path = ROOT / source_name
        digest.update(path.relative_to(ROOT).as_posix().encode("utf-8"))
        digest.update(path.read_bytes())
    return digest.hexdigest()


def zip_info(name: str, mode: int) -> zipfile.ZipInfo:
    info = zipfile.ZipInfo(name, FIXED_TIMESTAMP)
    info.create_system = 3
    info.external_attr = (stat.S_IFREG | mode) << 16
    info.compress_type = zipfile.ZIP_DEFLATED
    return info


def copied_info(source: zipfile.ZipInfo) -> zipfile.ZipInfo:
    info = zipfile.ZipInfo(source.filename, source.date_time)
    info.comment = source.comment
    info.extra = source.extra
    info.create_system = source.create_system
    info.create_version = source.create_version
    info.extract_version = source.extract_version
    info.external_attr = source.external_attr
    info.internal_attr = source.internal_attr
    info.flag_bits = source.flag_bits
    info.compress_type = zipfile.ZIP_DEFLATED
    return info


def transformed(data: bytes, old_package: bytes, new_package: bytes) -> bytes:
    return data.replace(old_package, new_package)


def tar_member(archive: tarfile.TarFile, name: str) -> bytes:
    member = archive.getmember(name)
    stream = archive.extractfile(member)
    if stream is None:
        raise RuntimeError(f"Archive member is not a file: {name}")
    return stream.read()


def output_is_current(output: Path, build_digest: str, old_package: bytes) -> bool:
    if not output.is_file():
        return False
    try:
        with zipfile.ZipFile(output) as archive:
            manifest = json.loads(archive.read(MANIFEST_PATH))
        if manifest.get("buildInputSha256") != build_digest:
            return False
        verify_bootstrap(output, old_package, build_digest)
        return True
    except (KeyError, OSError, RuntimeError, ValueError, zipfile.BadZipFile):
        return False


def verify_bootstrap(path: Path, old_package: bytes, build_digest: str) -> None:
    required = {
        "bin/codex",
        "bin/codex.bin",
        "bin/libc++_shared.so",
        "bin/codex-mobile",
        "bin/palmforge-relocate-debs",
        "etc/apt/apt.conf.d/99palmforge-relocate",
        MANIFEST_PATH,
        *DISTRIBUTION_FILES.values(),
    }
    old_package_allowed = {
        MANIFEST_PATH,
        "bin/palmforge-relocate-debs",
        *DISTRIBUTION_FILES.values(),
    }
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise RuntimeError("Generated bootstrap contains duplicate entries")
        missing = required.difference(names)
        if missing:
            raise RuntimeError(f"Generated bootstrap is missing entries: {sorted(missing)}")
        manifest = json.loads(archive.read(MANIFEST_PATH))
        if manifest.get("buildInputSha256") != build_digest:
            raise RuntimeError("Generated bootstrap manifest does not match its inputs")
        for name in names:
            if name in old_package_allowed or name.endswith("/"):
                continue
            if old_package in archive.read(name):
                raise RuntimeError(f"Unrelocated package prefix remains in {name}")


def build_bootstrap(
    stock_path: Path,
    codex_path: Path,
    output: Path,
    lock: dict,
    build_digest: str,
) -> None:
    application = lock["application"]
    old_package = application["upstreamPackageName"].encode("ascii")
    new_package = application["packageName"].encode("ascii")
    if len(old_package) != len(new_package):
        raise RuntimeError("Package relocation requires equal-length package names")

    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(
        prefix="palmforge-bootstrap-", suffix=".zip", dir=output.parent, delete=False
    ) as temporary_stream:
        temporary_path = Path(temporary_stream.name)

    runtime_manifest = dict(lock)
    runtime_manifest["buildInputSha256"] = build_digest
    runtime_manifest["builder"] = "scripts/prepare_bootstrap.py"
    manifest_bytes = (json.dumps(runtime_manifest, ensure_ascii=True, indent=2, sort_keys=True) + "\n").encode("utf-8")

    try:
        with zipfile.ZipFile(stock_path) as stock, tarfile.open(codex_path, "r:gz") as codex, zipfile.ZipFile(
            temporary_path, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9, allowZip64=True
        ) as target:
            names = set()
            for source_info in stock.infolist():
                data = transformed(stock.read(source_info), old_package, new_package)
                target.writestr(copied_info(source_info), data, compresslevel=9)
                names.add(source_info.filename)

            codex_wrapper = tar_member(codex, "package/bin/codex")
            codex_wrapper = codex_wrapper.replace(
                b"#!/usr/bin/env sh", b"#!/data/data/com.termux/files/usr/bin/sh", 1
            )
            additions = {
                "bin/codex": codex_wrapper,
                "bin/codex.bin": tar_member(codex, "package/bin/codex.bin"),
                "bin/libc++_shared.so": tar_member(codex, "package/bin/libc++_shared.so"),
            }
            for name, data in additions.items():
                if name in names:
                    raise RuntimeError(f"Unexpected duplicate runtime entry: {name}")
                target.writestr(zip_info(name, 0o755), transformed(data, old_package, new_package), compresslevel=9)
                names.add(name)

            for overlay_file in sorted(OVERLAY_PATH.rglob("*")):
                if not overlay_file.is_file():
                    continue
                name = overlay_file.relative_to(OVERLAY_PATH).as_posix()
                if name in names:
                    raise RuntimeError(f"Overlay may not replace upstream entry: {name}")
                mode = 0o755 if name.startswith("bin/") else 0o644
                target.writestr(zip_info(name, mode), overlay_file.read_bytes(), compresslevel=9)
                names.add(name)

            for source_name, target_name in sorted(DISTRIBUTION_FILES.items()):
                if target_name in names:
                    raise RuntimeError(f"Unexpected duplicate runtime entry: {target_name}")
                target.writestr(
                    zip_info(target_name, 0o644),
                    (ROOT / source_name).read_bytes(),
                    compresslevel=9,
                )
                names.add(target_name)

            if MANIFEST_PATH in names:
                raise RuntimeError(f"Unexpected duplicate runtime entry: {MANIFEST_PATH}")
            target.writestr(zip_info(MANIFEST_PATH, 0o644), manifest_bytes, compresslevel=9)

        verify_bootstrap(temporary_path, old_package, build_digest)
        temporary_path.replace(output)
    finally:
        if temporary_path.exists():
            temporary_path.unlink()


def main() -> int:
    parser = argparse.ArgumentParser(description="Build the pinned PalmForge ARM64 bootstrap")
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    parser.add_argument("--stamp-output", type=Path, default=DEFAULT_STAMP_OUTPUT)
    parser.add_argument("--cache-dir", type=Path, default=Path(os.environ.get("PALMFORGE_RUNTIME_CACHE", DEFAULT_CACHE)))
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--force", action="store_true")
    args = parser.parse_args()

    lock_bytes = LOCK_PATH.read_bytes()
    lock = json.loads(lock_bytes)
    build_digest = input_digest(lock_bytes)
    old_package = lock["application"]["upstreamPackageName"].encode("ascii")
    output = args.output.resolve()
    stamp_output = args.stamp_output.resolve()
    if not args.force and output_is_current(output, build_digest, old_package):
        write_stamp(stamp_output, sha256_file(output))
        print(f"PalmForge bootstrap is current: {output}")
        return 0

    cache_dir = args.cache_dir.resolve()
    stock = lock["termuxBootstrap"]
    codex = lock["codexTermux"]
    stock_path = cache_dir / "termux-bootstrap-aarch64.zip"
    codex_path = cache_dir / "codex-termux.tgz"
    download(stock["url"], stock_path, stock["sha256"], args.offline)
    download(codex["url"], codex_path, codex["sha256"], args.offline)
    build_bootstrap(stock_path, codex_path, output, lock, build_digest)
    write_stamp(stamp_output, sha256_file(output))
    print(f"Built {output}")
    print(f"SHA-256 {sha256_file(output)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
