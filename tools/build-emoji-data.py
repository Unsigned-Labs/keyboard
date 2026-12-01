#!/usr/bin/env python3
"""Refresh the emoji packs from Unicode and CLDR, keeping their upstream formats.

    curl -LO https://unicode.org/Public/emoji/latest/emoji-test.txt
    # CLDR JSON (github.com/unicode-org/cldr-json), per language:
    #   cldr-annotations-full/annotations/<lang>/annotations.json
    #   cldr-annotations-derived-full/annotationsDerived/<lang>/annotations.json
    tools/build-emoji-data.py emoji-test.txt <cldr-json dir>

- $UNSIGNED_PACK_SOURCES/default/in.unsigned.emoji/emoji-test.txt: emoji-test.txt trimmed to its header, group and subgroup
  lines and fully-qualified sequences (no Component group). Same format, so the engine reads it
  like the full file.
- $UNSIGNED_PACK_SOURCES/default/in.unsigned.emoji.annotations.<lang>/: CLDR annotations.json and annotationsDerived.json
  trimmed to entries for emoji in that list (fields `default` and `tts`); derived entries only
  where annotations.json has no name.

Both sources are under the Unicode License v3 (LICENSE in each pack, docs/third-party-notices.md).
"""

import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from packfiles import default_packs, update_pack  # noqa: E402

LANGUAGES = ["en", "as", "bn", "hi"]
TONES = {chr(c) for c in range(0x1F3FB, 0x1F400)}


def key(emoji):
    return emoji.replace("\ufe0f", "")


def trim_test_file(lines):
    """The kept lines and {key: emoji} for every base (untoned) emoji."""
    kept, group, wanted = [], None, {}
    for line in lines:
        if line.startswith("# group:"):
            group = line.split(":", 1)[1].strip()
            if group != "Component":
                kept.append(line)
            continue
        if group is None:
            if line.startswith("#"):
                kept.append(line)
            continue
        if group == "Component":
            continue
        if line.startswith("# subgroup:"):
            kept.append(line)
            continue
        if not line or line.startswith("#"):
            continue
        points, rest = line.split(";", 1)
        if rest.split("#", 1)[0].strip() != "fully-qualified":
            continue
        kept.append(line)
        emoji = "".join(chr(int(p, 16)) for p in points.split())
        if not any(c in TONES for c in emoji):
            wanted[key(emoji)] = emoji
    kept.append("#EOF")
    return kept, wanted


def trim_annotations(base, derived, wanted):
    named, out_base, out_derived = set(), {}, {}
    for emoji, entry in base["annotations"]["annotations"].items():
        if key(emoji) in wanted:
            out_base[emoji] = {k: entry[k] for k in ("default", "tts") if k in entry}
            if entry.get("tts", [""])[0].strip():
                named.add(key(emoji))
    for emoji, entry in derived["annotationsDerived"]["annotations"].items():
        if key(emoji) in wanted and key(emoji) not in named:
            out_derived[emoji] = {k: entry[k] for k in ("default", "tts") if k in entry}
    return (
        {"annotations": {"identity": base["annotations"]["identity"], "annotations": out_base}},
        {"annotationsDerived": {"identity": derived["annotationsDerived"]["identity"], "annotations": out_derived}},
    )


def compact(obj):
    return (json.dumps(obj, ensure_ascii=False, separators=(",", ":")) + "\n").encode("utf-8")


def main():
    test_file, cldr = Path(sys.argv[1]), Path(sys.argv[2])
    kept, wanted = trim_test_file(test_file.read_text(encoding="utf-8").splitlines())
    update_pack(default_packs() / "in.unsigned.emoji", {"emoji-test.txt": ("\n".join(kept) + "\n").encode("utf-8")})
    for lang in LANGUAGES:
        base = json.loads((cldr / f"cldr-annotations-full/annotations/{lang}/annotations.json").read_text(encoding="utf-8"))
        derived = json.loads(
            (cldr / f"cldr-annotations-derived-full/annotationsDerived/{lang}/annotations.json").read_text(encoding="utf-8")
        )
        trimmed, trimmed_derived = trim_annotations(base, derived, wanted)
        update_pack(default_packs() / f"in.unsigned.emoji.annotations.{lang}",
                    {"annotations.json": compact(trimmed), "annotationsDerived.json": compact(trimmed_derived)})
        print(lang, len(trimmed["annotations"]["annotations"]), "+", len(trimmed_derived["annotationsDerived"]["annotations"]))


if __name__ == "__main__":
    main()
