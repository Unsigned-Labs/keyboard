import bz2
import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
from packfiles import read_combined  # noqa: E402

BUILDER = Path(__file__).with_name("build-dictionary.py")


class AssameseDictionaryTests(unittest.TestCase):
    def build(self, tag, data, suffix):
        """Runs the builder on a copy of the bundled pack and reads the word list back."""
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / ("corpus" + suffix)
            path.write_bytes(data)
            pack = Path(tmp) / "pack"
            pack.mkdir()
            # A synthetic manifest for the builder to fill (not a real pack).
            (pack / "pack.json").write_text(json.dumps({
                "format_version": 2, "id": f"org.example.dictionary.{tag}", "kind": "dictionary", "version": "1.0.0",
                "name": "Fixture", "language": tag, "script": "Beng", "license": "MIT", "attribution": "fixture",
                "engine": {"abi": 1}}))
            subprocess.run([sys.executable, str(BUILDER), tag, str(path), "--pack-dir", str(pack)],
                           capture_output=True, text=True, check=True)
            manifest = json.loads((pack / "pack.json").read_text(encoding="utf-8"))
            text = (pack / "words.combined").read_text(encoding="utf-8")
            self.assertEqual(sorted(f["path"] for f in manifest["files"]), ["frequency-counts.json", "words.combined"])
            counts = json.loads((pack / manifest["dictionary"]["frequency_counts"]).read_text())["words"]
            self.assertEqual(set(read_combined(text, manifest["dictionary"]["frequency_scale"])), set(counts))
            return counts

    def test_near_tied_source_counts_are_preserved_exactly(self):
        words = self.build("as", json.dumps([["নদী", 1000], ["কথা", 999]]).encode(), ".json")
        self.assertEqual(words, {"নদী": 1000, "কথা": 999})

    def test_dump_merges_internal_markers_but_not_quotation_marks(self):
        line = "'নহ’ব' ‘নহʼব’ নহ'ব 'হয়' হ’য় '\n"
        words = self.build("as", bz2.compress((line * 5).encode()), ".bz2")
        # The most frequent word gets f=255; the others keep their ratio to it (15:5).
        self.assertEqual(words, {"নহ'ব": 15, "হয়": 5, "হ'য়": 5})

    def test_cached_counts_require_assamese_letters_around_markers(self):
        counts = [["নহ’লে", 3], ["নহʼলে", 3], ["নহ'লে", 3], ["’নহলে", 99],
                  ["নহলেʼ", 99], ["নহ’’লে", 99], ["নহ’abc", 99], ["নহ’১", 99]]
        words = self.build("as", json.dumps(counts).encode(), ".json")
        self.assertEqual(words, {"নহ'লে": 9})

    def test_other_dictionaries_do_not_apply_assamese_markers(self):
        counts = [["নহ’লে", 20], ["নহʼলে", 20], ["নহ'লে", 20], ["নদী", 20]]
        self.assertEqual(self.build("bn", json.dumps(counts).encode(), ".json"), {"নদী": 20})


if __name__ == "__main__":
    unittest.main()
