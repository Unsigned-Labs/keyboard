#!/usr/bin/env python3
"""Build the optional Wikipedia word list of Assamese, Bengali or Hindi: a share-alike pack that
extends the bundled list.

    export UNSIGNED_PACK_SOURCES=/path/to/keyboard-pack-sources
    tools/build-dictionary.py hi --downloads ~/corpus-downloads

writes $UNSIGNED_PACK_SOURCES/extras/in.unsigned.dictionary.<tag>.wikipedia: words.combined (AOSP
combined word list with word pairs), frequency-counts.json and pack.json, with
`dictionary.extends: in.unsigned.dictionary.<tag>`. Wikipedia text is CC BY-SA 4.0, so these
counts are never bundled; installed (from the registry) they add Wikipedia's vocabulary and word
pairs to the bundled list (docs/packs.md, "Word lists that extend another list"). Pass --pack-dir
to write elsewhere.

Input: the Wikipedia dump pinned in tools/data/corpora/sources.json (size + SHA-256 checked,
downloaded into --downloads when missing unless --offline). Counts every run of script letters,
normalises to NFC (the form the transliteration packs produce, e.g. য় as য + ়), drops fragments
left by wiki markup and keeps the most frequent words; pairs are adjacent words with only spaces
between them. Raw token and pair counts are cached in <downloads>/cache. The bundled lists
(tools/build-corpus-dictionary.py) split words the same way.
"""

import argparse
import bz2
import collections
import hashlib
import json
import re
import sys
import unicodedata
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import romanized  # noqa: E402
from packfiles import combined, extra_packs, pack_version, pinned, update_pack  # noqa: E402

LOCKFILE = Path(__file__).resolve().parent / "data" / "corpora" / "sources.json"

LANGUAGES = {
    "as": {
        "name": "Assamese", "native_name": "অসমীয়া", "script": "Beng", "range": "\u0980-\u09FF",
        "vowels": "অআইঈউঊঋএঐওঔ", "marks": "\u09bc\u09be-\u09cd\u09d7\u0981-\u0983",
        # Bengali র and ব-as-wa never appear in Assamese spelling.
        "reject": "\u09b0", "size": 40000,
    },
    "bn": {
        "name": "Bengali", "native_name": "বাংলা", "script": "Beng", "range": "\u0980-\u09FF",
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
    if str(dump).endswith(".json"):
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
    parser.add_argument("--downloads", type=Path, required=True, help="directory for the pinned inputs")
    parser.add_argument("--pack-dir", type=Path)
    parser.add_argument("--offline", action="store_true", help="never download; fail if an input is missing")
    parser.add_argument("--sources", type=Path, default=LOCKFILE, help="lockfile of the pinned inputs")
    args = parser.parse_args()

    entry = json.loads(args.sources.read_text(encoding="utf-8"))["wikipedia"]["files"][args.tag]
    dump = pinned(entry, entry["url"], args.downloads / "wikipedia" / entry["path"], args.offline, args.sources)
    cache = args.downloads / "cache"
    # Raw token counts ([[token, count], ...]) of this dump, when an earlier run saved them.
    tokens = cache / f"wikipedia-tokens-{args.tag}-{entry['sha256'][:12]}.json"
    words = count_words(args.tag, tokens if tokens.exists() else dump)
    vocabulary = hashlib.sha256("\n".join(sorted(words)).encode()).hexdigest()
    pairs_path = cache / f"pairs-{args.tag}-{entry['sha256'][:12]}-{vocabulary[:12]}.json"
    if pairs_path.exists():
        pairs = {(a, b): n for a, b, n in json.loads(pairs_path.read_text(encoding="utf-8"))}
    else:
        token, word_of = tokenizer(args.tag)
        pairs = romanized.count_pairs(romanized.dump_lines(dump), token, word_of, set(words))
        cache.mkdir(parents=True, exist_ok=True)
        pairs_path.write_text(json.dumps(sorted([a, b, n] for (a, b), n in pairs.items()), ensure_ascii=False), encoding="utf-8")
    bigrams = romanized.project_pairs({p: n for p, n in pairs.items() if n >= 2}, {w: w for w in words})

    lang = LANGUAGES[args.tag]
    base = f"in.unsigned.dictionary.{args.tag}"
    pack_dir = args.pack_dir or extra_packs() / f"{base}.wikipedia"
    pack_dir.mkdir(parents=True, exist_ok=True)
    manifest_path = pack_dir / "pack.json"
    old = json.loads(manifest_path.read_text(encoding="utf-8")) if manifest_path.exists() else {}
    manifest_path.write_text(json.dumps({
        "format_version": 2, "id": f"{base}.wikipedia", "kind": "dictionary",
        "version": pack_version(f"{base}.wikipedia"),
        "name": f"{lang['name']} dictionary (Wikipedia)",
        "description": f"Adds words from {lang['name']} Wikipedia to word suggestions.",
        "language": args.tag, "script": lang["script"],
        "license": "CC-BY-SA-4.0",
        "attribution": (f"Word and word-pair counts from {lang['name']} Wikipedia ({entry['url']}), Wikipedia "
                        "contributors, CC BY-SA 4.0. Adds to the bundled list."),
        "engine": {"abi": 1}, "requires": [{"id": base, "version": "^1.0.0"}], "files": old.get("files", []),
    }, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    text, scale = combined(words, args.tag, f"{lang['name']} dictionary (Wikipedia)", bigrams=bigrams)
    options = {"frequency_scale": scale, "frequency_counts": "frequency-counts.json", "extends": base}
    if args.tag == "as":
        options["word_apostrophe"] = "canonical"
    counts = json.dumps({"words": words, "bigrams": bigrams}, ensure_ascii=False, sort_keys=True).encode("utf-8")
    update_pack(pack_dir, {"words.combined": text, "frequency-counts.json": counts}, dictionary=options)
    print(f"{args.tag}: {len(words)} words, {sum(len(f) for f in bigrams.values())} pairs -> {pack_dir}", file=sys.stderr)


if __name__ == "__main__":
    main()
