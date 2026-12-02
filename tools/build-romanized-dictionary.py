#!/usr/bin/env python3
"""Build a romanized (Latin-script) dictionary pack for Assamese, Bangla or Hindi.

    export UNSIGNED_PACK_SOURCES=/path/to/keyboard-pack-sources
    tools/build-romanized-dictionary.py as --downloads ~/romanized-downloads

writes $UNSIGNED_PACK_SOURCES/default/in.unsigned.dictionary.<tag>.latin: words.combined (AOSP
combined list with spelling variants and word pairs), PROVENANCE.md and pack.json (file hashes,
frequency_scale and the spelling key from tools/data/romanized/spelling-keys.json). Pass
--pack-dir to write elsewhere.

Inputs, all pinned in tools/data/romanized/sources.json and checked by size and SHA-256
(downloaded into --downloads when missing, unless --offline):
- the Aksharantar ZIP of the language (train + valid splits, licence-filtered sources),
- the Wikipedia dump the word pairs are counted in,
- the native-script dictionary pack in.unsigned.dictionary.<tag> and the phonetic scheme
  in.unsigned.transliteration.<tag> in the pack sources (the scheme says which letters a
  consonant's spelling may start with, see romanized.consonant_letters).

How: tools/romanized.py learns native -> Latin spellings from the Aksharantar pairs (leaving out
pairs whose Latin side is an English word of in.unsigned.dictionary.en: those are English loan
words written in Indic script and would teach English spellings), spells every
word of the native dictionary (up to three spellings, weighted by how often the native word is
used), and maps native word pairs from the dump onto the most common spellings. Trained models and
pair counts are cached in <downloads>/cache.
"""

import argparse
import hashlib
import json
import sys
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import romanized  # noqa: E402
from packfiles import combined, default_packs, read_combined, update_pack  # noqa: E402

DATA = Path(__file__).resolve().parent / "data" / "romanized"
LANGUAGES = {
    "as": ("asm", "Assamese"),
    "bn": ("ben", "Bangla"),
    "hi": ("hin", "Hindi"),
}
TRAINING_PAIRS = 100_000
ITERATIONS = 4
MODEL_VERSION = 3
MANUAL_WEIGHT = 3


def sha256(path):
    digest = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def pinned(entry, url, target, offline, lockfile):
    """`target` with the pinned size and hash, downloading `url` first if it is missing."""
    if not target.exists():
        if offline:
            raise SystemExit(f"{target} is missing (run without --offline to download {url})")
        target.parent.mkdir(parents=True, exist_ok=True)
        part = target.with_suffix(target.suffix + ".part")
        print(f"downloading {url}", file=sys.stderr)
        with urllib.request.urlopen(url) as response, open(part, "wb") as out:
            while block := response.read(1 << 20):
                out.write(block)
        part.rename(target)
    if target.stat().st_size != entry["size"] or sha256(target) != entry["sha256"]:
        raise SystemExit(f"{target} does not match the size/SHA-256 pinned in {lockfile}")
    return target


def native_dictionary(tag):
    pack = default_packs() / f"in.unsigned.dictionary.{tag}"
    manifest = json.loads((pack / "pack.json").read_text(encoding="utf-8"))
    options = manifest["dictionary"]
    counts = options.get("frequency_counts")
    if counts:
        words = json.loads((pack / counts).read_text(encoding="utf-8"))["words"]
    else:
        words = read_combined((pack / "words.combined").read_text(encoding="utf-8"), options["frequency_scale"])
    return pack, manifest, words


def english_words():
    """The bundled English word list: Aksharantar's mined pairs include English words written in
    Indic script (केस -> case); training on them teaches c for क and English spellings for native
    words (कैसे -> case), so pairs whose Latin side is an English word are left out of training."""
    pack = default_packs() / "in.unsigned.dictionary.en"
    manifest = json.loads((pack / "pack.json").read_text(encoding="utf-8"))
    text = (pack / "words.combined").read_text(encoding="utf-8")
    return set(read_combined(text, manifest["dictionary"]["frequency_scale"])), manifest["files"][0]["sha256"]


