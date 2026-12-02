#!/usr/bin/env python3
"""Build the emoji catalogue and keyword lists the core embeds (core/data/emoji/).

    curl -LO https://unicode.org/Public/emoji/latest/emoji-test.txt
    # CLDR JSON (github.com/unicode-org/cldr-json), per language:
    #   cldr-annotations-full/annotations/<lang>/annotations.json
    #   cldr-annotations-derived-full/annotationsDerived/<lang>/annotations.json
    tools/build-emoji-data.py emoji-test.txt <cldr-json dir> core/data/emoji

The catalogue keeps fully-qualified emoji in Unicode's order, grouped as in emoji-test.txt, without
the Component group. A base emoji lists its five single-skin-tone variants when Unicode has all five
(sequences that mix tones are left out). Keyword files keep, for each base emoji, the CLDR short name
and keywords (NFC); derived annotations fill in sequences such as flags and keycaps.
Both sources are under the Unicode License v3 (docs/third-party-notices.md).
"""

import json
import pathlib
import re
import sys
import unicodedata

LANGUAGES = ["en", "as", "bn", "hi"]
TONES = [chr(c) for c in range(0x1F3FB, 0x1F400)]
GROUPS = {
    "Smileys & Emotion": "smileys",
    "People & Body": "people",
    "Animals & Nature": "nature",
    "Food & Drink": "food",
    "Travel & Places": "travel",
    "Activities": "activities",
    "Objects": "objects",
    "Symbols": "symbols",
    "Flags": "flags",
}


def key(emoji):
    return emoji.replace("\ufe0f", "")


def catalogue(test_file):
    groups, version = [], None
    group = None
    bases, variants = {}, {}
    for line in test_file.read_text(encoding="utf-8").splitlines():
        if line.startswith("# Version:"):
            version = line.split(":", 1)[1].strip()
        m = re.match(r"# group: (.+)", line)
        if m:
            name = m.group(1).strip()
            group = GROUPS.get(name)
            if group is None and name != "Component":
                raise SystemExit(f"unknown emoji group {name!r}")
            if group:
                groups.append((group, []))
            continue
        if not line or line.startswith("#") or group is None:
            continue
        points, rest = line.split(";", 1)
        if rest.split("#", 1)[0].strip() != "fully-qualified":
            continue
        emoji = "".join(chr(int(p, 16)) for p in points.split())
        tones = [c for c in emoji if c in TONES]
        if not tones:
            bases[key(emoji)] = emoji
            groups[-1][1].append(emoji)
        elif len(set(tones)) == 1:
            base = key("".join(c for c in emoji if c not in TONES))
            variants.setdefault(base, {})[tones[0]] = emoji
    toned = {}
    for base, found in variants.items():
        if base in bases and len(found) == len(TONES):
            toned[bases[base]] = [found[t] for t in TONES]
    return version, groups, toned


def annotations(cldr, lang, wanted):
    names = {}
    sources = [
        cldr / f"cldr-annotations-full/annotations/{lang}/annotations.json",
        cldr / f"cldr-annotations-derived-full/annotationsDerived/{lang}/annotations.json",
    ]
    for derived, path in enumerate(sources):
        data = json.loads(path.read_text(encoding="utf-8"))
        root = data["annotationsDerived" if derived else "annotations"]["annotations"]
        for emoji, entry in root.items():
            base = wanted.get(key(emoji))
            if base is None or base in names:
                continue
            tts = entry.get("tts", [""])[0].strip()
            words = [w.strip() for w in entry.get("default", []) if w.strip()]
            if not tts:
                continue
            if ": " in tts and derived:
                # Derived names such as "flag: India" carry the distinguishing word after the colon.
                words.append(tts.split(": ", 1)[1])
            names[base] = (tts, list(dict.fromkeys(w for w in words if w != tts)))
    return names


def clean(text):
    text = unicodedata.normalize("NFC", text)
    if any(c in text for c in "\t\n|"):
        raise SystemExit(f"separator inside annotation {text!r}")
    return text


def main():
    test_file, cldr, out = map(pathlib.Path, sys.argv[1:4])
    version, groups, toned = catalogue(test_file)
    out.mkdir(parents=True, exist_ok=True)
    lines = [f"# Unicode emoji-test.txt {version}; see docs/third-party-notices.md"]
    wanted = {}
    for group, emoji in groups:
        lines.append("=" + group)
        for e in emoji:
            wanted[key(e)] = e
            lines.append("\t".join([e] + toned.get(e, [])))
    (out / "emoji.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")
    cldr_version = json.loads((cldr / "cldr-core/package.json").read_text())["version"] \
        if (cldr / "cldr-core/package.json").exists() else "49.0.0"
    for lang in LANGUAGES:
        names = annotations(cldr, lang, wanted)
        rows = [f"# CLDR {cldr_version} annotations ({lang}); see docs/third-party-notices.md"]
        for group, emoji in groups:
            for e in emoji:
                if e in names:
                    tts, words = names[e]
                    rows.append("\t".join([e, clean(tts)] + (["|".join(map(clean, words))] if words else [])))
        (out / f"keywords-{lang}.txt").write_text("\n".join(rows) + "\n", encoding="utf-8")
        print(lang, len(rows) - 1, "of", len(wanted))


if __name__ == "__main__":
    main()
