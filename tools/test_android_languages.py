import importlib.util
import json
import unittest
from pathlib import Path

TOOLS = Path(__file__).resolve().parent


def load_generator():
    spec = importlib.util.spec_from_file_location("generate_android_languages", TOOLS / "generate-android-languages.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


GEN = load_generator()


class AndroidLanguagesTests(unittest.TestCase):
    def test_lists_primary_languages_with_a_typing_style_by_english_name(self):
        entries = [
            {"language": "sd", "name": "Sindhi", "native_name": "سنڌي"},
            {"language": "sd-Deva", "name": "Sindhi (Devanagari)", "native_name": "सिन्धी", "transliteration": {"type": "indic"}},
            {"language": "mni", "name": "Manipuri (Meetei Mayek)", "short_name": "Manipuri", "native_name": "ꯃꯩꯇꯩꯂꯣꯟ", "layouts": [{"style": "native"}]},
            {"language": "as", "name": "Assamese", "native_name": "অসমীয়া", "bundled": True},
            {"language": "kha", "name": "Khasi", "native_name": "Ka Ktien Khasi", "latin_native": True},
            {"language": "ccp", "name": "Chakma", "native_name": "𑄌𑄋𑄴𑄟𑄳𑄦"},
        ]
        self.assertEqual(GEN.typed_languages(entries), {"sd", "mni", "as", "kha"})
        offered = GEN.offered_languages(entries)
        self.assertEqual([GEN.english_name(e) for e in offered], ["Assamese", "Khasi", "Manipuri", "Sindhi"])

    def test_refuses_a_code_two_languages_claim(self):
        entries = [
            {"language": "kok", "name": "Konkani", "native_name": "कोंकणी", "code_aliases": ["gom"], "layouts": [{"style": "inscript"}]},
            {"language": "gom", "name": "Goan Konkani", "native_name": "गोंयची कोंकणी", "transliteration": {"type": "indic"}},
        ]
        with self.assertRaisesRegex(ValueError, "gom"):
            GEN.offered_languages(entries)

    def test_kotlin_source_keeps_names_and_aliases_literal(self):
        source = GEN.kotlin_source([
            {"language": "or", "name": "Odia", "native_name": "ଓଡ଼ିଆ", "code_aliases": ["ory"], "search_aliases": ["oriya"]},
            {"language": "xx", "name": "Cost $5 \"quoted\"", "native_name": "x"},
        ])
        self.assertIn('IndianLanguage("or", "Odia", "ଓଡ଼ିଆ", codeAliases = setOf("ory"), searchAliases = listOf("oriya")),', source)
        self.assertIn('IndianLanguage("xx", "Cost \\$5 \\"quoted\\"", "x"),', source)

    def test_json_list_gives_codes_with_aliases_for_the_web_and_extension(self):
        entries = [{"language": "kok", "name": "Konkani", "native_name": "कोंकणी", "code_aliases": ["gom"], "search_aliases": ["konkni"]}]
        self.assertEqual(
            json.loads(GEN.json_list(entries)),
            [{"code": "kok", "name": "Konkani", "native_name": "कोंकणी", "codes": ["kok", "gom"], "search": ["konkni"]}],
        )

    def test_every_script_variant_has_an_entry_for_its_language(self):
        entries = json.loads(GEN.LANGUAGES.read_text(encoding="utf-8"))["languages"]
        primaries = {e["language"] for e in entries if e["language"] == GEN.primary(e["language"])}
        self.assertEqual({GEN.primary(e["language"]) for e in entries} - primaries, set())


if __name__ == "__main__":
    unittest.main()
