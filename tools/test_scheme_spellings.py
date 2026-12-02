"""tools/build-scheme-spellings.py on a synthetic transform and scheme (no real CLDR files or packs)."""
import importlib.util
import unittest
from pathlib import Path

spec = importlib.util.spec_from_file_location("build_scheme_spellings", Path(__file__).with_name("build-scheme-spellings.py"))
builder = importlib.util.module_from_spec(spec)
spec.loader.exec_module(builder)

TO_INTER = """<tRule>
# toy Devanagari-InterIndic
क→\\uE015;
व→\\uE035;
भ→\\uE02D;
श→\\uE036;
ा→\\uE03E;
ो→\\uE04B;
्→\\uE04D;
ँ→\\uE001;
</tRule>"""

TO_LATIN = """<tRule>
$chandrabindu=\\uE001;
$ka=\\uE015;
$bha=\\uE02D;
$va=\\uE035;
$sha=\\uE036;
$aa=\\uE03E;
$o=\\uE04B;
$virama=\\uE04D;
# w←vowel→ is a comment, not a rule
$chandrabindu→m̐;
$ka$virama}$ha→k'';
$ka$virama→k;
$ka→ka;
$bha$virama→bh;
$va$virama→v;
$sha$virama→ś;
$aa→ā;
$o→o;
</tRule>"""


def scheme():
    return {
        "consonants": {"क": ["k"], "भ": ["v", "bh"], "व": ["w"], "श": ["sh"]},
        "vowels": {}, "vowel_marks": {"": ["o"], "ा": ["aa"], "ो": ["O"]},
        "special_char": {"ँ": ["*"]}, "digits": {},
        "exceptions": {"special_combinations": {}, "joined_consonants_before": {}, "joined_consonants_after": {},
                       "explicit_holonto": "्"},
    }


def build(extra=None):
    cldr = builder.Cldr(builder.rules_of(TO_INTER), builder.rules_of(TO_LATIN))
    extra = extra or {"loose": {}, "optional_signs": {}, "exclude": {}}
    return builder.build("hi", scheme(), cldr, extra)


class SchemeSpellingsTest(unittest.TestCase):
    def test_cldr_spelling_without_diacritics_becomes_a_loose_spelling(self):
        loose = build()["loose"]
        self.assertEqual(loose["व"], ["v"])
        self.assertEqual(loose["श"], ["s"])

    def test_spellings_the_scheme_already_reads_are_not_repeated(self):
        loose = build()["loose"]
        # क is `k` already; ा `aa` collapses to the CLDR `a`; ो `O` lower-cases to `o`.
        self.assertNotIn("क", loose)
        self.assertNotIn("ा", loose)
        self.assertNotIn("ो", loose)

    def test_inherent_vowel_gets_the_cldr_vowel_of_a_bare_consonant(self):
        self.assertEqual(build()["loose"][""], ["a"])

    def test_pronunciation_spellings_are_added_and_excluded_ones_removed(self):
        result = build({"loose": {"श": {"spellings": ["x"], "why": "test"}},
                        "optional_signs": {"ँ": "test"},
                        "exclude": {"ँ": {"spellings": ["m"], "why": "test"}}})
        self.assertEqual(result["loose"]["श"], ["s", "x"])
        self.assertNotIn("ँ", result["loose"])
        self.assertEqual(result["optional_signs"], ["ँ"])

    def test_rebuilding_gives_the_same_scheme(self):
        first = build()
        cldr = builder.Cldr(builder.rules_of(TO_INTER), builder.rules_of(TO_LATIN))
        again = builder.build("hi", first, cldr, {"loose": {}, "optional_signs": {}, "exclude": {}})
        self.assertEqual(again, first)

    def test_other_scheme_parts_are_kept(self):
        result = build()
        self.assertEqual(result["consonants"], scheme()["consonants"])
        self.assertEqual(result["exceptions"], scheme()["exceptions"])


if __name__ == "__main__":
    unittest.main()
