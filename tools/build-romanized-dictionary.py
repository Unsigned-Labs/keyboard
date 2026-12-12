#!/usr/bin/env python3
"""Build a romanized (Latin-script) dictionary pack for Assamese, Bengali or Hindi.

    export UNSIGNED_PACK_SOURCES=/path/to/keyboard-pack-sources
    tools/build-romanized-dictionary.py as --downloads ~/romanized-downloads

writes $UNSIGNED_PACK_SOURCES/default/in.unsigned.dictionary.<tag>.latin: words.combined (AOSP
combined list with spelling variants and word pairs), PROVENANCE.md and pack.json (file hashes,
frequency_scale and the spelling key from tools/data/romanized/spelling-keys.json). Pass
--pack-dir to write elsewhere.

--native <pack dir> spells another native word list instead of the bundled
in.unsigned.dictionary.<tag>. A native list that extends another one (`dictionary.extends`, e.g.
the optional Wikipedia list in.unsigned.dictionary.<tag>.wikipedia) gives a Latin list that
extends the Latin list of that one (extras/in.unsigned.dictionary.<tag>.latin.wikipedia), under the
native list's licence.

Inputs: the Aksharantar ZIP of the language (train + valid splits, licence-filtered sources),
pinned in tools/data/romanized/sources.json; for Hindi the LDNOOBW list of offensive words
written in Latin letters, pinned in tools/data/corpora/sources.json (size and SHA-256 checked,
downloaded into --downloads when missing, unless --offline); the native-script dictionary pack
(its words, counts and word pairs) and the phonetic scheme in.unsigned.transliteration.<tag> in
the pack sources (the scheme says which letters a consonant's spelling may start with, see
romanized.consonant_letters).

How: tools/romanized.py learns native -> Latin spellings from the Aksharantar pairs (leaving out
pairs whose Latin side is an English word of in.unsigned.dictionary.en: those are English loan
words written in Indic script and would teach English spellings), spells every word of the
native dictionary (up to three spellings, weighted by how often the native word is used; guessed
spellings that are English words are dropped, attested ones kept), and maps the native list's
word pairs onto the most common spellings. Trained models are cached in <downloads>/cache.
"""

import argparse
import hashlib
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import romanized  # noqa: E402
from packfiles import combined, default_packs, extra_packs, pack_version, pinned, read_combined, update_pack  # noqa: E402

DATA = Path(__file__).resolve().parent / "data" / "romanized"
CORPORA = Path(__file__).resolve().parent / "data" / "corpora" / "sources.json"
LANGUAGES = {
    "as": ("asm", "Assamese"),
    "bn": ("ben", "Bengali"),
    "hi": ("hin", "Hindi"),
}
TRAINING_PAIRS = 100_000
ITERATIONS = 4
MODEL_VERSION = 3
MANUAL_WEIGHT = 3


def native_dictionary(pack):
    """(manifest, {word: count}, {(word, next): count}) of a native word-list pack directory."""
    manifest = json.loads((pack / "pack.json").read_text(encoding="utf-8"))
    options = manifest["dictionary"]
    counts = options.get("frequency_counts")
    if not counts:
        raise SystemExit(f"{pack}: the native list needs frequency_counts (exact word and pair counts)")
    data = json.loads((pack / counts).read_text(encoding="utf-8"))
    pairs = {(a, b): n for a, followers in data.get("bigrams", {}).items() for b, n in followers.items()}
    return manifest, data["words"], pairs


def english_words():
    """The bundled English word list: Aksharantar's mined pairs include English words written in
    Indic script (केस -> case); training on them teaches c for क and English spellings for native
    words (कैसे -> case), so pairs whose Latin side is an English word are left out of training.
    Returns the words and a digest of them (the trained model's cache key: English pairs or flags
    don't change the training)."""
    pack = default_packs() / "in.unsigned.dictionary.en"
    manifest = json.loads((pack / "pack.json").read_text(encoding="utf-8"))
    text = (pack / "words.combined").read_text(encoding="utf-8")
    words = set(read_combined(text, manifest["dictionary"]["frequency_scale"]))
    return words, hashlib.sha256("\n".join(sorted(words)).encode("utf-8")).hexdigest()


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