def train(zip_path, language, sources, splits, cache, digest, exclude, exclude_digest):
    """The spelling model: up to TRAINING_PAIRS mined pairs (every k-th, so the sample is fixed)
    plus every manually written pair (AK-*, people typing romanized words) counted MANUAL_WEIGHT
    times, from the train and valid splits; English words left out (see english_words)."""
    key = hashlib.sha256(f"{digest}:{TRAINING_PAIRS}:{MANUAL_WEIGHT}:{ITERATIONS}:{MODEL_VERSION}:{sorted(sources)}:{splits}:{exclude_digest}".encode()).hexdigest()[:16]
    path = cache / f"model-{language}-{key}.json"
    if path.exists():
        return romanized.Model.from_json(json.loads(path.read_text(encoding="utf-8")))
    mined, manual = [], []
    for split in splits:
        for native, latin, source in romanized.read_aksharantar(zip_path, language, split, sources, with_source=True):
            if latin not in exclude:
                (manual if source.startswith("AK-") else mined).append((native, latin))
    step = max(1, len(mined) // TRAINING_PAIRS)
    model = romanized.Model.train(mined[::step][:TRAINING_PAIRS] + manual * MANUAL_WEIGHT, iterations=ITERATIONS)
    cache.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(model.to_json(), ensure_ascii=False), encoding="utf-8")
    return model


def word_pairs(tag, dump, digest, vocabulary, vocabulary_digest, cache):
    path = cache / f"pairs-{tag}-{digest[:12]}-{vocabulary_digest[:12]}.json"
    if path.exists():
        return {(a, b): n for a, b, n in json.loads(path.read_text(encoding="utf-8"))}
    spec = __import__("importlib.util").util.spec_from_file_location(
        "build_dictionary", Path(__file__).with_name("build-dictionary.py"))
    builder = __import__("importlib.util").util.module_from_spec(spec)
    spec.loader.exec_module(builder)
    token, word_of = builder.tokenizer(tag)
    pairs = romanized.count_pairs(romanized.dump_lines(dump), token, word_of, vocabulary)
    cache.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(sorted([a, b, n] for (a, b), n in pairs.items()), ensure_ascii=False), encoding="utf-8")
    return pairs


