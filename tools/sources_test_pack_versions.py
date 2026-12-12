"""Every pack in $UNSIGNED_PACK_SOURCES (default/ and extras/) carries the version recorded for it
in tools/data/pack-versions.json, and every touch layout style reads its language's word list.
Run with `python3 -m unittest discover -s tools -p 'sources_test*.py'`."""
import json
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
from packfiles import PACK_VERSIONS, default_packs, extra_packs, pack_version  # noqa: E402

# Translation and voice models carry the model's own release, from their models.json.
MODEL_KINDS = {"translation_model", "speech_model"}


def manifests():
    for root in (default_packs(), extra_packs()):
        for path in sorted(root.glob("*/pack.json")):
            yield json.loads(path.read_text(encoding="utf-8"))


class PackVersionTests(unittest.TestCase):
    def setUp(self):
        self.packs = {m["id"]: m for m in manifests()}

    def test_every_pack_has_its_recorded_version(self):
        wrong = {i: m["version"] for i, m in self.packs.items()
                 if m["kind"] not in MODEL_KINDS and m["version"] != pack_version(i)}
        self.assertEqual(wrong, {})

    def test_the_table_names_only_packs_that_exist(self):
        listed = json.loads(PACK_VERSIONS.read_text(encoding="utf-8"))["packs"]
        self.assertEqual(sorted(set(listed) - set(self.packs)), [])

    def test_touch_layout_styles_read_their_languages_word_list(self):
        # A style typing native letters on its own layout suggests from the word list the
        # language's bundled native style reads.
        missing = []
        for pack_id, m in self.packs.items():
            im = m.get("input_method") or {}
            if m["kind"] != "input_method" or "transliteration" in im or im.get("layout") == "in.unsigned.layout.qwerty":
                continue
            native = self.packs.get(f"in.unsigned.input.{m['language']}.native", {})
            dictionary = (native.get("input_method") or {}).get("dictionary")
            if dictionary and im.get("dictionary") != dictionary:
                missing.append(pack_id)
            if dictionary:
                entry = next((r for r in m["requires"] if r["id"] == dictionary), None)
                if entry is None or not entry.get("optional"):
                    missing.append(pack_id)
        self.assertEqual(sorted(set(missing)), [])


if __name__ == "__main__":
    unittest.main()
