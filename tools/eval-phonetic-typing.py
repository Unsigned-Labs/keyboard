#!/usr/bin/env python3
"""Measure natural phonetic typing of the generated styles through the real engine.

    cargo build --release --manifest-path core/Cargo.toml --example latin_eval
    tools/eval-phonetic-typing.py --engine <target>/release/examples/latin_eval \\
        --packs $UNSIGNED_PACK_SOURCES/default --packs $UNSIGNED_PACK_SOURCES/extras \\
        --aksharantar <dir with Aksharantar <code>.zip files> --json result.json

For every language of tools/data/indian/languages.json with a generated phonetic style
(`in.unsigned.input.<id>.phonetic` naming a word list), takes the most frequent words of that
word list that have a romanization in Aksharantar, and asks the engine
(core/examples/latin_eval.rs, `PackStore::convert`) what typing each romanization and Space
commits. top-1 = the share of (word, romanization) pairs that commit the word. Two references:

- human: annotators' spellings (AK-Freq, AK-Uni);
- attested: spellings found in real English-letter text (IndicCorp, Samanantar mining).

Dakshina and Existing are never read (as in tools/build-romanized-dictionary.py), nor Wikidata
labels (name transliterations, not typing). A language without Aksharantar data uses the pairs of
every language written in the same script: a romanization follows the written word.
`--failures <file>` writes the misses.
"""

import argparse
import collections
import json
import pathlib
import subprocess
import sys
import zipfile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
from packfiles import read_combined  # noqa: E402
from romanized import read_aksharantar  # noqa: E402

LANGUAGES = pathlib.Path(__file__).resolve().parent / "data" / "indian" / "languages.json"
REFERENCES = {
    "human": {"AK-Freq", "Ak-Freq", "AK-Uni"},
    "attested": {"IndicCorp", "Samanantar"},
}


class Engine:
    def __init__(self, binary, packs):
        self.process = subprocess.Popen([str(binary), *map(str, packs)], stdin=subprocess.PIPE,
                                        stdout=subprocess.PIPE, text=True, bufsize=1)

    def convert(self, method, typed):
        self.process.stdin.write(json.dumps({"op": "convert", "method": method, "typed": typed}) + "\n")
        return json.loads(self.process.stdout.readline())

    def close(self):
        self.process.stdin.close()
        self.process.wait()


def find_pack(pack_dirs, pack_id):
    """The pack directory of `pack_id`; later --packs directories replace earlier ones."""
    found = None
    for root in pack_dirs:
        if (root / pack_id / "pack.json").is_file():
            found = root / pack_id
    return found


def word_counts(pack_dir):
    manifest = json.loads((pack_dir / "pack.json").read_text(encoding="utf-8"))
    text = (pack_dir / "words.combined").read_text(encoding="utf-8")
    return read_combined(text, manifest["dictionary"]["frequency_scale"])


class Pairs:
    """{reference: {native: {latin}}} per Aksharantar language, read once."""

    def __init__(self, directory):
        self.directory = directory
        self.cache = {}

    def of(self, code):
        if code not in self.cache:
            path = self.directory / f"{code}.zip"
            with zipfile.ZipFile(path) as archive:
                names = archive.namelist()
            sources = set().union(*REFERENCES.values())
            pairs = {name: collections.defaultdict(set) for name in REFERENCES}
            for split in ("train", "valid", "test"):
                if f"{code}_{split}.json" not in names:
                    continue
                for native, latin, source in read_aksharantar(path, code, split, sources, with_source=True):
                    for name, kept in REFERENCES.items():
                        if source in kept:
                            pairs[name][native].add(latin)
            self.cache[code] = pairs
        return self.cache[code]

    def merged(self, codes, reference):
        out = collections.defaultdict(set)
        for code in codes:
            for native, latins in self.of(code)[reference].items():
                out[native] |= latins
        return out


def evaluate(engine, method, words, pairs, n):
    known = sorted((w for w in pairs if w in words), key=lambda w: (-words[w], w))[:n]
    hits, misses = 0, []
    for native in known:
        for latin in sorted(pairs[native]):
            got = engine.convert(method, latin)
            if got == native:
                hits += 1
            else:
                misses.append((latin, native, got))
    total = hits + len(misses)
    return {"words": len(known), "pairs": total, "top1": round(100 * hits / total, 1) if total else None}, misses


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--engine", type=pathlib.Path, required=True)
    parser.add_argument("--packs", type=pathlib.Path, action="append", required=True)
    parser.add_argument("--aksharantar", type=pathlib.Path, required=True)
    parser.add_argument("--words", type=int, default=300, help="most frequent words per language and reference")
    parser.add_argument("--json", type=pathlib.Path)
    parser.add_argument("--failures", type=pathlib.Path)
    parser.add_argument("languages", nargs="*", help="language ids (default: every generated phonetic style)")
    args = parser.parse_args()

    languages = json.loads(LANGUAGES.read_text(encoding="utf-8"))["languages"]
    by_script = collections.defaultdict(list)
    for cfg in languages:
        if cfg.get("aksharantar") and (args.aksharantar / f"{cfg['aksharantar']}.zip").is_file():
            by_script[cfg["script"]].append(cfg["aksharantar"])

    engine = Engine(args.engine, args.packs)
    pairs = Pairs(args.aksharantar)
    results, failures = {}, []
    for cfg in languages:
        lid = cfg["id"]
        if cfg.get("bundled") or "transliteration" not in cfg or (args.languages and lid not in args.languages):
            continue
        method = f"in.unsigned.input.{lid}.phonetic"
        method_dir = find_pack(args.packs, method)
        if method_dir is None:
            continue
        dictionary = json.loads((method_dir / "pack.json").read_text(encoding="utf-8"))["input_method"].get("dictionary")
        dictionary_dir = dictionary and find_pack(args.packs, dictionary)
        if not dictionary_dir:
            continue
        own = cfg.get("aksharantar")
        codes = [own] if own in by_script[cfg["script"]] else by_script[cfg["script"]]
        if not codes:
            continue
        words = word_counts(dictionary_dir)
        result = {"reference": "+".join(codes)}
        for reference in REFERENCES:
            result[reference], misses = evaluate(engine, method, words, pairs.merged(codes, reference), args.words)
            failures += [(lid, reference, *m) for m in misses]
        results[lid] = result
        print(f"{lid:9s} " + "  ".join(
            f"{r} {result[r]['top1']!s:>5}% of {result[r]['pairs']:4d}" for r in REFERENCES) + f"  ({result['reference']})")
    engine.close()
    if args.json:
        args.json.write_text(json.dumps(results, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    if args.failures:
        args.failures.write_text("".join("\t".join(f) + "\n" for f in failures), encoding="utf-8")


if __name__ == "__main__":
    main()
