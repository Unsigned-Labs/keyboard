#!/usr/bin/env python3
"""Measure romanized suggestions and autocorrect on held-out human romanizations.

    cargo build --release --manifest-path core/Cargo.toml --example latin_eval
    tools/eval-romanized.py as --aksharantar asm.zip --engine <target>/release/examples/latin_eval \\
        --packs $UNSIGNED_PACK_SOURCES/default --json as.json

Reads the Aksharantar split (default: test, which the generator never reads), and asks the real
engine (core/examples/latin_eval.rs, the same Rust code every app uses) for each human spelling:

- accepted: Space leaves it as typed (autocorrect must not break valid words),
- known: the language's romanized word list has it,
- completion after the first 3 letters and after half the word: is the word the first suggestion /
  in the first three: `exact` = the same spelling, `any` = any human spelling of the same native
  word, `word` = any spelling with the same spelling key (the pack's own notion of "same word"),
- typo recall: one synthetic typo per word (seeded: dropped letter, neighbouring key, swapped
  letters or doubled letter); fixed = Space gives a human spelling of the word, wrong = Space
  gives something else, kept = no correction.
- known_typo_*: the same, only for words whose human spelling is in the word list (what a better
  model can fix, apart from missing vocabulary).
- changed_to_other_spelling / changed_to_other_word: Space changed a human spelling into another
  spelling of the same word (same key) / into a different word.

Subsets: common = AK-Freq/AK-Uni words (in this dataset mostly rare and long words, not chat
words), common_unseen = those whose native word is in no train/valid pair, names = AK-NEI/AK-NEF,
frequent_own_list = the list's own N most frequent words (one per spelling group) as their own
reference: a self-consistency check on the words people type most, NOT held-out human data.

Each metric is reported for every method given with --method (default: the language's Latin
style; add in.unsigned.input.en to see what the English keyboard would do). --packs may be given
several times; later directories replace packs of earlier ones (e.g. a backup without the new
packs, for the before/after baseline).

--review <phrases file> writes a markdown sheet for people to check: for each word of each phrase,
the strip after three letters, the strip for the whole word, what Space types and the next-word
suggestions.
"""

import argparse
import collections
import json
import math
import random
import subprocess
import sys
import unicodedata
import zipfile
from pathlib import Path

LANGUAGES = {"as": "asm", "bn": "ben", "hi": "hin"}
NEIGHBOURS = {}
for row in ("qwertyuiop", "asdfghjkl", "zxcvbnm"):
    for i, c in enumerate(row):
        NEIGHBOURS[c] = (row[i - 1] if i else "") + (row[i + 1] if i + 1 < len(row) else "")


class Engine:
    def __init__(self, binary, packs):
        self.process = subprocess.Popen([str(binary), *map(str, packs)], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                        text=True, bufsize=1)

    def ask(self, **request):
        self.process.stdin.write(json.dumps(request) + "\n")
        return json.loads(self.process.stdout.readline())

    def close(self):
        self.process.stdin.close()
        self.process.wait()


def read_split(path, language, split):
    with zipfile.ZipFile(path) as archive, archive.open(f"{language}_{split}.json") as f:
        for line in f:
            record = json.loads(line)
            latin = record["english word"].strip().lower()
            if latin.isascii() and latin.isalpha():
                yield unicodedata.normalize("NFC", record["native word"].strip()), latin, record["source"]


def typo(word, rng):
    if len(word) < 3:
        return None
    kinds = ["drop", "neighbour", "swap", "double"]
    rng.shuffle(kinds)
    for kind in kinds:
        if kind == "drop" and len(word) >= 4:
            i = rng.randrange(1, len(word))
            return word[:i] + word[i + 1:]
        if kind == "neighbour":
            i = rng.randrange(1, len(word))
            return word[:i] + rng.choice(NEIGHBOURS[word[i]]) + word[i + 1:]
        if kind == "swap" and len(word) >= 3:
            i = rng.randrange(1, len(word) - 1)
            if word[i] != word[i + 1]:
                return word[:i] + word[i + 1] + word[i] + word[i + 2:]
        if kind == "double":
            i = rng.randrange(1, len(word))
            return word[:i] + word[i] + word[i:]
    return None


