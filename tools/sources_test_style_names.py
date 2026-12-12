"""Every typing style in $UNSIGNED_PACK_SOURCES (default/ and extras/) is named by the one
convention in tools/style_names.py (docs/packs.md, "Typing style names"), and so is the language
layout it types with. Run with `python3 -m unittest discover -s tools -p 'sources_test*.py'`."""
import json
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
from packfiles import default_packs, extra_packs  # noqa: E402
import style_names  # noqa: E402


def manifests():
    for root in (default_packs(), extra_packs()):
        for path in sorted(root.glob("*/pack.json")):
            yield json.loads(path.read_text(encoding="utf-8"))


class StyleNameTests(unittest.TestCase):
    def setUp(self):
        self.packs = {m["id"]: m for m in manifests()}
        self.names = style_names.language_names()

    def test_every_style_name_follows_the_convention(self):
        styles = [m for m in self.packs.values() if m["kind"] == "input_method"]
        self.assertGreater(len(styles), 50)
        problems = [p for m in styles if (p := style_names.name_problem(m, self.names))]
        self.assertEqual(problems, [])

    def test_every_language_layout_is_named_after_its_style(self):
        problems = []
        for style in (m for m in self.packs.values() if m["kind"] == "input_method"):
            layout = self.packs.get(style["input_method"]["layout"])
            if layout is None or not layout.get("language") or layout["language"] == "en":
                continue
            if (p := style_names.layout_problem(layout, self.names)):
                problems.append(p)
            elif layout["name"] != style["name"] + style_names.LAYOUT_SUFFIX:
                problems.append(f"{layout['id']}: {layout['name']!r} is not {style['name']!r} + 'layout'")
        self.assertEqual(problems, [])

    def test_style_names_are_unique(self):
        seen = {}
        for m in self.packs.values():
            if m["kind"] == "input_method":
                self.assertNotIn(m["name"], seen, f"{m['id']} and {seen.get(m['name'])}")
                seen[m["name"]] = m["id"]


if __name__ == "__main__":
    unittest.main()
