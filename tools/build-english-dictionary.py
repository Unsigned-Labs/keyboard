#!/usr/bin/env python3
"""Build the English word list ($UNSIGNED_PACK_SOURCES/default/in.unsigned.dictionary.en/words.combined) from an extracted
SCOWL 2020.12.07 release. Words in data/en-offensive.txt get possibly_offensive=true."""

import argparse
import json
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from packfiles import combined, default_packs, update_pack  # noqa: E402

OFFENSIVE = Path(__file__).resolve().parent / "data/en-offensive.txt"
SOURCE = "https://deb.debian.org/debian/pool/main/s/scowl/scowl_2020.12.07.orig.tar.gz"
INPUT_LIST = re.compile(r"(?:english|american|british)(?:-words|-contractions)\.(\d+)")
WORD = re.compile(r"[a-z]+(?:'[a-z]+)*")


def build(source: Path, output: Path) -> None:
    if (source / "VERSION").read_text().strip() != "2020.12.07":
        raise ValueError("SCOWL 2020.12.07 is required")
    words = {}
    for path in sorted((source / "final").iterdir()):
        match = INPUT_LIST.fullmatch(path.name)
        if not match or int(match[1]) > 60:
            continue
        weight = 61 - int(match[1])  # Sizes reflect commonness tiers, not corpus counts.
        for word in path.read_text(encoding="latin-1").splitlines():
            word = word.lower()
            if WORD.fullmatch(word):
                words[word] = max(weight, words.get(word, 0))
    if not words:
        raise ValueError("SCOWL word lists are missing")
    notice = (source / "Copyright").read_text(encoding="utf-8")
    offensive = {w for w in OFFENSIVE.read_text(encoding="utf-8").split() if not w.startswith("#")}
    missing = offensive - words.keys()
    if missing:
        raise ValueError(f"offensive words not in the list: {sorted(missing)}")
    text, scale = combined(words, "en", "English dictionary", offensive)
    manifest = json.loads((output / "pack.json").read_text(encoding="utf-8"))
    manifest["attribution"] = (
        "Derived from SCOWL 2020.12.07; English, US and UK word/contraction lists through "
        f"size 60, lowercased, ASCII-filtered and weighted by size. Source: {SOURCE}\n\n{notice}"
    )
    (output / "pack.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    update_pack(output, {"words.combined": text, "frequency-counts.json": json.dumps({"words": words}, ensure_ascii=False, sort_keys=True).encode("utf-8")},
                dictionary={"frequency_scale": scale, "frequency_counts": "frequency-counts.json"})
    print(f"{len(words)} entries -> {output}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("extracted_scowl", type=Path)
    parser.add_argument("--output", type=Path, help="pack directory (default: the in.unsigned.dictionary.en pack source)")
    args = parser.parse_args()
    build(args.extracted_scowl, args.output or default_packs() / "in.unsigned.dictionary.en")