class SpellingKey:
    """docs/packs.md "Spelling variants", to tell "another spelling of the same word" apart from
    "another word" in the results (the engine's own copy is in crates/resource-format)."""

    def __init__(self, spec):
        self.rules = [tuple(rule) for rule in spec.get("rules", [])]
        self.collapse_repeats = spec.get("collapse_repeats", False)

    def _collapse(self, text):
        if not self.collapse_repeats:
            return text
        out = []
        for c in text:
            if not (out and out[-1] == c and c.isalpha()):
                out.append(c)
        return "".join(out)

    def __call__(self, word):
        text = word.lower()
        for source, target in self.rules:
            start, end = source.startswith("^"), source.endswith("$")
            core = source[1 if start else 0:len(source) - (1 if end else 0)]
            if start and end:
                text = target if text == core else text
            elif start:
                text = target + text[len(core):] if text.startswith(core) else text
            elif end:
                text = text[:-len(core)] + target if text.endswith(core) else text
            else:
                text = text.replace(core, target)
            text = self._collapse(text)
        return self._collapse(text)


def frequent_words(pack_dirs, tag, n, key):
    """The n most frequent words of the romanized list, one per spelling group."""
    for directory in pack_dirs:
        for manifest in [directory / "pack.json", *directory.glob("*/pack.json")]:
            if manifest.is_file() and json.loads(manifest.read_text(encoding="utf-8")).get("id") == f"in.unsigned.dictionary.{tag}.latin":
                words, seen = [], set()
                for line in (manifest.parent / "words.combined").read_text(encoding="utf-8").splitlines():
                    if line.startswith(" word="):
                        word = line[6:].split(",", 1)[0]
                        if key(word) not in seen:
                            seen.add(key(word))
                            words.append(word)
                            if len(words) == n:
                                return words
                return words
    return []


def spelling_key(pack_dirs, tag):
    spec = None
    for directory in pack_dirs:
        for manifest in [directory / "pack.json", *directory.glob("*/pack.json")]:
            if manifest.is_file():
                data = json.loads(manifest.read_text(encoding="utf-8"))
                if data.get("id") == f"in.unsigned.dictionary.{tag}.latin":
                    spec = data.get("dictionary", {}).get("spelling_key")
    return SpellingKey(spec or {})


def rate(n, d):
    return round(n / d, 4) if d else None


def evaluate(engine, method, tag, pairs, refs, seed, key):
    rng = random.Random(seed)
    c = collections.Counter()
    for native, latin in pairs:
        human = refs[native]
        same = {key(h) for h in human}
        c["words"] += 1
        known = engine.ask(op="known", method=f"in.unsigned.input.{tag}.latin", typed=latin)
        c["known"] += known
        changed = engine.ask(op="correct", method=method, typed=latin)
        c["accepted"] += changed is None
        c["changed_same_word"] += changed is not None and key(changed) in same
        c["changed_other_word"] += changed is not None and key(changed) not in same
        for name, n in (("prefix3", 3), ("half", max(3, math.ceil(len(latin) / 2)))):
            if len(latin) <= n:
                continue
            strip = engine.ask(op="compose", method=method, typed=latin[:n], limit=4)[1:]
            c[f"{name}_n"] += 1
            c[f"{name}_top1_exact"] += strip[:1] == [latin]
            c[f"{name}_top3_exact"] += latin in strip[:3]
            c[f"{name}_top1_any"] += bool(strip[:1]) and strip[0] in human
            c[f"{name}_top3_any"] += any(s in human for s in strip[:3])
            c[f"{name}_top1_word"] += bool(strip[:1]) and key(strip[0]) in same
            c[f"{name}_top3_word"] += any(key(s) in same for s in strip[:3])
        wrong = typo(latin, rng)
        if wrong and wrong not in human and not engine.ask(op="known", method=f"in.unsigned.input.{tag}.latin", typed=wrong):
            fixed = engine.ask(op="correct", method=method, typed=wrong)
            outcome = "kept" if fixed is None else "fixed" if fixed.lower() in human or key(fixed) in same else "wrong"
            c["typos"] += 1
            c[f"typo_{outcome}"] += 1
            if known:
                c["known_typos"] += 1
                c[f"known_typo_{outcome}"] += 1
    return {
        "words": c["words"],
        "known": rate(c["known"], c["words"]),
        "accepted_unchanged": rate(c["accepted"], c["words"]),
        "changed_to_other_spelling": rate(c["changed_same_word"], c["words"]),
        "changed_to_other_word": rate(c["changed_other_word"], c["words"]),
        **{f"{p}_{m}": rate(c[f"{p}_{m}"], c[f"{p}_n"]) for p in ("prefix3", "half")
           for m in ("top1_exact", "top3_exact", "top1_any", "top3_any", "top1_word", "top3_word")},
        "typos": c["typos"],
        "typo_fixed": rate(c["typo_fixed"], c["typos"]),
        "typo_wrong": rate(c["typo_wrong"], c["typos"]),
        "typo_kept": rate(c["typo_kept"], c["typos"]),
        "known_typos": c["known_typos"],
        "known_typo_fixed": rate(c["known_typo_fixed"], c["known_typos"]),
        "known_typo_wrong": rate(c["known_typo_wrong"], c["known_typos"]),
        "known_typo_kept": rate(c["known_typo_kept"], c["known_typos"]),
    }


