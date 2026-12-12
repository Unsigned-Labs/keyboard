#!/usr/bin/env python3
"""Build the bundled Assamese, Bengali or Hindi word list (words and word pairs) from licensed text.

    export UNSIGNED_PACK_SOURCES=/path/to/keyboard-pack-sources
    tools/build-corpus-dictionary.py hi --downloads ~/corpus-downloads   # needs: pip install pyarrow

writes $UNSIGNED_PACK_SOURCES/default/in.unsigned.dictionary.<tag>: words.combined (AOSP combined
list with word pairs), frequency-counts.json (exact counts), PROVENANCE.md and pack.json. Pass
--pack-dir to write elsewhere.

Inputs (tools/data/corpora/sources.json, size + SHA-256 checked, downloaded into --downloads when
missing unless --offline): AI4Bharat Sangraha's verified web documents (CC BY 4.0) and Tatoeba's
sentences (CC BY 2.0 FR), minus the held-out part tools/eval-language-data.py measures on (see
tools/corpora.py). Words are split and cleaned as tools/build-dictionary.py does for Wikipedia.

- Words: the SIZE most frequent with at least MIN_COUNT uses. Tatoeba's everyday sentences
  count as WORD_SHARE of all uses (news text has few `I`/`you` words; Tatoeba is small).
- Pairs: adjacent words with only spaces between them, both in the list; Tatoeba's pairs count as
  PAIR_SHARE of all pairs, so conversational pairs (আমি তোমাকে) are not drowned by news pairs;
  the PER_WORD most frequent followers of each word, at most PAIRS in all.
Each distinct line counts once (corpora.distinct_lines: repeated lines are site boilerplate), and
Tatoeba's stand-in names (Tom, Mary and their case forms, corpora.TATOEBA_PLACEHOLDERS) are not
counted and break pairs. Raw counts are cached in <downloads>/cache. Output is byte-identical
between runs.
"""

import argparse
import collections
import hashlib
import importlib.util
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import corpora  # noqa: E402
import romanized  # noqa: E402
from packfiles import combined, default_packs, pinned, update_pack  # noqa: E402

DATA = Path(__file__).resolve().parent / "data" / "corpora"
LANGUAGES = {"as": ("Assamese", 40_000), "bn": ("Bengali", 50_000), "hi": ("Hindi", 50_000)}
MIN_COUNT = 5
WORD_SHARE = 0.05
PAIR_SHARE = 0.25
PER_WORD = 32
PAIRS = 60_000
VERSION = 2


def build_dictionary_module():
    spec = importlib.util.spec_from_file_location("build_dictionary", Path(__file__).with_name("build-dictionary.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def weighted(main, extra, share):
    """`main` + `extra` with `extra` scaled to `share` of the total (as floats)."""
    total_main, total_extra = sum(main.values()), sum(extra.values())
    factor = share / (1 - share) * total_main / total_extra if total_main and total_extra else 0.0
    out = collections.Counter({k: float(v) for k, v in main.items()})
    for k, v in extra.items():
        out[k] += v * factor
    return out


def top_pairs(pairs, per_word=PER_WORD, total=PAIRS):
    """{first: {second: count}}: the most frequent followers per word, at most `total`."""
    by_first = collections.defaultdict(list)
    for (a, b), count in pairs.items():
        by_first[a].append((count, b))
    kept = []
    for a, followers in by_first.items():
        followers.sort(key=lambda cb: (-cb[0], cb[1]))
        kept += [(count, a, b) for count, b in followers[:per_word]]
    kept.sort(key=lambda t: (-t[0], t[1], t[2]))
    out = collections.defaultdict(dict)
    for count, a, b in kept[:total]:
        out[a][b] = count
    return {a: dict(f) for a, f in out.items()}


def cached(path, compute):
    if path.exists():
        return json.loads(path.read_text(encoding="utf-8"))
    value = compute()
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, ensure_ascii=False), encoding="utf-8")
    return value


def raw_counts(tag, sangraha, tatoeba, cache, key):
    """Word and pair counts in the training text of each source (cached by input hashes)."""
    token, word_of = build_dictionary_module().tokenizer(tag)
    names = corpora.TATOEBA_PLACEHOLDERS.get(tag, set())

    def no_names(source, word):
        word = word_of(word)
        return None if source == "tatoeba" and word in names else word

    def words_in(source, lines):
        counts = collections.Counter()
        for line in lines:
            counts.update(token.findall(line))
        cleaned = collections.Counter()
        for raw, count in counts.items():
            word = no_names(source, raw)
            if word is not None:
                cleaned[word] += count
        return dict(cleaned)

    def lines(source):
        texts = corpora.sangraha_documents(sangraha) if source == "sangraha" else corpora.tatoeba_sentences(tatoeba)
        return corpora.distinct_lines(texts)

    words = {source: cached(cache / f"words-{tag}-{source}-{key}.json", lambda s=source: words_in(s, lines(s)))
             for source in ("sangraha", "tatoeba")}
    return words, lambda vocabulary, digest: {
        source: {tuple(k.split("\t")): v for k, v in cached(
            cache / f"pairs-{tag}-{source}-{key}-{digest}.json",
            lambda s=source: {"\t".join(p): n for p, n in romanized.count_pairs(
                lines(s), token, lambda w, s=s: no_names(s, w), vocabulary).items()},
        ).items()}
        for source in ("sangraha", "tatoeba")
    }


