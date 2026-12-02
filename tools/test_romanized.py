"""Romanized word list generator (tools/romanized.py, tools/build-romanized-dictionary.py).

Synthetic fixtures only: made-up Devanagari letter combinations and their Latin spellings, a
two-line "dump", a five-word "English" list. No language data.
"""

import bz2
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import romanized  # noqa: E402
from packfiles import read_combined  # noqa: E402

GENERATOR = Path(__file__).with_name("build-romanized-dictionary.py")

# Made-up words: क=k, म=m, ल=l, each followed by an inherent "a" unless it ends the word.
PAIRS = [("कम", "kam"), ("मल", "mal"), ("लक", "lak"), ("कलम", "kalam"), ("मकल", "makal"), ("लमक", "lamak")]


class ModelTests(unittest.TestCase):
    def test_learned_spellings_combine_for_an_unseen_word(self):
        model = romanized.Model.train(PAIRS * 3, iterations=4)
        self.assertEqual(model.romanize("लम", n=1)[0][0], "lam")
        self.assertEqual(model.romanize("ममक", n=1)[0][0], "mamak")

    def test_unknown_characters_give_no_spelling(self):
        model = romanized.Model.train(PAIRS, iterations=2)
        self.assertEqual(model.romanize("कज"), [])

    def test_a_model_survives_saving(self):
        model = romanized.Model.train(PAIRS, iterations=2)
        again = romanized.Model.from_json(json.loads(json.dumps(model.to_json(), ensure_ascii=False)))
        self.assertEqual(again.romanize("लम", n=3), model.romanize("लम", n=3))

    def test_consonant_letters_limit_spellings_to_the_scheme_and_key_equivalents(self):
        # Two spellings for क in the data: k (native) and c (loan words).
        model = romanized.Model.train([("कम", "kam"), ("कम", "cam"), ("कम", "cam"), ("मक", "mak")], iterations=3)
        self.assertEqual(model.romanize("कम", n=1)[0][0], "cam")
        letters = romanized.consonant_letters({"consonants": {"क": ["k", "K"], "म": ["m"], "क़": ["q"]}},
                                              {"rules": [["q", "k"]]})
        self.assertEqual(letters, {"क": {"k", "q"}, "म": {"m"}, "क़": {"q", "k"}})
        limited = [s for s, _ in model.romanize("कम", n=5, allowed=letters)]
        self.assertEqual(limited[0], "kam")
        self.assertEqual([s for s in limited if s.startswith("c")], [])


