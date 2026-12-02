#!/usr/bin/env python3
"""Measure the bundled word lists on held-out licensed text, through the real engine.

    cargo build --release --manifest-path core/Cargo.toml --example latin_eval
    tools/eval-language-data.py --engine <target>/release/examples/latin_eval \\
        --packs $UNSIGNED_PACK_SOURCES/default [--packs <more pack dirs>] \\
        --downloads <pinned inputs> --aksharantar <dir with asm/ben/hin.zip> --json out.json

--packs may be given several times; later directories replace packs of earlier ones, and optional
packs given there (a Wikipedia list extending a bundled one) take part as they would installed.
Held-out text is what no generator reads (tools/corpora.py): Tatoeba's held-out sentences
(everyday) and the first held-out Sangraha web documents (news), split into words as the
generators do. Per language:

- coverage: share of the held-out words (tokens) that are words of the style's list;
- phonetic top-1/top-3 (as/bn/hi): Aksharantar test-split romanizations typed into the phonetic
  style, native word first / in the first three candidates (all sampled pairs, and the pairs
  whose native word occurs in the held-out text);
- completion top-1/top-3 (en): the first half of a held-out word typed, the word is the first /
  in the first three suggestions after the typed text;
- next-word top-3: held-out adjacent word pairs, the second word is among the first three
  next-word suggestions for the first (Latin styles: both words written with a human Aksharantar
  spelling, a suggestion counts when it has the spelling key of the second word's);
- autocorrect: `kept` = a valid input whose Space result is the intended word keeps it; `fixed`
  = a seeded one-letter typo of it gets the intended word on Space.
"""

import argparse
import collections
import importlib.util
import json
import random
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import corpora  # noqa: E402

TOOLS = Path(__file__).resolve().parent


def module(name, file):
    spec = importlib.util.spec_from_file_location(name, TOOLS / file)
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    return m


romanized_eval = module("eval_romanized", "eval-romanized.py")
dictionary_builder = module("build_dictionary", "build-dictionary.py")
LANGUAGE = {"as": "asm", "bn": "ben", "hi": "hin"}
SANGRAHA_DOCUMENTS = 400


def packs_by_id(dirs):
    found = {}
    for directory in dirs:
        for manifest in [directory / "pack.json", *sorted(directory.glob("*/pack.json"))]:
            if manifest.is_file():
                data = json.loads(manifest.read_text(encoding="utf-8"))
                found[data["id"]] = (manifest.parent, data)
    return found


def list_words(packs, base):
    """Words of a word list plus those of loaded lists extending it."""
    words = set()
    for directory, data in packs.values():
        options = data.get("dictionary") or {}
        if data["id"] == base or options.get("extends") == base:
            text = (directory / "words.combined").read_text(encoding="utf-8")
            words |= {line[6:].split(",", 1)[0] for line in text.splitlines() if line.startswith(" word=")}
    return words


def held_out_text(tag, downloads, lockfile):
    """{source: [list of words per line]} of the held-out text."""
    sources = json.loads(lockfile.read_text(encoding="utf-8"))
    tf = sources["tatoeba"]["files"][tag]
    lines = {"tatoeba": list(corpora.tatoeba_sentences(downloads / "tatoeba" / tf["path"], held_out=True))}
    if tag == "en":
        return {k: [corpora.english_tokens(line) for line in v] for k, v in lines.items()}
    first = sources["sangraha"]["files"][tag][0]["path"].split("/", 1)[1]
    docs = []
    for text in corpora.sangraha_documents([downloads / "sangraha" / first], held_out=True):
        docs += text.split("\n")
        if len(docs) >= SANGRAHA_DOCUMENTS * 10:
            break
    lines["sangraha"] = docs
    token, word_of = dictionary_builder.tokenizer(tag)

    def split(line):
        words = []
        for match in token.finditer(line):
            words.append(word_of(match.group()))
        return words

    return {k: [split(line) for line in v] for k, v in lines.items()}


def adjacent(lines, limit, rng):
    pairs = [(a, b) for words in lines for a, b in zip(words, words[1:]) if a and b]
    rng.shuffle(pairs)
    return pairs[:limit]


def rate(hits, total):
    return round(100.0 * hits / total, 1) if total else None


def coverage(lines, words):
    tokens = [w for line in lines for w in line if w]
    return rate(sum(w in words for w in tokens), len(tokens)), len(tokens)


def next_word_rate(engine, method, pairs, spell=None, key=None):
    hits = n = 0
    for a, b in pairs:
        if spell:
            if a not in spell or b not in spell:
                continue
            want = {key(s) for s in spell[b]}
            got = engine.ask(op="next", method=method, previous=spell[a][0], limit=3)
            hits += any(key(s) in want for s in got[:3])
        else:
            got = engine.ask(op="next", method=method, previous=a, limit=3)
            hits += b in got[:3]
        n += 1
    return rate(hits, n), n


