"""Helpers for the data tools: write payload files into a pack directory and keep pack.json's file
list (size, SHA-256) in step, and write AOSP combined word lists.

`packtool hash <pack-dir>` does the same file-list update; this copy lets the Python tools run
without a Rust toolchain.

Pack sources live outside the repository, in the directory named by UNSIGNED_PACK_SOURCES
(`default/` = bundled packs with catalog.json, `extras/` = optional packs); the generators write
there. See docs/packs.md.
"""

import hashlib
import json
import math
import os
import sys
import urllib.request
from pathlib import Path

ENV = "UNSIGNED_PACK_SOURCES"


def sha256(path) -> str:
    digest = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def pinned(entry: dict, url: str, target: Path, offline: bool, lockfile) -> Path:
    """`target` with the size and SHA-256 pinned in `entry`, downloading `url` first if it is
    missing (never with `offline`)."""
    if not target.exists():
        if offline:
            raise SystemExit(f"{target} is missing (run without --offline to download {url})")
        target.parent.mkdir(parents=True, exist_ok=True)
        part = target.with_suffix(target.suffix + ".part")
        print(f"downloading {url}", file=sys.stderr)
        with urllib.request.urlopen(url) as response, open(part, "wb") as out:
            while block := response.read(1 << 20):
                out.write(block)
        part.rename(target)
    if target.stat().st_size != entry["size"] or sha256(target) != entry["sha256"]:
        raise SystemExit(f"{target} does not match the size/SHA-256 pinned in {lockfile}")
    return target


def pack_sources() -> Path:
    """$UNSIGNED_PACK_SOURCES, checked like packtool checks it (same messages)."""
    value = os.environ.get(ENV)
    if not value:
        raise SystemExit(f"{ENV} is not set: set it to the pack sources directory "
                         "(the one containing default/catalog.json); see docs/packs.md")
    root = Path(value)
    if not (root / "default" / "catalog.json").is_file():
        raise SystemExit(f"{ENV}={root} has no default/catalog.json: set it to the pack sources directory; "
                         "see docs/packs.md")
    return root


PACK_VERSIONS = Path(__file__).resolve().parent / "data" / "pack-versions.json"


def pack_version(pack_id: str) -> str:
    """The version of `pack_id` from tools/data/pack-versions.json (its `default` when unlisted).
    A pack's content changes only together with its entry there, so every generator, and every
    hand-edited manifest, carries the version recorded in one place."""
    table = json.loads(PACK_VERSIONS.read_text(encoding="utf-8"))
    return table["packs"].get(pack_id, table["default"])


def default_packs() -> Path:
    """The packs every app build bundles."""
    return pack_sources() / "default"


def extra_packs() -> Path:
    """Optional packs outside every default build."""
    extras = pack_sources() / "extras"
    if not extras.is_dir():
        raise SystemExit(f"{ENV}={extras.parent} has no extras/ directory; see docs/packs.md")
    return extras


def update_pack(pack_dir: Path, files: dict, **sections) -> None:
    """Write `files` ({relative path: bytes}) into `pack_dir` and update pack.json: the file list,
    plus any manifest sections passed as keyword arguments (e.g. dictionary={...}), and the
    version recorded for the pack in tools/data/pack-versions.json."""
    manifest_path = pack_dir / "pack.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    for path, data in files.items():
        target = pack_dir / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)
    listed = [entry["path"] for entry in manifest.get("files", [])]
    listed += [path for path in files if path not in listed]
    manifest["files"] = [
        {"path": path, "sha256": hashlib.sha256((pack_dir / path).read_bytes()).hexdigest(),
         "size": (pack_dir / path).stat().st_size}
        for path in listed
    ]
    manifest.update(sections)
    manifest["version"] = pack_version(manifest["id"])
    manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def combined(words: dict, tag: str, description: str, offensive=frozenset(), bigrams=None) -> tuple:
    """An AOSP combined word list for {word: count}, most frequent first, and the manifest's
    frequency_scale (natural-log units per f step; the largest count gets f=255). Optional
    `bigrams` ({word: {next word: count}}) are written under their first word, most frequent first."""
    scale = math.log(max(max(words.values()), 2)) / 255.0

    def f(count):
        return min(255, math.floor(math.log(max(count, 1)) / scale + 0.5))

    lines = [f"dictionary=main:{tag},locale={tag},description={description.replace(',', ' ')},version=1"]
    for word, count in sorted(words.items(), key=lambda item: (-item[1], item[0])):
        lines.append(f" word={word},f={f(count)}" + (",possibly_offensive=true" if word in offensive else ""))
        for following, pair in sorted((bigrams or {}).get(word, {}).items(), key=lambda item: (-item[1], item[0])):
            lines.append(f"  bigram={following},f={f(pair)}")
    return ("\n".join(lines) + "\n").encode("utf-8"), scale


def read_combined(text: str, scale: float) -> dict:
    """{word: count} from a combined list, with counts as the engine sees them."""
    words = {}
    for line in text.splitlines()[1:]:
        if line.startswith(" word="):
            attrs = dict(part.split("=", 1) for part in line.strip().split(","))
            words[attrs["word"]] = max(1, round(math.exp(int(attrs["f"]) * scale)))
    return words