class WordListTests(unittest.TestCase):
    def test_attested_spellings_lead_and_model_spellings_fill_up(self):
        model = romanized.Model([{("क",): {"k": 1}, ("म",): {"ma": 3, "m": 1}}, {}, {}, {}])
        self.assertEqual(model.romanize("कम", n=2), [("kma", 0.75), ("km", 0.25)])
        shares = romanized.spellings(model, "कम", attested=["kom"], keep=0.2, limit=3)
        # 0.7 for the attested one; the guesses share 0.3 as 3:1.
        self.assertEqual({k: round(v, 4) for k, v in shares.items()}, {"kom": 0.7, "kma": 0.225, "km": 0.075})
        self.assertEqual(romanized.spellings(model, "कम", attested=["kom", "kma"], limit=2), {"kom": 0.5, "kma": 0.5})
        self.assertEqual(romanized.spellings(model, "कम", keep=0.5, limit=3), {"kma": 1.0})

    def test_attested_spellings_the_model_finds_implausible_are_left_out(self):
        # A name label paired with the wrong word (को -> "haque"): the model reads क as k only,
        # so the mined spelling scores 0 against the best guess and must not lead the list.
        model = romanized.Model([{("क",): {"k": 1}, ("म",): {"ma": 3, "m": 1}}, {}, {}, {}])
        self.assertEqual(romanized.spellings(model, "कम", mined=["haque"], keep=0.2, limit=3),
                         {"kma": 0.75, "km": 0.25})
        # A rare-but-possible mined spelling (km scores 1/3 of the best) still counts as attested.
        shares = romanized.spellings(model, "कम", mined=["km"], keep=0.5, limit=2)
        self.assertEqual({k: round(v, 6) for k, v in shares.items()}, {"km": 0.7, "kma": 0.3})
        # Spellings people typed are kept whatever the model thinks of them.
        shares = romanized.spellings(model, "कम", attested=["haque"], keep=0.5, limit=2)
        self.assertEqual({k: round(v, 6) for k, v in shares.items()}, {"haque": 0.7, "kma": 0.3})

    def test_name_labels_need_a_spelling_the_model_finds_likely(self):
        # Wikidata name labels pair common words with surnames (को -> "haque") that the model,
        # trained on those same labels, still reads at a few thousandths of its best guess.
        model = romanized.Model([{("क",): {"k": 1}, ("म",): {"ma": 97, "m": 2, "mu": 1}}, {}, {}, {}])
        self.assertEqual(romanized.spellings(model, "कम", labels=["kmu"], keep=0.5, limit=2), {"kma": 1.0})
        # The same rare spelling from a mined sentence pair is still taken.
        shares = romanized.spellings(model, "कम", mined=["kmu"], keep=0.5, limit=2)
        self.assertEqual({k: round(v, 6) for k, v in shares.items()}, {"kmu": 0.7, "kma": 0.3})
        # A label the model reads as a likely spelling of the word counts as attested.
        model = romanized.Model([{("क",): {"k": 1}, ("म",): {"ma": 3, "m": 1}}, {}, {}, {}])
        shares = romanized.spellings(model, "कम", labels=["km"], keep=0.5, limit=2)
        self.assertEqual({k: round(v, 6) for k, v in shares.items()}, {"km": 0.7, "kma": 0.3})

    def test_leaving_out_english_guesses_never_reaches_for_unlikely_ones(self):
        # मैं: the model's likely spellings main/man/men are English words; the next guess "mn"
        # is one the model barely believes in, so the best guess stays despite being English.
        model = romanized.Model([{("क",): {"k": 1}, ("म",): {"ma": 85, "mi": 12, "m": 3}}, {}, {}, {}])
        self.assertEqual(romanized.spellings(model, "कम", avoid={"kma", "kmi"}), {"kma": 1.0})
        # A less likely but still plausible spelling that is not English replaces the English one,
        # and the unlikely one stays out.
        self.assertEqual(romanized.spellings(model, "कम", avoid={"kma"}), {"kmi": 1.0})

    def test_best_native_reading_is_not_lost_to_an_english_homograph(self):
        model = romanized.Model([{("क",): {"k": 1}, ("म",): {"ma": 85, "mi": 12, "m": 3}}, {}, {}, {}])
        self.assertEqual(romanized.spellings(model, "कम", avoid={"kma"}, preserve_best=True), {"kma": 1.0})

    def test_model_scores_a_spelling_over_all_its_splits(self):
        model = romanized.Model([{("क",): {"k": 1, "ka": 1}, ("म",): {"a": 1, "ma": 1}}, {}, {}, {}])
        # "kama" only splits as ka+ma (0.5 x 0.5); "ka" only as k+a (no empty chunk for म).
        self.assertEqual(model.score("कम", "kama"), 0.25)
        self.assertEqual(model.score("कम", "ka"), 0.25)
        self.assertEqual(model.score("कम", "xyz"), 0.0)

    def test_the_common_spelling_also_gets_a_short_vowel_variant(self):
        shares = romanized.with_short_vowels({"aapuni": 0.8, "apooni": 0.2})
        self.assertEqual({k: round(v, 6) for k, v in shares.items()}, {"aapuni": 0.48, "apuni": 0.32, "apooni": 0.2})
        self.assertEqual(romanized.with_short_vowels({"khana": 0.9, "khaana": 0.1}), {"khana": 0.9, "khaana": 0.1})
        self.assertEqual(romanized.with_short_vowels({"aaru": 0.6, "aru": 0.4}), {"aaru": 0.6, "aru": 0.4})

    def test_word_counts_add_up_over_native_words(self):
        model = romanized.Model([{("क",): {"k": 1}, ("म",): {"a": 1}, ("ल",): {"a": 1}}, {}, {}, {}])
        words, canonical = romanized.romanized_words(model, {"कम": 30, "कल": 10}, {})
        self.assertEqual(words, {"ka": 40})
        self.assertEqual(canonical, {"कम": "ka", "कल": "ka"})

    def test_native_pairs_map_onto_the_common_spellings(self):
        pairs = {("कम", "मल"): 5, ("कम", "लक"): 9, ("मल", "लक"): 2, ("कम", "unknown"): 50}
        canonical = {"कम": "kam", "मल": "mal", "लक": "lak"}
        self.assertEqual(romanized.project_pairs(pairs, canonical), {"kam": {"lak": 9, "mal": 5}, "mal": {"lak": 2}})
        self.assertEqual(romanized.project_pairs(pairs, canonical, per_word=1, total=1), {"kam": {"lak": 9}})

    def test_valid_previous_spellings_keep_the_same_next_words(self):
        pairs = {("कम", "मल"): 20, ("कम", "लक"): 10}
        canonical = {"कम": "kam", "मल": "mal", "लक": "lak"}
        variants = {"कम": {"kam": 0.7, "kom": 0.3}}
        self.assertEqual(romanized.project_pairs(pairs, canonical, variants=variants),
                         {"kam": {"mal": 14, "lak": 7}, "kom": {"mal": 6, "lak": 3}})

    def test_only_words_with_nothing_but_spaces_between_them_are_pairs(self):
        lines = ["kam mal, lak mal\n", "kam  mal xyz kam\n"]
        counts = romanized.count_pairs(lines, re.compile("[a-z]+"), lambda w: w, {"kam", "mal", "lak"})
        self.assertEqual(counts, {("kam", "mal"): 2, ("lak", "mal"): 1})


