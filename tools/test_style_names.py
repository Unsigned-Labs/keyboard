"""Typing style names (tools/style_names.py, docs/packs.md "Typing style names"). No pack data."""
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import style_names  # noqa: E402

NAMES = {"hi": "Hindi", "ks-Deva": "Kashmiri (Devanagari)", "mni": "Manipuri (Meetei Mayek)", "en": "English"}


def style(pack_id, language, script, name, transliteration=None):
    method = {"name": name, "layout": "in.unsigned.layout.qwerty"}
    if transliteration:
        method["transliteration"] = transliteration
    return {"id": pack_id, "kind": "input_method", "name": name, "language": language, "script": script,
            "input_method": method}


class StyleNameTests(unittest.TestCase):
    def test_language_then_way_with_the_script_of_a_many_script_language(self):
        self.assertEqual(style_names.style_name("Hindi", "Phonetic"), "Hindi · Phonetic")
        self.assertEqual(style_names.style_name("Kashmiri (Devanagari)", "Phonetic"), "Kashmiri · Phonetic (Devanagari)")
        self.assertEqual(style_names.style_name("Manipuri (Meetei Mayek)", "English letters"), "Manipuri · English letters")
        self.assertEqual(style_names.layout_name("Hindi", "InScript"), "Hindi · InScript layout")
        with self.assertRaises(ValueError):
            style_names.style_name("Hindi", "InScript2")

    def test_the_way_matches_what_the_style_does(self):
        ok = [
            style("a", "hi", "Deva", "Hindi · Phonetic", "in.unsigned.transliteration.hi"),
            style("b", "hi", "Latn", "Hindi · English letters"),
            style("c", "hi", "Deva", "Hindi · InScript"),
            style("d", "ks-Deva", "Deva", "Kashmiri · Phonetic (Devanagari)", "x"),
            style("e", "en", "Latn", "English · Letters"),
        ]
        for manifest in ok:
            self.assertIsNone(style_names.name_problem(manifest, NAMES), manifest["id"])
        wrong = [
            style("f", "hi", "Deva", "Hindi InScript (m17n touch)"),
            style("g", "hi", "Deva", "हिन्दी (फ़ोनेटिक)", "x"),
            style("h", "hi", "Deva", "Hindi · Letters", "x"),
            style("i", "hi", "Latn", "Hindi · Phonetic"),
        ]
        for manifest in wrong:
            self.assertIsNotNone(style_names.name_problem(manifest, NAMES), manifest["id"])
        different = style("j", "hi", "Deva", "Hindi · Letters")
        different["input_method"]["name"] = "Hindi letters"
        self.assertIn("differs", style_names.name_problem(different, NAMES))

    def test_language_layouts_end_in_layout_and_neutral_ones_keep_their_names(self):
        self.assertIsNone(style_names.layout_problem({"id": "l", "name": "Hindi · Compact layout", "language": "hi"}, NAMES))
        self.assertIsNotNone(style_names.layout_problem({"id": "l", "name": "Hindi compact (Unsigned 8-column)", "language": "hi"}, NAMES))
        self.assertIsNone(style_names.layout_problem({"id": "q", "name": "QWERTY"}, NAMES))


if __name__ == "__main__":
    unittest.main()