def provenance(tag, name, sources, native_pack, native_manifest, zip_entry, dump_entry, stats):
    native_files = "\n".join(f"  - `{f['path']}` sha256 `{f['sha256']}`" for f in native_manifest.get("files", []))
    aks = sources["aksharantar"]
    return f"""# Romanized {name} word list: provenance

Generated by `tools/build-romanized-dictionary.py {tag}` (Unsigned Labs keyboard repository).

## Inputs
- Native-script word counts: pack `{native_manifest['id']}` {native_manifest['version']}
  ({native_manifest['license']}; {native_manifest['attribution']})
{native_files}
- Spelling model trained on {aks['name']} ({aks['repository']}, revision `{aks['revision']}`),
  file `{zip_entry['path']}` sha256 `{zip_entry['sha256']}`, splits {', '.join(aks['splits_used'])}.
  Sources used: {', '.join(aks['sources_used'])}. Licence: {aks['license']}
  Left out: {'; '.join(f'{k}: {v}' for k, v in aks['sources_excluded'].items())}
  Citation: {aks['citation']}
- Word pairs counted in {dump_entry['url']} (sha256 `{dump_entry['sha256']}`), {sources['wikipedia']['license']}.

## Licence
The word list is adapted from the works above and shared under CC BY-SA 4.0
(https://creativecommons.org/licenses/by-sa/4.0/), with attribution to Wikipedia contributors and to
AI4Bharat's Aksharantar (CC BY 4.0 for its manually collected pairs, CC0 for the rest).

## Contents
{stats['natives']} native words spelled, {stats['words']} Latin spellings, {stats['pairs']} word pairs.
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("tag", choices=sorted(LANGUAGES))
    parser.add_argument("--downloads", type=Path, required=True, help="directory for the pinned inputs")
    parser.add_argument("--pack-dir", type=Path)
    parser.add_argument("--offline", action="store_true", help="never download; fail if an input is missing")
    parser.add_argument("--sources", type=Path, default=DATA / "sources.json", help="lockfile of the pinned inputs")
    args = parser.parse_args()

    language, name = LANGUAGES[args.tag]
    sources = json.loads(args.sources.read_text(encoding="utf-8"))
    keys = json.loads((DATA / "spelling-keys.json").read_text(encoding="utf-8"))
    aks = sources["aksharantar"]
    zip_entry = aks["files"][args.tag]
    zip_url = f"{aks['repository']}/resolve/{aks['revision']}/{zip_entry['path']}"
    zip_path = pinned(zip_entry, zip_url, args.downloads / "aksharantar" / zip_entry["path"], args.offline, args.sources)
    dump_entry = sources["wikipedia"]["files"][args.tag]
    dump = pinned(dump_entry, dump_entry["url"], args.downloads / "wikipedia" / dump_entry["url"].rsplit("/", 1)[1], args.offline, args.sources)
    cache = args.downloads / "cache"

    native_pack, native_manifest, native_counts = native_dictionary(args.tag)
    allowed = set(aks["sources_used"])
    english, english_digest = english_words()
    model = train(zip_path, language, allowed, aks["splits_used"], cache, zip_entry["sha256"], english, english_digest)
    attested = {}
    for split in aks["splits_used"]:
        for native, latin in romanized.read_aksharantar(zip_path, language, split, allowed):
            if native in native_counts:
                attested.setdefault(native, []).append(latin)
    scheme = json.loads((default_packs() / f"in.unsigned.transliteration.{args.tag}" / "scheme.json").read_text(encoding="utf-8"))
    letters = romanized.consonant_letters(scheme, keys[args.tag])
    words, canonical = romanized.romanized_words(
        model, native_counts, attested, limit_for=lambda rank: 3 if rank < 10_000 else 2, allowed=letters)
    vocabulary_digest = hashlib.sha256("\n".join(sorted(native_counts)).encode()).hexdigest()
    pairs = word_pairs(args.tag, dump, dump_entry["sha256"], set(native_counts), vocabulary_digest, cache)
    bigrams = romanized.project_pairs(pairs, canonical)

    pack_dir = args.pack_dir or default_packs() / f"in.unsigned.dictionary.{args.tag}.latin"
    pack_dir.mkdir(parents=True, exist_ok=True)
    manifest_path = pack_dir / "pack.json"
    if not manifest_path.exists():
        manifest_path.write_text(json.dumps({
            "format_version": 2, "id": f"in.unsigned.dictionary.{args.tag}.latin", "kind": "dictionary",
            "version": "1.0.0", "name": f"{name} (Latin) dictionary", "language": args.tag, "script": "Latn",
            "license": "CC-BY-SA-4.0 AND CC-BY-4.0",
            "attribution": (f"Romanized {name} spellings by Unsigned Labs, adapted from {name} Wikipedia word and "
                            "word-pair counts (CC BY-SA 4.0) and a spelling model trained on AI4Bharat Aksharantar "
                            "(Madhani et al., CC BY 4.0 / CC0). Shared under CC BY-SA 4.0. Details: PROVENANCE.md."),
            "engine": {"abi": 1}}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    text, scale = combined(words, f"{args.tag}-Latn", f"{name} (Latin) dictionary", bigrams=bigrams)
    stats = {"natives": len(canonical), "words": len(words), "pairs": sum(len(f) for f in bigrams.values())}
    notes = provenance(args.tag, name, sources, native_pack, native_manifest, zip_entry, dump_entry, stats)
    update_pack(pack_dir, {"words.combined": text, "PROVENANCE.md": notes.encode("utf-8")},
                dictionary={"frequency_scale": scale, "spelling_key": keys[args.tag]})
    print(f"{args.tag}: {stats['words']} spellings of {stats['natives']} words, {stats['pairs']} pairs", file=sys.stderr)


if __name__ == "__main__":
    main()
