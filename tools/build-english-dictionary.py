#!/usr/bin/env python3
"""Build the English word list ($UNSIGNED_PACK_SOURCES/default/in.unsigned.dictionary.en).

    export UNSIGNED_PACK_SOURCES=/path/to/keyboard-pack-sources
    tools/build-english-dictionary.py --downloads ~/corpus-downloads

Inputs pinned in tools/data/corpora/sources.json (size + SHA-256 checked, downloaded into
--downloads when missing unless --offline):
- words: SCOWL 2020.12.07, English, US and UK word/contraction lists through size 60, lowercased,
  ASCII only, weighted by size tier (sizes reflect commonness tiers, not corpus counts);
- word pairs: Tatoeba's English sentences (CC BY 2.0 FR) minus the held-out part (tools/corpora.py),
  adjacent words with only spaces between them, both in the list; Tatoeba's stand-in names Tom and
  Mary are not counted. The PER_WORD most frequent followers per word, at most PAIRS in all. Pair
  counts are mapped onto the word-count range (log scale) so they fit the list's 0-255 frequencies;
- offensive words: single words of the LDNOOBW English list (CC BY 4.0) that are in the list, plus
  the few in data/en-offensive.txt that LDNOOBW lacks (fucker), get possibly_offensive=true
  (suggestions hide them when the user blocks offensive words).
"""

import argparse
import collections
import json
import math
import re
import sys
import tarfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import corpora  # noqa: E402
from packfiles import combined, default_packs, pinned, update_pack  # noqa: E402

LOCKFILE = Path(__file__).resolve().parent / "data" / "corpora" / "sources.json"
EXTRA_OFFENSIVE = Path(__file__).resolve().parent / "data" / "en-offensive.txt"
INPUT_LIST = re.compile(r"(?:english|american|british)(?:-words|-contractions)\.(\d+)")
WORD = re.compile(r"[a-z]+(?:'[a-z]+)*")
PER_WORD = 32
PAIRS = 60_000


def scowl_words(source: Path) -> dict:
    if (source / "VERSION").read_text().strip() != "2020.12.07":
        raise ValueError("SCOWL 2020.12.07 is required")
    words = {}
    for path in sorted((source / "final").iterdir()):
        match = INPUT_LIST.fullmatch(path.name)
        if not match or int(match[1]) > 60:
            continue
        weight = 61 - int(match[1])
        for word in path.read_text(encoding="latin-1").splitlines():
            word = word.lower()
            if WORD.fullmatch(word):
                words[word] = max(weight, words.get(word, 0))
    if not words:
        raise ValueError("SCOWL word lists are missing")
    return words


def sentence_pairs(sentences, vocabulary, skip=frozenset()):
    """Counts of adjacent word pairs (only spaces between them) where both words are listed."""
    counts = collections.Counter()
    gap = re.compile(r"[ \t]+")
    for sentence in sentences:
        previous, end = None, -1
        for match in corpora.ENGLISH_WORD.finditer(sentence):
            word = match.group().lower().replace("’", "'")
            joined = previous is not None and gap.fullmatch(sentence[end:match.start()] or "x") is not None
            if word in vocabulary and word not in skip:
                if joined:
                    counts[(previous, word)] += 1
                previous = word
            else:
                previous = None
            end = match.end()
    return counts


def fitted_pairs(pairs, top_count, per_word=PER_WORD, total=PAIRS, minimum=2):
    """{first: {second: count}} with counts mapped log-linearly onto 1..top_count (the order of
    followers is kept; the word list's frequencies stop at its most common word)."""
    by_first = collections.defaultdict(list)
    for (a, b), count in pairs.items():
        if count >= minimum:
            by_first[a].append((count, b))
    kept = []
    for a, followers in by_first.items():
        followers.sort(key=lambda cb: (-cb[0], cb[1]))
        kept += [(count, a, b) for count, b in followers[:per_word]]
    kept.sort(key=lambda t: (-t[0], t[1], t[2]))
    kept = kept[:total]
    if not kept:
        return {}
    largest = math.log(kept[0][0])
    out = collections.defaultdict(dict)
    for count, a, b in kept:
        out[a][b] = max(1, round(math.exp(math.log(count) / largest * math.log(top_count)))) if largest else 1
    return {a: dict(f) for a, f in out.items()}