def provenance(tag, name, sources, native_manifest, zip_entry, offensive_entry, stats):
    native_files = "\n".join(f"  - `{f['path']}` sha256 `{f['sha256']}`" for f in native_manifest.get("files", []))
    aks = sources["aksharantar"]
    offensive_line = (f"- Offensive words (possibly_offensive): LDNOOBW `{offensive_entry['path']}` sha256 "
                      f"`{offensive_entry['sha256']}`, CC-BY-4.0, single words found in this list.\n") if offensive_entry else ""
    return f"""# Romanized {name} word list: provenance

Generated by `tools/build-romanized-dictionary.py {tag}` (Unsigned Labs keyboard repository).

## Inputs
- Native-script word and word-pair counts: pack `{native_manifest['id']}` {native_manifest['version']}
  ({native_manifest['license']}; {native_manifest['attribution']})
{native_files}
- Spelling model trained on {aks['name']} ({aks['repository']}, revision `{aks['revision']}`),
  file `{zip_entry['path']}` sha256 `{zip_entry['sha256']}`, splits {', '.join(aks['splits_used'])}.
  Sources used: {', '.join(aks['sources_used'])}. Licence: {aks['license']}
  Left out: {'; '.join(f'{k}: {v}' for k, v in aks['sources_excluded'].items())}
  Citation: {aks['citation']}
{offensive_line}
## Licence
The word list is adapted from the works above ({native_manifest['license']} AND CC-BY-4.0), with
attribution to the native list's sources and to AI4Bharat's Aksharantar (CC BY 4.0 for its
manually collected pairs, CC0 for the rest).

## Contents
{stats['natives']} native words spelled, {stats['words']} Latin spellings, {stats['pairs']} word pairs,
{stats['offensive']} flagged offensive.
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("tag", choices=sorted(LANGUAGES))
    parser.add_argument("--downloads", type=Path, required=True, help="directory for the pinned inputs")
    parser.add_argument("--pack-dir", type=Path)
    parser.add_argument("--corpora", type=Path, default=CORPORA, help="lockfile of the offensive-word lists")
    parser.add_argument("--native", type=Path, help="native word-list pack to spell (default: in.unsigned.dictionary.<tag>)")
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
    cache = args.downloads / "cache"
    corpora = json.loads(args.corpora.read_text(encoding="utf-8"))
    offensive_entry = corpora["ldnoobw"]["files"].get(args.tag)
    offensive = set()
    if offensive_entry:
        path = pinned(offensive_entry, offensive_entry["url"], args.downloads / "ldnoobw" / offensive_entry["path"], args.offline, args.corpora)
        offensive = {w.strip().lower() for w in path.read_text(encoding="utf-8").splitlines() if w.strip() and " " not in w.strip()}

    native_pack = args.native or default_packs() / f"in.unsigned.dictionary.{args.tag}"
    native_manifest, native_counts, native_pairs = native_dictionary(native_pack)
    allowed = set(aks["sources_used"])
    english, english_digest = english_words()
    model = train(zip_path, language, allowed, aks["splits_used"], cache, zip_entry["sha256"], english, english_digest)
    # Pairs people typed (AK-*) are attested as they are; mined pairs and Wikidata name labels
    # only when the model finds them plausible (romanized.spellings).
    attested, mined, labels = {}, {}, {}
    for split in aks["splits_used"]:
        for native, latin, source in romanized.read_aksharantar(zip_path, language, split, allowed, with_source=True):
            if native in native_counts:
                kind = attested if source.startswith("AK-") else labels if source == "Wikidata" else mined
                kind.setdefault(native, []).append(latin)
    scheme = json.loads((default_packs() / f"in.unsigned.transliteration.{args.tag}" / "scheme.json").read_text(encoding="utf-8"))
    letters = romanized.consonant_letters(scheme, keys[args.tag])
    variants = {}
    words, canonical = romanized.romanized_words(
        model, native_counts, attested, limit_for=lambda rank: 3 if rank < 10_000 else 2, mined=mined,
        labels=labels, allowed=letters, avoid=english, preserve_best=True, variants=variants)
    bigrams = romanized.project_pairs(native_pairs, canonical, variants=variants)

    # The Latin list of a native list that extends another extends that one's Latin list.
    native_id = native_manifest["id"]
    base = native_manifest["dictionary"].get("extends")
    pack_id = f"{base}.latin{native_id[len(base):]}" if base else f"{native_id}.latin"
    extends = f"{base}.latin" if base else None
    pack_dir = args.pack_dir or (extra_packs() if base else default_packs()) / pack_id
    pack_dir.mkdir(parents=True, exist_ok=True)
    manifest_path = pack_dir / "pack.json"
    licence = " AND ".join(dict.fromkeys(native_manifest["license"].split(" AND ") + ["CC-BY-4.0"]))
    source_note = native_manifest["attribution"].split(". Shared under", 1)[0].split(". Details", 1)[0]
    head = {
        "format_version": 2, "id": pack_id, "kind": "dictionary", "version": pack_version(pack_id),
        "name": f"{name} (Latin) dictionary" + (" (Wikipedia)" if base else ""),
        "description": (f"Adds words from {name} Wikipedia, in English letters, to word suggestions." if base
                        else f"{name} words in English letters for suggestions and autocorrect."),
        "language": args.tag, "script": "Latn", "license": licence,
        "attribution": (f"Romanized {name} spellings by Unsigned Labs, adapted from: {source_note}; and a spelling model "
                        "trained on AI4Bharat Aksharantar (Madhani et al., CC BY 4.0 / CC0). Details: PROVENANCE.md."),
        "engine": {"abi": 1},
    }
    if extends:
        head["requires"] = [{"id": extends, "version": "^1.0.0"}]
    old = json.loads(manifest_path.read_text(encoding="utf-8")) if manifest_path.exists() else {}
    manifest_path.write_text(json.dumps(head | {"files": old.get("files", [])}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    flagged = offensive & set(words)
    text, scale = combined(words, f"{args.tag}-Latn", f"{name} (Latin) dictionary", offensive=flagged, bigrams=bigrams)
    stats = {"natives": len(canonical), "words": len(words), "pairs": sum(len(f) for f in bigrams.values()), "offensive": len(flagged)}
    notes = provenance(args.tag, name, sources, native_manifest, zip_entry, offensive_entry if flagged else None, stats)
    options = {"frequency_scale": scale, "spelling_key": keys[args.tag]}
    if extends:
        options["extends"] = extends
    update_pack(pack_dir, {"words.combined": text, "PROVENANCE.md": notes.encode("utf-8")}, dictionary=options)
    print(f"{pack_id}: {stats['words']} spellings of {stats['natives']} words, {stats['pairs']} pairs, "
          f"{stats['offensive']} offensive", file=sys.stderr)


if __name__ == "__main__":
    main()