def write_zip(path, files):
    with zipfile.ZipFile(path, "w") as z:
        for name, data in files.items():
            z.writestr(name, data)


def entry(path):
    data = path.read_bytes()
    return {"path": path.name, "size": len(data), "sha256": hashlib.sha256(data).hexdigest()}


class GeneratorTests(unittest.TestCase):
    def build(self, tmp, extra_native=False):
        """Runs the generator on a synthetic Hindi setup; returns (result, sources dir)."""
        sources = tmp / "sources"
        packs = [
            ("default", "in.unsigned.dictionary.hi", {"dictionary": {"frequency_scale": 0.05, "frequency_counts": "frequency-counts.json"}},
             {"words.combined": "dictionary=main:hi\n word=कम,f=1\n word=मल,f=1\n word=लक,f=1\n",
              "frequency-counts.json": json.dumps({"words": {"कम": 300, "मल": 200, "लक": 100},
                                                   "bigrams": {"कम": {"मल": 2, "लक": 1}, "मल": {"कम": 1}}})}),
            ("default", "in.unsigned.transliteration.hi", {}, {"scheme.json": json.dumps({"consonants": {"क": ["k"], "म": ["m"], "ल": ["l"]}})}),
            ("default", "in.unsigned.dictionary.en", {"dictionary": {"frequency_scale": 0.05}},
             {"words.combined": "dictionary=main:en\n word=lam,f=10\n"}),
        ]
        if extra_native:
            packs.append(("extras", "in.unsigned.dictionary.hi.wikipedia",
                          {"license": "CC-BY-SA-4.0", "name": "Hindi dictionary (Wikipedia)",
                           "dictionary": {"frequency_scale": 0.05, "frequency_counts": "frequency-counts.json",
                                          "extends": "in.unsigned.dictionary.hi"}},
                          {"words.combined": "dictionary=main:hi\n word=लक,f=1\n",
                           "frequency-counts.json": json.dumps({"words": {"लक": 50}, "bigrams": {"लक": {"लक": 3}}})}))
        for group, pack, manifest, files in packs:
            directory = sources / group / pack
            directory.mkdir(parents=True)
            for name, text in files.items():
                (directory / name).write_text(text, encoding="utf-8")
            (directory / "pack.json").write_text(json.dumps({
                "id": pack, "version": "1.0.0", "license": "MIT", "attribution": "fixture", "name": "fixture",
                "files": [entry(directory / name) for name in files]} | manifest, ensure_ascii=False), encoding="utf-8")
        (sources / "default" / "catalog.json").write_text("{}")
        downloads = tmp / "downloads"
        (downloads / "aksharantar").mkdir(parents=True)
        (downloads / "ldnoobw").mkdir()
        records = [{"native word": n, "english word": l, "source": "IndicCorp"} for n, l in PAIRS * 3]
        records += [{"native word": "लम", "english word": "lam", "source": "IndicCorp"},  # an English word: not trained on
                    {"native word": "कम", "english word": "kaam", "source": "Dakshina"},  # excluded source
                    # A mined name label paired with the wrong word, too long to align (not learned).
                    {"native word": "लक", "english word": "haquehaque", "source": "IndicCorp"}]
        write_zip(downloads / "aksharantar" / "hin.zip", {
            "hin_train.json": "".join(json.dumps(r, ensure_ascii=False) + "\n" for r in records),
            "hin_valid.json": json.dumps({"native word": "मल", "english word": "maal", "source": "AK-Freq"}, ensure_ascii=False) + "\n"})
        offensive = downloads / "ldnoobw" / "hi"
        offensive.write_text("maal\ntwo words\nnotaword\n", encoding="utf-8")
        lock = tmp / "sources.json"
        lock.write_text(json.dumps({
            "aksharantar": {"name": "Aksharantar", "repository": "https://example.invalid/aks", "revision": "r1",
                            "citation": "c", "license": "l", "sources_used": ["IndicCorp", "AK-Freq"],
                            "sources_excluded": {"Dakshina": "share-alike"}, "splits_used": ["train", "valid"],
                            "files": {"hi": entry(downloads / "aksharantar" / "hin.zip") | {"path": "hin.zip"}}},
        }, ensure_ascii=False))
        corpora_lock = tmp / "corpora.json"
        corpora_lock.write_text(json.dumps({"ldnoobw": {"files": {"hi": entry(offensive) | {"url": "https://example.invalid/hi"}}}}))
        env = dict(os.environ, UNSIGNED_PACK_SOURCES=str(sources), PYTHONDONTWRITEBYTECODE="1")
        command = [sys.executable, str(GENERATOR), "hi", "--downloads", str(downloads), "--offline",
                   "--sources", str(lock), "--corpora", str(corpora_lock)]
        if extra_native:
            command += ["--native", str(sources / "extras" / "in.unsigned.dictionary.hi.wikipedia")]
        return subprocess.run(command, env=env, capture_output=True, text=True), sources

    def test_builds_a_romanized_pack_from_pinned_inputs(self):
        with tempfile.TemporaryDirectory() as tmp:
            result, sources = self.build(Path(tmp))
            self.assertEqual(result.returncode, 0, result.stderr)
            out = sources / "default" / "in.unsigned.dictionary.hi.latin"
            manifest = json.loads((out / "pack.json").read_text(encoding="utf-8"))
            self.assertEqual(manifest["id"], "in.unsigned.dictionary.hi.latin")
            # The licence follows the native list's (MIT in the fixture) plus Aksharantar's.
            self.assertEqual((manifest["language"], manifest["script"], manifest["license"]), ("hi", "Latn", "MIT AND CC-BY-4.0"))
            self.assertEqual(manifest["dictionary"]["spelling_key"]["rules"][0], ["ee", "i"])
            self.assertNotIn("extends", manifest["dictionary"])
            self.assertEqual(sorted(f["path"] for f in manifest["files"]), ["PROVENANCE.md", "words.combined"])
            text = (out / "words.combined").read_text(encoding="utf-8")
            words = read_combined(text, manifest["dictionary"]["frequency_scale"])
            # Attested spellings: kam (कम), mal and maal (मल), lak (लक); not the Dakshina "kaam".
            self.assertIn("kam", words)
            self.assertIn("maal", words)
            self.assertNotIn("kaam", words)
            # A mined pair the model cannot read as the word is not taken as its spelling.
            self.assertNotIn("haquehaque", words)
            self.assertGreater(words["kam"], words["lak"])
            # Pairs come from the native list's counts: कम मल twice, कम लक once, मल कम once.
            self.assertIn(" word=kam,f=255\n  bigram=mal,", text)
            # A word of the LDNOOBW Hindi list is flagged; multi-word entries are not words.
            self.assertIn(" word=maal,f=", text)
            self.assertRegex(text, r" word=maal,f=\d+,possibly_offensive=true\n")
            self.assertNotRegex(text, r" word=kam,f=\d+,possibly_offensive")
            provenance = (out / "PROVENANCE.md").read_text(encoding="utf-8")
            self.assertIn("Dakshina: share-alike", provenance)
            self.assertIn("LDNOOBW", provenance)

    def test_latin_list_of_an_extending_native_list_extends_the_latin_list(self):
        with tempfile.TemporaryDirectory() as tmp:
            result, sources = self.build(Path(tmp), extra_native=True)
            self.assertEqual(result.returncode, 0, result.stderr)
            # Optional like its native list: written to extras/, outside the default bundle.
            out = sources / "extras" / "in.unsigned.dictionary.hi.latin.wikipedia"
            manifest = json.loads((out / "pack.json").read_text(encoding="utf-8"))
            self.assertEqual(manifest["license"], "CC-BY-SA-4.0 AND CC-BY-4.0")
            self.assertEqual(manifest["dictionary"]["extends"], "in.unsigned.dictionary.hi.latin")
            self.assertEqual(manifest["requires"], [{"id": "in.unsigned.dictionary.hi.latin", "version": "^1.0.0"}])
            text = (out / "words.combined").read_text(encoding="utf-8")
            # Only spellings of the extending list's word लक (the attested lak first), none of कम/मल.
            words = read_combined(text, manifest["dictionary"]["frequency_scale"])
            self.assertEqual(max(words, key=words.get), "lak")
            self.assertFalse({"kam", "mal", "maal"} & set(words))
            self.assertIn("  bigram=lak,", text)

    def test_refuses_an_input_that_does_not_match_its_pin(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            (tmp / "default").mkdir()
            (tmp / "default" / "catalog.json").write_text("{}")
            (tmp / "dl" / "aksharantar").mkdir(parents=True)
            (tmp / "dl" / "aksharantar" / "hin.zip").write_bytes(b"not the pinned file")
            lock = tmp / "sources.json"
            lock.write_text(json.dumps({"aksharantar": {"repository": "https://example.invalid", "revision": "r",
                                                        "files": {"hi": {"path": "hin.zip", "size": 1, "sha256": "0" * 64}}},
                                        "wikipedia": {"files": {}}}))
            env = dict(os.environ, UNSIGNED_PACK_SOURCES=str(tmp), PYTHONDONTWRITEBYTECODE="1")
            result = subprocess.run([sys.executable, str(GENERATOR), "hi", "--downloads", str(tmp / "dl"), "--offline",
                                     "--sources", str(lock)], env=env, capture_output=True, text=True)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("does not match the size/SHA-256 pinned in", result.stderr)


if __name__ == "__main__":
    unittest.main()
