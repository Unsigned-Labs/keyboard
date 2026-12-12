"""The Android language list, generated from tools/data/indian/languages.json alone, offers exactly
the languages that have a typing style (input_method pack) in $UNSIGNED_PACK_SOURCES (default/ and
extras/), so the data and the packs can't drift apart. Run with
`python3 -m unittest discover -s tools -p 'sources_test*.py'`."""
import importlib.util
import json
from pathlib import Path
import sys
import unittest

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
from packfiles import default_packs, extra_packs  # noqa: E402

spec = importlib.util.spec_from_file_location("generate_android_languages", TOOLS / "generate-android-languages.py")
GEN = importlib.util.module_from_spec(spec)
spec.loader.exec_module(GEN)


def packed_languages() -> set:
    """Primary language subtags of the input_method packs in the pack sources."""
    found = set()
    for root in (default_packs(), extra_packs()):
        for path in root.glob("*/pack.json"):
            manifest = json.loads(path.read_text(encoding="utf-8"))
            if manifest["kind"] == "input_method":
                found.add(GEN.primary(manifest["language"]))
    return found


class AndroidLanguagesSourcesTests(unittest.TestCase):
    def test_listed_languages_are_the_languages_with_typing_styles(self):
        entries = json.loads(GEN.LANGUAGES.read_text(encoding="utf-8"))["languages"]
        offered = {e["language"] for e in GEN.offered_languages(entries)}
        self.assertEqual(offered, packed_languages() - {"en"})


if __name__ == "__main__":
    unittest.main()