def offensive_words(path: Path, words) -> set:
    entries = {line.strip().lower() for line in path.read_text(encoding="utf-8").splitlines()}
    return {w for w in entries if w and " " not in w and w in words}


def build(downloads: Path, output: Path, offline: bool) -> None:
    sources = json.loads(LOCKFILE.read_text(encoding="utf-8"))
    s = sources["scowl"]
    archive = pinned(s, s["url"], downloads / "scowl" / s["path"], offline, LOCKFILE)
    extracted = downloads / "scowl" / "scowl-2020.12.07"
    if not extracted.is_dir():
        with tarfile.open(archive) as tar:
            tar.extractall(downloads / "scowl", filter="data")
    words = scowl_words(extracted)
    t = sources["tatoeba"]["files"]["en"]
    tatoeba = pinned(t, t["url"], downloads / "tatoeba" / t["path"], offline, LOCKFILE)
    pairs = sentence_pairs(corpora.tatoeba_sentences(tatoeba), words, corpora.TATOEBA_PLACEHOLDERS["en"])
    bigrams = fitted_pairs(pairs, max(words.values()))
    o = sources["ldnoobw"]["files"]
    flagged = offensive_words(pinned(o["en"], o["en"]["url"], downloads / "ldnoobw" / o["en"]["path"], offline, LOCKFILE), words)
    extra = {line.strip() for line in EXTRA_OFFENSIVE.read_text(encoding="utf-8").splitlines() if line.strip() and not line.startswith("#")}
    if extra - words.keys():
        raise ValueError(f"offensive words not in the list: {sorted(extra - words.keys())}")
    flagged |= extra
    licence = pinned(o["LICENSE"], o["LICENSE"]["url"], downloads / "ldnoobw" / o["LICENSE"]["path"], offline, LOCKFILE)

    notice = (extracted / "Copyright").read_text(encoding="utf-8")
    text, scale = combined(words, "en", "English dictionary", flagged, bigrams=bigrams)
    manifest = json.loads((output / "pack.json").read_text(encoding="utf-8"))
    manifest["license"] = "LicenseRef-SCOWL-2020.12.07 AND LicenseRef-CC-BY-2.0-FR AND CC-BY-4.0"
    manifest["attribution"] = (
        "Words: derived from SCOWL 2020.12.07; English, US and UK word/contraction lists through size 60, "
        f"lowercased, ASCII-filtered and weighted by size. Source: {s['url']}\n"
        f"Word pairs: counted in Tatoeba English sentences ({t['url']}), Tatoeba contributors, CC BY 2.0 FR.\n"
        f"Offensive-word flags: LDNOOBW (commit {sources['ldnoobw']['commit']}), CC BY 4.0, see LICENSE-LDNOOBW.txt.\n\n"
        f"{notice}"
    )
    (output / "pack.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    counts = {"words": words, "bigrams": bigrams}
    update_pack(output, {"words.combined": text,
                         "frequency-counts.json": json.dumps(counts, ensure_ascii=False, sort_keys=True).encode("utf-8"),
                         "LICENSE-LDNOOBW.txt": licence.read_bytes()},
                dictionary={"frequency_scale": scale, "frequency_counts": "frequency-counts.json"})
    print(f"{len(words)} words, {sum(len(f) for f in bigrams.values())} pairs, {len(flagged)} offensive -> {output}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--downloads", type=Path, required=True, help="directory for the pinned inputs")
    parser.add_argument("--output", type=Path, help="pack directory (default: the in.unsigned.dictionary.en pack source)")
    parser.add_argument("--offline", action="store_true", help="never download; fail if an input is missing")
    args = parser.parse_args()
    build(args.downloads, args.output or default_packs() / "in.unsigned.dictionary.en", args.offline)
