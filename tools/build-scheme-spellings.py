#!/usr/bin/env python3
"""Write the loose spellings and optional signs of the Assamese, Bengali and Hindi schemes.

    export UNSIGNED_PACK_SOURCES=/path/to/keyboard-pack-sources
    tools/build-scheme-spellings.py as --downloads ~/scheme-downloads

updates $UNSIGNED_PACK_SOURCES/default/in.unsigned.transliteration.<tag>: scheme.json gets
`loose` and `optional_signs` (see docs/packs.md), the pack gets CLDR's licence as LICENSE-CLDR.txt
and pack.json its file hashes, licence and attribution. Every other part of the scheme is kept.

`loose` = for every output of the scheme (letters, vowels, signs, conjunct combinations), the
spelling CLDR's transliteration to Latin gives it (Bengali/Devanagari -> InterIndic -> Latin, a
pinned CLDR release, tools/data/schemes/sources.json) without diacritics (ś -> s, ā -> a), when
the scheme doesn't already accept it; plus the pronunciation spellings of
tools/data/schemes/spellings.json, minus its `exclude` list. `optional_signs` come from that
file too. Running it twice gives the same files.
"""

import argparse
import json
import re
import sys
import unicodedata
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from packfiles import default_packs, pinned, update_pack  # noqa: E402

DATA = Path(__file__).resolve().parent / "data" / "schemes"
SCRIPT = {"as": "Bengali", "bn": "Bengali", "hi": "Devanagari"}
NAME = {"as": "Assamese", "bn": "Bengali", "hi": "Hindi"}
CATEGORIES = ("consonants", "vowels", "vowel_marks", "special_char")
RULE = re.compile(r"^\s*([^#;]*?)\s*→\s*([^;]*?)\s*;")
VARIABLE = re.compile(r"^\s*\$(\w+)\s*=\s*([^;]*?)\s*;")
TOKEN = re.compile(r"\$\w+|\\u[0-9A-Fa-f]{4}|.")
# InterIndic code points (CLDR InterIndic-Latin variables $ka and $virama).
KA, VIRAMA = "\ue015", "\ue04d"


def unescape(text):
    return re.sub(r"\\u([0-9A-Fa-f]{4})", lambda m: chr(int(m.group(1), 16)), text)


def rules_of(xml):
    """The plain rules of a CLDR transform (no context, no sets) as (left tokens, right)."""
    body = xml.split("<tRule>", 1)[1].split("</tRule>", 1)[0]
    variables, rules = {}, []
    for line in body.splitlines():
        if m := VARIABLE.match(line):
            variables[m.group(1)] = unescape(m.group(2))
            continue
        m = RULE.match(line)
        if not m or any(c in m.group(1) for c in "{}[]←↔"):
            continue
        left = "".join(variables.get(t[1:], t) if t.startswith("$") else unescape(t)
                       for t in TOKEN.findall(m.group(1).replace(" ", "")))
        rules.append((left, unescape(m.group(2)).replace("''", "")))
    return rules


class Cldr:
    """Native text -> CLDR Latin through InterIndic, longest plain rule first."""

    def __init__(self, to_inter, to_latin):
        self.to_inter = dict((left, right) for left, right in to_inter if len(left) == 1)
        self.latin = dict(to_latin)

    def latin_of(self, native, bare=False):
        """`bare`: the consonant without its inherent vowel (a virama added at the end)."""
        inter = "".join(self.to_inter.get(c, "?") for c in unicodedata.normalize("NFC", native))
        if "?" in inter:
            return None
        if bare:
            inter += VIRAMA
        out, i = "", 0
        while i < len(inter):
            for j in range(len(inter), i, -1):
                if inter[i:j] in self.latin:
                    out += self.latin[inter[i:j]]
                    i = j
                    break
            else:
                return None
        return out


def ascii_form(latin):
    """ś -> s, ā -> a, m̐ -> m; None unless the result is plain lower-case letters."""
    if latin is None:
        return None
    text = "".join(c for c in unicodedata.normalize("NFD", latin) if not unicodedata.combining(c)).lower()
    return text if re.fullmatch(r"[a-z]+", text) else None


def collapse(text):
    return re.sub(r"(.)\1+", r"\1", text)


def accepted(spellings):
    """What the candidate model already reads for these spellings (as typed, lower-cased, collapsed)."""
    return {form for s in spellings for form in (s, s.lower(), collapse(s.lower()))}


