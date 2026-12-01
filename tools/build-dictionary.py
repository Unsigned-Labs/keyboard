#!/usr/bin/env python3
"""Build a dictionary pack's word list from a Wikipedia dump.

    curl -LO https://dumps.wikimedia.org/aswiki/latest/aswiki-latest-pages-articles.xml.bz2
    tools/build-dictionary.py as aswiki-latest-pages-articles.xml.bz2

writes $UNSIGNED_PACK_SOURCES/default/in.unsigned.dictionary.as/words.combined (AOSP combined word list) and updates the
pack's pack.json (file hash, frequency_scale). Pass --pack-dir to write elsewhere.

Counts every run of script letters in the dump, normalises to NFC (the form the transliteration packs
produce, e.g. য় as য + ়), drops fragments left by wiki markup and keeps the most frequent words.
"""

import argparse
import bz2
import collections
import json
import re
import sys
import unicodedata
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from packfiles import combined, default_packs, update_pack  # noqa: E402

LANGUAGES = {
    "as": {
        "name": "Assamese", "native_name": "অসমীয়া", "script": "Beng", "range": "\u0980-\u09FF",
        "vowels": "অআইঈউঊঋএঐওঔ", "marks": "\u09bc\u09be-\u09cd\u09d7\u0981-\u0983",
        # Bangla র and ব-as-wa never appear in Assamese spelling.
        "reject": "\u09b0", "size": 40000,
    },
    "bn": {
        "name": "Bangla", "native_name": "বাংলা", "script": "Beng", "range": "\u0980-\u09FF",
        "vowels": "অআইঈউঊঋএঐওঔ", "marks": "\u09bc\u09be-\u09cd\u09d7\u0981-\u0983",
        "reject": "\u09f0\u09f1", "size": 50000,
    },
    "hi": {
        "name": "Hindi", "native_name": "हिन्दी", "script": "Deva", "range": "\u0900-\u097F",
        "vowels": "अआइईउऊऋएऐओऔ", "marks": "\u093c\u093e-\u094d\u0900-\u0903",
        "reject": "", "size": 50000,
    },
}

MIN_COUNT = 5
APOSTROPHES = "'’ʼ"
ASSAMESE_MARKER_TRANSLATION = str.maketrans({c: "'" for c in APOSTROPHES})


def tokenizer(tag):
    """(regex of raw word tokens, function turning a raw token into a dictionary word or None)."""
    lang = LANGUAGES[tag]
    run = f"[{lang['range']}\u200c\u200d]+"
    token = re.compile(run)
    if tag == "as":
        script = [chr(c) for c in range(0x0980, 0x0A00)]
        letters = "".join(c for c in script if unicodedata.category(c).startswith("L"))
        marks = "".join(c for c in script if unicodedata.category(c).startswith("M"))
        inner_marker = f"(?<=[{letters}{marks}])[{APOSTROPHES}](?=[{letters}])"
        token = re.compile(f"{run}(?:{inner_marker}{run})*")
    starts_with_mark = re.compile(f"^[{lang['marks']}]")
    # A nukta belongs right after a consonant; after a vowel sign it's a typo in the source.
    misplaced_nukta = re.compile("[\u09be-\u09cc\u093e-\u094c][\u09bc\u093c]")

    def word_of(raw):
        word = unicodedata.normalize("NFC", raw.replace("\u200c", "").replace("\u200d", ""))
        if any(c in APOSTROPHES for c in word):
            if tag != "as" or not token.fullmatch(word):
                return None
            word = word.translate(ASSAMESE_MARKER_TRANSLATION)
        if not word or starts_with_mark.match(word):
            return None
        if len(word) == 1 and word not in lang["vowels"]:
            return None
        if word.endswith(("\u09cd", "\u094d")):
            return None
        if misplaced_nukta.search(word):
            return None
        if any(c in lang["reject"] for c in word):
            return None
        if any(c != "'" and unicodedata.category(c)[0] in "NP" for c in word):
            return None
        return word

    return token, word_of


def count_words(tag, dump):
    """{word: count} for the most frequent words of `tag` in a dump (.bz2) or cached counts (.json)."""
    lang = LANGUAGES[tag]
    token, word_of = tokenizer(tag)

    counts = collections.Counter()
    if dump.endswith(".json"):
        # Raw counts saved earlier as [[token, count], ...], to skip re-reading a big dump.
        counts.update(dict(json.load(open(dump, encoding="utf-8"))))
    else:
        with bz2.open(dump, "rt", encoding="utf-8", errors="ignore") as f:
            for line in f:
                counts.update(token.findall(line))

    words = collections.Counter()
    for raw, count in counts.items():
        word = word_of(raw)
        if word is not None:
            words[word] += count

    return dict((w, c) for w, c in words.most_common(lang["size"]) if c >= MIN_COUNT)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("tag", choices=sorted(LANGUAGES))
    parser.add_argument("dump")
    parser.add_argument("--pack-dir", type=Path)
    args = parser.parse_args()
    words = count_words(args.tag, args.dump)
    lang = LANGUAGES[args.tag]
    text, scale = combined(words, args.tag, f"{lang['name']} dictionary")
    options = {"frequency_scale": scale, "frequency_counts": "frequency-counts.json"}
    if args.tag == "as":
        options["word_apostrophe"] = "canonical"
    update_pack(args.pack_dir or default_packs() / f"in.unsigned.dictionary.{args.tag}", {"words.combined": text, "frequency-counts.json": json.dumps({"words": words}, ensure_ascii=False, sort_keys=True).encode("utf-8")},
                dictionary=options)
    print(f"{args.tag}: {len(words)} words", file=sys.stderr)


if __name__ == "__main__":
    main()
