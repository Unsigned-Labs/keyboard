"""Word splitting of tools/build-dictionary.py (shared with build-corpus-dictionary.py) and its
optional Wikipedia list. Synthetic text only: made-up lines and counts, no language data."""
import bz2
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
from packfiles import read_combined  # noqa: E402

BUILDER = Path(__file__).with_name("build-dictionary.py")
spec = importlib.util.spec_from_file_location("build_dictionary", BUILDER)
builder = importlib.util.module_from_spec(spec)
spec.loader.exec_module(builder)


class WordSplittingTests(unittest.TestCase):
    def count(self, tag, data, suffix):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / ("corpus" + suffix)
            path.write_bytes(data)
            return builder.count_words(tag, path)

    def test_near_tied_source_counts_are_preserved_exactly(self):
        words = self.count("as", json.dumps([["নদী", 1000], ["কথা", 999]]).encode(), ".json")
        self.assertEqual(words, {"নদী": 1000, "কথা": 999})

    def test_dump_merges_internal_markers_but_not_quotation_marks(self):
        line = "'নহ’ব' ‘নহʼব’ নহ'ব 'হয়' হ’য় '\n"
        words = self.count("as", bz2.compress((line * 5).encode()), ".bz2")
        self.assertEqual(words, {"নহ'ব": 15, "হয়": 5, "হ'য়": 5})

    def test_cached_counts_require_assamese_letters_around_markers(self):
        counts = [["নহ’লে", 3], ["নহʼলে", 3], ["নহ'লে", 3], ["’নহলে", 99],
                  ["নহলেʼ", 99], ["নহ’’লে", 99], ["নহ’abc", 99], ["নহ’১", 99]]
        self.assertEqual(self.count("as", json.dumps(counts).encode(), ".json"), {"নহ'লে": 9})

    def test_other_dictionaries_do_not_apply_assamese_markers(self):
        counts = [["নহ’লে", 20], ["নহʼলে", 20], ["নহ'লে", 20], ["নদী", 20]]
        self.assertEqual(self.count("bn", json.dumps(counts).encode(), ".json"), {"নদী": 20})


class WikipediaListTests(unittest.TestCase):
    def test_writes_a_share_alike_list_extending_the_bundled_one(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            sources = tmp / "sources"
            (sources / "default").mkdir(parents=True)
            (sources / "default" / "catalog.json").write_text("{}")
            (sources / "extras").mkdir()
            dump = tmp / "dl" / "wikipedia" / "bnwiki-test.xml.bz2"
            dump.parent.mkdir(parents=True)
            dump.write_bytes(bz2.compress(("নদী কথা নদী কথা. কথা নদী\n" * 5).encode()))
            lock = tmp / "lock.json"
            lock.write_text(json.dumps({"wikipedia": {"files": {"bn": {
                "url": "https://example.invalid/bnwiki-test.xml.bz2", "path": dump.name, "size": dump.stat().st_size,
                "sha256": hashlib.sha256(dump.read_bytes()).hexdigest()}}}}))
            env = dict(os.environ, UNSIGNED_PACK_SOURCES=str(sources), PYTHONDONTWRITEBYTECODE="1")
            result = subprocess.run([sys.executable, str(BUILDER), "bn", "--downloads", str(tmp / "dl"), "--offline",
                                     "--sources", str(lock)], env=env, capture_output=True, text=True)
            self.assertEqual(result.returncode, 0, result.stderr)
            pack = sources / "extras" / "in.unsigned.dictionary.bn.wikipedia"
            manifest = json.loads((pack / "pack.json").read_text(encoding="utf-8"))
            self.assertEqual((manifest["id"], manifest["license"]), ("in.unsigned.dictionary.bn.wikipedia", "CC-BY-SA-4.0"))
            self.assertEqual(manifest["dictionary"]["extends"], "in.unsigned.dictionary.bn")
            self.assertEqual(manifest["requires"], [{"id": "in.unsigned.dictionary.bn", "version": "^1.0.0"}])
            counts = json.loads((pack / "frequency-counts.json").read_text(encoding="utf-8"))
            self.assertEqual(counts["words"], {"নদী": 15, "কথা": 15})
            # Only space-separated neighbours are pairs: per line নদী কথা x2, কথা নদী x2; the full
            # stop keeps কথা. কথা from being one.
            self.assertEqual(counts["bigrams"], {"নদী": {"কথা": 10}, "কথা": {"নদী": 10}})
            self.assertNotIn("কথা", counts["bigrams"]["কথা"])
            text = (pack / "words.combined").read_text(encoding="utf-8")
            self.assertEqual(set(read_combined(text, manifest["dictionary"]["frequency_scale"])), {"নদী", "কথা"})


if __name__ == "__main__":
    unittest.main()