def cldr_spellings(scheme, cldr):
    """{output: [CLDR spelling the scheme doesn't accept yet]}."""
    out = {}
    combos = {}
    for roman, output in scheme["exceptions"]["special_combinations"].items():
        combos.setdefault(output, []).append(roman)
    targets = [(output, spellings, category) for category in CATEGORIES for output, spellings in scheme[category].items()]
    targets += [(output, romans, "consonants") for output, romans in combos.items()
                if not any(output in scheme[c] for c in CATEGORIES)]
    for output, spellings, category in targets:
        if output == "":
            # The inherent vowel: InterIndic ka spelled with it, minus ka spelled bare.
            with_vowel = ascii_form(cldr.latin.get(KA))
            bare = ascii_form(cldr.latin.get(KA + VIRAMA))
            form = with_vowel[len(bare):] if with_vowel and bare and with_vowel.startswith(bare) else None
        else:
            form = ascii_form(cldr.latin_of(output, bare=(category == "consonants")))
        if form and form not in accepted(spellings):
            out.setdefault(output, []).append(form)
    return out


def build(tag, scheme, cldr, extra):
    loose = cldr_spellings(scheme, cldr)
    for output, entry in extra["loose"].items():
        for spelling in entry["spellings"]:
            if spelling not in loose.setdefault(output, []):
                loose[output].append(spelling)
    for output, entry in extra["exclude"].items():
        loose[output] = [s for s in loose.get(output, []) if s not in entry["spellings"]]
    own = {output: spellings for category in CATEGORIES for output, spellings in scheme[category].items()}
    loose = {output: sorted(s for s in spellings if s not in accepted(own.get(output, [])))
             for output, spellings in loose.items()}
    scheme = {k: v for k, v in scheme.items() if k not in ("loose", "optional_signs")}
    scheme["loose"] = {output: spellings for output, spellings in sorted(loose.items()) if spellings}
    scheme["optional_signs"] = sorted(extra["optional_signs"])
    return scheme


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("tag", choices=sorted(SCRIPT))
    parser.add_argument("--downloads", type=Path, required=True, help="directory for the pinned inputs")
    parser.add_argument("--pack-dir", type=Path)
    parser.add_argument("--offline", action="store_true", help="never download; fail if an input is missing")
    args = parser.parse_args()

    lockfile = DATA / "sources.json"
    cldr_entry = json.loads(lockfile.read_text(encoding="utf-8"))["cldr"]
    files = {}
    for name in ("LICENSE", "InterIndic-Latin.xml", f"{SCRIPT[args.tag]}-InterIndic.xml"):
        entry = cldr_entry["files"][name]
        files[name] = pinned(entry, entry["url"], args.downloads / "cldr" / name, args.offline, lockfile)
    cldr = Cldr(rules_of(files[f"{SCRIPT[args.tag]}-InterIndic.xml"].read_text(encoding="utf-8")),
                rules_of(files["InterIndic-Latin.xml"].read_text(encoding="utf-8")))
    extra = json.loads((DATA / "spellings.json").read_text(encoding="utf-8"))[args.tag]

    pack_dir = args.pack_dir or default_packs() / f"in.unsigned.transliteration.{args.tag}"
    scheme = json.loads((pack_dir / "scheme.json").read_text(encoding="utf-8"))
    scheme = build(args.tag, scheme, cldr, extra)
    update_pack(pack_dir, {
        "scheme.json": (json.dumps(scheme, ensure_ascii=False, indent=2) + "\n").encode("utf-8"),
        "LICENSE-CLDR.txt": files["LICENSE"].read_bytes(),
    }, license="MIT AND Unicode-3.0",
        attribution=(f"Unsigned Labs. Loose spellings partly derived from Unicode CLDR {cldr_entry['release']} "
                     f"transliteration data ({SCRIPT[args.tag]}-InterIndic, InterIndic-Latin), "
                     "Copyright © Unicode, Inc., Unicode License v3: LICENSE-CLDR.txt."))
    count = sum(len(v) for v in scheme["loose"].values())
    print(f"{args.tag}: {count} loose spellings for {len(scheme['loose'])} outputs, optional signs {scheme['optional_signs']}",
          file=sys.stderr)


if __name__ == "__main__":
    main()