def provenance(tag, name, sources, stats):
    s, t = sources["sangraha"], sources["tatoeba"]
    files = "\n".join(f"  - `{f['path']}` sha256 `{f['sha256']}`" for f in s["files"][tag])
    tf = t["files"][tag]
    return f"""# {name} word list: provenance

Generated by `tools/build-corpus-dictionary.py {tag}` (Unsigned Labs keyboard repository).

## Inputs
- {s['name']} ({s['repository']}, revision `{s['revision']}`), {s['license']}; {s['used']}.
{files}
  Citation: {s['citation']}
- {t['name']} ({t['repository']}): `{tf['path']}` sha256 `{tf['sha256']}`, {t['license']}
  ({t['snapshot']}). Sentences by Tatoeba contributors.
- Held out for measuring (never counted): see tools/corpora.py.

## Licence
Word and word-pair counts derived from the works above, shared under CC BY 4.0
(https://creativecommons.org/licenses/by/4.0/) with attribution to AI4Bharat (Sangraha) and the
Tatoeba contributors (CC BY 2.0 FR, https://creativecommons.org/licenses/by/2.0/fr/).

## Contents
{stats['words']} words, {stats['pairs']} word pairs. Tatoeba's everyday sentences count as
{int(WORD_SHARE * 100)} % of word uses and {int(PAIR_SHARE * 100)} % of word pairs.
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("tag", choices=sorted(LANGUAGES))
    parser.add_argument("--downloads", type=Path, required=True, help="directory for the pinned inputs")
    parser.add_argument("--pack-dir", type=Path)
    parser.add_argument("--offline", action="store_true", help="never download; fail if an input is missing")
    args = parser.parse_args()

    lockfile = DATA / "sources.json"
    sources = json.loads(lockfile.read_text(encoding="utf-8"))
    s = sources["sangraha"]
    sangraha = [pinned(f, f"{s['repository']}/resolve/{s['revision']}/{f['path']}",
                       args.downloads / "sangraha" / f["path"].split("/", 1)[1], args.offline, lockfile)
                for f in s["files"][args.tag]]
    tf = sources["tatoeba"]["files"][args.tag]
    tatoeba = pinned(tf, tf["url"], args.downloads / "tatoeba" / tf["path"], args.offline, lockfile)

    name, size = LANGUAGES[args.tag]
    key = hashlib.sha256(json.dumps([[f["sha256"] for f in s["files"][args.tag]], tf["sha256"], VERSION]).encode()).hexdigest()[:12]
    raw_words, pair_counts = raw_counts(args.tag, sangraha, tatoeba, args.downloads / "cache", key)
    scores = weighted(raw_words["sangraha"], raw_words["tatoeba"], WORD_SHARE)
    ranked = sorted(scores.items(), key=lambda kv: (-kv[1], kv[0]))
    words = {w: max(1, round(c)) for w, c in ranked[:size] if c >= MIN_COUNT}
    digest = hashlib.sha256("\n".join(sorted(words)).encode()).hexdigest()[:12]
    raw_pairs = pair_counts(set(words), digest)
    pair_scores = weighted(raw_pairs["sangraha"], raw_pairs["tatoeba"], PAIR_SHARE)
    pairs = top_pairs({p: max(1, round(c)) for p, c in pair_scores.items() if c >= 2})

    pack_dir = args.pack_dir or default_packs() / f"in.unsigned.dictionary.{args.tag}"
    manifest = json.loads((pack_dir / "pack.json").read_text(encoding="utf-8"))
    text, scale = combined(words, args.tag, f"{name} dictionary", bigrams=pairs)
    stats = {"words": len(words), "pairs": sum(len(f) for f in pairs.values())}
    options = {"frequency_scale": scale, "frequency_counts": "frequency-counts.json"}
    if args.tag == "as":
        options["word_apostrophe"] = "canonical"
    counts = {"words": words, "bigrams": pairs}
    manifest_files = {
        "words.combined": text,
        "frequency-counts.json": json.dumps(counts, ensure_ascii=False, sort_keys=True).encode("utf-8"),
        "PROVENANCE.md": provenance(args.tag, name, sources, stats).encode("utf-8"),
    }
    update_pack(pack_dir, manifest_files, dictionary=options, license="CC-BY-4.0 AND LicenseRef-CC-BY-2.0-FR",
                attribution=(f"{name} word and word-pair counts by Unsigned Labs from AI4Bharat Sangraha "
                             "(verified web text, CC BY 4.0) and Tatoeba sentences (Tatoeba contributors, "
                             "CC BY 2.0 FR). Shared under CC BY 4.0. Details: PROVENANCE.md."))
    print(f"{args.tag}: {stats['words']} words, {stats['pairs']} pairs", file=sys.stderr)


if __name__ == "__main__":
    main()