def review(engine, method, tag, phrases, out):
    lines = [f"# Romanized {tag} suggestions for review", "",
             f"Engine output for `{method}` (core `latin_compose`, `latin_correction`, `next_words`; the strip's first "
             "slot is always the typed text, so it is left out). Columns: the strip after the first three letters; "
             "the strip for the whole word; what Space types; the next-word suggestions after the word.", "",
             "Mark anything wrong (wrong spelling suggested first, a valid spelling changed by Space, a strange next "
             "word).", ""]
    for phrase in phrases:
        lines += [f"## {phrase}", "", "| typed | after 3 letters | whole word | Space types | next words |", "|---|---|---|---|---|"]
        for word in phrase.split():
            prefix = engine.ask(op="compose", method=method, typed=word[:3], limit=4)[1:] if len(word) > 3 else []
            whole = engine.ask(op="compose", method=method, typed=word, limit=4)[1:]
            fixed = engine.ask(op="correct", method=method, typed=word)
            nxt = engine.ask(op="next", method=method, previous=fixed or word, limit=4)
            lines.append(f"| {word} | {', '.join(prefix) or '-'} | {', '.join(whole) or '-'} | "
                         f"{fixed + ' (corrected)' if fixed else word} | {', '.join(nxt) or '-'} |")
        lines.append("")
    Path(out).write_text("\n".join(lines), encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("tag", choices=sorted(LANGUAGES))
    parser.add_argument("--aksharantar", type=Path, required=True)
    parser.add_argument("--engine", type=Path, required=True)
    parser.add_argument("--packs", type=Path, action="append", required=True)
    parser.add_argument("--method", action="append")
    parser.add_argument("--split", default="test", choices=["test", "valid"])
    parser.add_argument("--sample", type=int, default=3000, help="words per subset (seeded sample)")
    parser.add_argument("--seed", type=int, default=9)
    parser.add_argument("--frequent", type=int, default=1000,
                        help="also score the N most frequent words of the list itself (not held-out human data)")
    parser.add_argument("--json", type=Path)
    parser.add_argument("--review", type=Path, help="file with one phrase per line")
    parser.add_argument("--review-out", type=Path)
    args = parser.parse_args()
    language = LANGUAGES[args.tag]
    methods = args.method or [f"in.unsigned.input.{args.tag}.latin"]

    # Natives the generator could have seen (train/valid, any source) are marked, so results on
    # words it never saw can be reported apart.
    seen = set()
    if args.split == "test":
        for split in ("train", "valid"):
            seen.update(native for native, _, _ in read_split(args.aksharantar, language, split))
    subsets = collections.defaultdict(list)
    refs = collections.defaultdict(set)
    for native, latin, source in read_split(args.aksharantar, language, args.split):
        if source == "Dakshina" or (args.split == "valid" and source == "Existing"):
            continue
        refs[native].add(latin)
        name = {"AK-Freq": "common", "AK-Uni": "common", "AK-NEI": "names", "AK-NEF": "names"}.get(source, "mined")
        subsets[name].append((native, latin))
        if args.split == "test" and name == "common" and native not in seen:
            subsets["common_unseen"].append((native, latin))
    rng = random.Random(args.seed)
    for name in list(subsets):
        unique = sorted(set(subsets[name]))
        rng.shuffle(unique)
        subsets[name] = unique[:args.sample]

    key = spelling_key(args.packs, args.tag)
    frequent = frequent_words(args.packs, args.tag, args.frequent, key)
    if frequent:
        # The list's own most common words, each its own "human spelling": a self-consistency
        # check of suggestions and typo fixing on the words people type most, not held-out data.
        subsets["frequent_own_list"] = [(f"own:{w}", w) for w in frequent]
        for word in frequent:
            refs[f"own:{word}"].add(word)
    engine = Engine(args.engine, args.packs)
    results = {"tag": args.tag, "split": args.split, "seed": args.seed,
               "subset_sizes": {k: len(v) for k, v in subsets.items()}, "methods": {}}
    for method in methods:
        results["methods"][method] = {name: evaluate(engine, method, args.tag, pairs, refs, args.seed, key)
                                      for name, pairs in sorted(subsets.items())}
    if args.review:
        phrases = [line.strip() for line in args.review.read_text(encoding="utf-8").splitlines() if line.strip() and not line.startswith("#")]
        review(engine, methods[0], args.tag, phrases, args.review_out)
    engine.close()
    text = json.dumps(results, indent=2, ensure_ascii=False)
    if args.json:
        args.json.write_text(text + "\n", encoding="utf-8")
    print(text)


if __name__ == "__main__":
    sys.exit(main())