def phonetic(engine, method, pairs, text_words, rng):
    out = {}
    for subset, chosen in [("all", pairs), ("in_text", [p for p in pairs if p[0] in text_words])]:
        top1 = top3 = kept = valid = fixed = typos = 0
        for native, latin in chosen:
            candidates = engine.ask(op="candidates", method=method, typed=latin, limit=8)
            top1 += candidates[:1] == [native]
            top3 += native in candidates[:3]
            if candidates[:1] == [native]:
                valid += 1
                correction = engine.ask(op="phonetic_correct", method=method, typed=latin)
                kept += correction in (None, native)
            wrong = romanized_eval.typo(latin, rng)
            if wrong and len(wrong) >= 4:
                typos += 1
                correction = engine.ask(op="phonetic_correct", method=method, typed=wrong)
                first = correction or (engine.ask(op="candidates", method=method, typed=wrong, limit=1) or [None])[0]
                fixed += first == native
        out[subset] = {"n": len(chosen), "top1": rate(top1, len(chosen)), "top3": rate(top3, len(chosen)),
                       "autocorrect_kept": rate(kept, valid), "typo_fixed": rate(fixed, typos)}
    return out


def english(engine, lines, words, rng):
    tokens = [w for line in lines for w in line if w in words and len(w) >= 4 and w.isalpha()]
    rng.shuffle(tokens)
    tokens = tokens[:3000]
    top1 = top3 = kept = fixed = typos = 0
    for word in tokens:
        typed = word[:len(word) // 2]
        strip = [s for s in engine.ask(op="compose", method="in.unsigned.input.en", typed=typed, limit=4) if s != typed]
        top1 += strip[:1] == [word]
        top3 += word in strip[:3]
        kept += engine.ask(op="correct", method="in.unsigned.input.en", typed=word) in (None, word)
        wrong = romanized_eval.typo(word, rng)
        if wrong and wrong not in words:
            typos += 1
            fixed += engine.ask(op="correct", method="in.unsigned.input.en", typed=wrong) == word
    n = len(tokens)
    return {"n": n, "completion_top1": rate(top1, n), "completion_top3": rate(top3, n),
            "autocorrect_kept": rate(kept, n), "typo_fixed": rate(fixed, typos)}


def human_spellings(path, language):
    """{native word: [human Latin spellings, most common first]} from every split (eval only).

    Only manually typed human romanizations are counted (Aksharantar's AK-* splits and Dakshina,
    strictly for evaluation, never training). Automatically aligned mined/Wikidata pairs
    (IndicCorp, Samanantar, Wikidata) map common words to English/name noise (को->haque,
    की->qui, করতে->create, হবে->how) and would score clean dictionaries as misses."""
    allowed = {"AK-Freq", "AK-Uni", "AK-NEI", "AK-NEF", "Dakshina"}
    counts = collections.defaultdict(collections.Counter)
    for split in ("train", "valid", "test"):
        for native, latin, source in romanized_eval.read_split(path, language, split):
            if source in allowed:
                counts[native][latin] += 1
    return {n: [s for s, _ in c.most_common()] for n, c in counts.items()}


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--engine", type=Path, required=True)
    parser.add_argument("--packs", type=Path, action="append", required=True)
    parser.add_argument("--downloads", type=Path, required=True)
    parser.add_argument("--aksharantar", type=Path, required=True)
    parser.add_argument("--tags", nargs="+", default=["en", "as", "bn", "hi"])
    parser.add_argument("--sample", type=int, default=2000)
    parser.add_argument("--json", type=Path, required=True)
    args = parser.parse_args()

    lockfile = TOOLS / "data" / "corpora" / "sources.json"
    packs = packs_by_id(args.packs)
    engine = romanized_eval.Engine(args.engine, args.packs)
    results = {}
    for tag in args.tags:
        rng = random.Random(f"eval-{tag}")
        text = held_out_text(tag, args.downloads, lockfile)
        words = list_words(packs, f"in.unsigned.dictionary.{tag}")
        result = {"words": len(words)}
        for source, lines in text.items():
            result[f"coverage_{source}"], result[f"tokens_{source}"] = coverage(lines, words)
            method = "in.unsigned.input.en" if tag == "en" else f"in.unsigned.input.{tag}.phonetic"
            result[f"next_top3_{source}"], result[f"next_pairs_{source}"] = next_word_rate(engine, method, adjacent(lines, args.sample, rng))
        if tag == "en":
            result |= english(engine, text["tatoeba"], words, rng)
        else:
            zip_path = args.aksharantar / f"{LANGUAGE[tag]}.zip"
            test = list(dict.fromkeys((n, l) for n, l, _ in romanized_eval.read_split(zip_path, LANGUAGE[tag], "test")))
            rng.shuffle(test)
            text_words = {w for lines in text.values() for line in lines for w in line if w}
            result["phonetic"] = phonetic(engine, f"in.unsigned.input.{tag}.phonetic", test[:args.sample], text_words, rng)
            spell = human_spellings(zip_path, LANGUAGE[tag])
            key = romanized_eval.spelling_key(args.packs, tag)
            latin_words = list_words(packs, f"in.unsigned.dictionary.{tag}.latin")
            result["latin_words"] = len(latin_words)
            for source, lines in text.items():
                rate_, n = next_word_rate(engine, f"in.unsigned.input.{tag}.latin", adjacent(lines, args.sample * 5, rng), spell, key)
                result[f"latin_next_top3_{source}"], result[f"latin_next_pairs_{source}"] = rate_, n
        results[tag] = result
        print(tag, json.dumps(result, ensure_ascii=False), file=sys.stderr)
    engine.close()
    args.json.write_text(json.dumps(results, ensure_ascii=False, indent=1), encoding="utf-8")


if __name__ == "__main__":
    main()
