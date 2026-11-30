"""Helpers for the data tools: write payload files into a pack directory and keep pack.json's file
list (size, SHA-256) in step, and write AOSP combined word lists.

`packtool hash <pack-dir>` does the same file-list update; this copy lets the Python tools run
without a Rust toolchain.
"""

import hashlib
import json
import math
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
PACKS = REPO / "packs"


def update_pack(pack_dir: Path, files: dict, **sections) -> None:
    """Write `files` ({relative path: bytes}) into `pack_dir` and update pack.json: the file list,
    plus any manifest sections passed as keyword arguments (e.g. dictionary={...})."""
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
    manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def combined(words: dict, tag: str, description: str, offensive=frozenset()) -> tuple:
    """An AOSP combined word list for {word: count}, most frequent first, and the manifest's
    frequency_scale (natural-log units per f step; the largest count gets f=255)."""
    scale = math.log(max(max(words.values()), 2)) / 255.0
    lines = [f"dictionary=main:{tag},locale={tag},description={description.replace(',', ' ')},version=1"]
    for word, count in sorted(words.items(), key=lambda item: (-item[1], item[0])):
        f = min(255, math.floor(math.log(max(count, 1)) / scale + 0.5))
        lines.append(f" word={word},f={f}" + (",possibly_offensive=true" if word in offensive else ""))
    return ("\n".join(lines) + "\n").encode("utf-8"), scale


def read_combined(text: str, scale: float) -> dict:
    """{word: count} from a combined list, with counts as the engine sees them."""
    words = {}
    for line in text.splitlines()[1:]:
        if line.startswith(" word="):
            attrs = dict(part.split("=", 1) for part in line.strip().split(","))
            words[attrs["word"]] = max(1, round(math.exp(int(attrs["f"]) * scale)))
    return words
