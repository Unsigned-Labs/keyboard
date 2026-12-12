#!/usr/bin/env python3
"""Fetch default packs from the static Keyboard by Unsigned pack registry into a local
UNSIGNED_PACK_SOURCES layout (default/ + extras/).

Uses only the Python 3 standard library. Verifies exact byte size and SHA-256 of every
downloaded pack object against catalog.json before safely extracting it.
"""

from __future__ import annotations

import argparse
import hashlib
import io
import json
import os
import re
import sys
import urllib.request
import zipfile
from pathlib import Path

DEFAULT_REGISTRY = "https://registry.keyboard.unsigned.in"
MAX_CATALOG_BYTES = 4 * 1024 * 1024
MAX_PACK_BYTES = 32 * 1024 * 1024
SEMVER_RE = re.compile(r"^(\d+)\.(\d+)\.(\d+)(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$")
HASH_RE = re.compile(r"^[0-9a-f]{64}$")
ID_RE = re.compile(r"^[a-z0-9_-]+(\.[a-z0-9_-]+)+$")


def parse_semver(version: str) -> tuple[int, int, int, int, tuple[tuple[int, int | str], ...]]:
    m = SEMVER_RE.match(version)
    if not m:
        raise ValueError(f"Invalid SemVer: {version}")
    major, minor, patch = int(m.group(1)), int(m.group(2)), int(m.group(3))
    pre = m.group(4)
    if not pre:
        return (major, minor, patch, 1, ())
    parts = tuple((0, int(p)) if p.isdigit() else (1, p) for p in pre.split("."))
    return (major, minor, patch, 0, parts)


def latest_stable(entries: list[dict]) -> dict[str, dict]:
    chosen: dict[str, dict] = {}
    for entry in entries:
        sv = parse_semver(entry["version"])
        if sv[3] == 0:  # skip prereleases
            continue
        pid = entry["id"]
        if pid not in chosen or sv > parse_semver(chosen[pid]["version"]):
            chosen[pid] = entry
    return chosen


def fetch_bytes(url: str, max_bytes: int, exact_size: int | None = None) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": "unsigned-keyboard-ci/1"})
    with urllib.request.urlopen(req, timeout=30) as resp:
        if resp.status != 200:
            raise RuntimeError(f"HTTP {resp.status} for {url}")
        data = resp.read(max_bytes + 1)
    if len(data) > max_bytes:
        raise ValueError(f"{url} exceeded {max_bytes} byte limit")
    if exact_size is not None and len(data) != exact_size:
        raise ValueError(f"{url} size mismatch: expected {exact_size}, got {len(data)}")
    return data


def safe_extract_zip(data: bytes, target_dir: Path) -> None:
    target_dir.mkdir(parents=True, exist_ok=True)
    root = target_dir.resolve()
    with zipfile.ZipFile(io.BytesIO(data)) as zf:
        for info in zf.infolist():
            name = info.filename
            if not name or name.startswith("/") or "\\" in name or ".." in Path(name).parts:
                raise ValueError(f"Unsafe ZIP entry path: {name!r}")
            # Reject symlinks (UNIX mode 0120000 in external_attr >> 16)
            mode = info.external_attr >> 16
            if (mode & 0o170000) == 0o120000:
                raise ValueError(f"Symlink refused in ZIP: {name!r}")
            dest = (root / name).resolve()
            if dest != root and root not in dest.parents:
                raise ValueError(f"ZIP path escapes destination: {name!r}")
            if info.is_dir():
                dest.mkdir(parents=True, exist_ok=True)
            else:
                dest.parent.mkdir(parents=True, exist_ok=True)
                with zf.open(info, "r") as src, dest.open("wb") as dst:
                    dst.write(src.read())


def fetch_packs(dest: Path, registry: str, policy_path: Path, include_extras: bool = False) -> Path:
    base = registry.rstrip("/")
    policy = json.loads(policy_path.read_text(encoding="utf-8"))
    default_ids: list[str] = policy["packs"]

    catalog_bytes = fetch_bytes(f"{base}/catalog.json", MAX_CATALOG_BYTES)
    catalog = json.loads(catalog_bytes.decode("utf-8"))
    if catalog.get("schema_version") != 1:
        raise ValueError(f"Unsupported catalog schema_version: {catalog.get('schema_version')!r}")
    latest = latest_stable(catalog["packs"])

    default_dir = dest / "default"
    extras_dir = dest / "extras"
    default_dir.mkdir(parents=True, exist_ok=True)
    extras_dir.mkdir(parents=True, exist_ok=True)

    missing = [pid for pid in default_ids if pid not in latest]
    if missing:
        raise RuntimeError(f"Registry {base} is missing default packs: {', '.join(missing)}")

    to_fetch: list[tuple[dict, Path]] = [(latest[pid], default_dir / pid) for pid in default_ids]
    if include_extras:
        default_set = set(default_ids)
        for pid, entry in sorted(latest.items()):
            if pid not in default_set and entry.get("kind") not in ("speech_to_text", "translation"):
                to_fetch.append((entry, extras_dir / pid))

    for entry, out_dir in to_fetch:
        pid = entry["id"]
        sha = entry["sha256"]
        size = int(entry["size"])
        if not ID_RE.match(pid) or not HASH_RE.match(sha) or not (1 <= size <= MAX_PACK_BYTES):
            raise ValueError(f"Invalid catalog entry for {pid}")
        zip_bytes = fetch_bytes(f"{base}/objects/{sha}.zip", MAX_PACK_BYTES, exact_size=size)
        actual = hashlib.sha256(zip_bytes).hexdigest()
        if actual != sha:
            raise ValueError(f"SHA-256 mismatch for {pid}: expected {sha}, got {actual}")
        safe_extract_zip(zip_bytes, out_dir)

    catalog_policy = {
        "unremovable": policy["unremovable"],
        "platforms": policy["platforms"],
    }
    (default_dir / "catalog.json").write_text(json.dumps(catalog_policy, indent=2) + "\n", encoding="utf-8")
    print(f"Fetched {len(to_fetch)} verified packs from {base}", file=sys.stderr)
    return dest.resolve()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("dest", type=Path, help="Destination directory for UNSIGNED_PACK_SOURCES")
    parser.add_argument(
        "--registry",
        default=os.environ.get("UNSIGNED_REGISTRY_URL") or DEFAULT_REGISTRY,
        help=f"Static registry base URL (default: {DEFAULT_REGISTRY})",
    )
    parser.add_argument(
        "--policy",
        type=Path,
        default=Path(__file__).resolve().parent / "default-packs.json",
        help="Default packs policy JSON",
    )
    parser.add_argument("--include-extras", action="store_true", help="Also fetch optional typing packs into extras/")
    args = parser.parse_args()
    resolved = fetch_packs(args.dest, args.registry, args.policy, include_extras=args.include_extras)
    print(resolved)


if __name__ == "__main__":
    main()
