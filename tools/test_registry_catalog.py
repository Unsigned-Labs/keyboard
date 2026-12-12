"""Exercise the real Rust publishing-preparation CLI, never a parallel pack parser."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
# Committed synthetic packs (not language data); real packs: sources_test_registry_catalog.py.
FIXTURES = ROOT / "fixtures/packs"
PACKTOOL = Path(os.environ.get("PACKTOOL", ROOT / "crates/packtool/target/debug/packtool"))


class RegistryCatalogTest(unittest.TestCase):
    def run_builder(self, output, *sources):
        return subprocess.run([str(PACKTOOL), "registry", str(output), *map(str, sources)], capture_output=True, text=True)

    def test_builds_deterministic_standard_pack_inventory(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "catalog"
            result = self.run_builder(out, FIXTURES)
            self.assertEqual(result.returncode, 0, result.stderr)
            catalog = json.loads((out / "catalog.json").read_bytes())
            expected = sorted(json.loads(p.read_text())["id"] for p in FIXTURES.glob("*/pack.json"))
            self.assertEqual([p["id"] for p in catalog["packs"]], expected)
            first = (out / "catalog.json").read_bytes()
            for entry in catalog["packs"]:
                data = (out / "objects" / (entry["sha256"] + ".zip")).read_bytes()
                self.assertEqual(hashlib.sha256(data).hexdigest(), entry["sha256"])
                self.assertEqual(len(data), entry["size"])
                self.assertIn("license", entry)
                self.assertIn("attribution", entry)
                self.assertIn("languages", entry)
                self.assertIn("dependencies", entry)
            self.assertEqual(self.run_builder(out, *sorted((p.parent for p in FIXTURES.glob("*/pack.json")), reverse=True)).returncode, 0)
            self.assertEqual((out / "catalog.json").read_bytes(), first)

    def test_entries_describe_typing_styles_and_word_list_add_ons(self):
        import shutil
        with tempfile.TemporaryDirectory() as tmp:
            addon = Path(tmp) / "org.example.dictionary.toy.extra"
            shutil.copytree(FIXTURES / "org.example.dictionary.toy", addon)
            manifest = json.loads((addon / "pack.json").read_text())
            manifest.update(id=addon.name, name="Toy extra words (fixture)", description="Adds toy words to suggestions (fixture).",
                            requires=[{"id": "org.example.dictionary.toy", "version": "^1.0.0"}])
            manifest["dictionary"]["extends"] = "org.example.dictionary.toy"
            (addon / "pack.json").write_text(json.dumps(manifest))
            out = Path(tmp) / "out"
            result = self.run_builder(out, FIXTURES, addon)
            self.assertEqual(result.returncode, 0, result.stderr)
            entries = {p["id"]: p for p in json.loads((out / "catalog.json").read_bytes())["packs"]}
            toy = entries["org.example.input.toy"]
            self.assertEqual((toy["script"], toy["description"]), ("Deva", "Type Latin letters and get toy Devanagari (fixture)."))
            self.assertEqual(toy["input_method"], {"layout": "org.example.layout.letters", "transliteration": "org.example.transliteration.toy",
                                                   "dictionary": "org.example.dictionary.toy", "example": {"input": "kaman", "output": "कमन"}})
            self.assertEqual(entries["org.example.input.roman"]["input_method"], {
                "layout": "org.example.layout.letters", "dictionary": "org.example.dictionary.roman",
                "secondary_dictionaries": ["org.example.dictionary.latin"], "example": {"output": "kaman madi"}})
            self.assertEqual(entries[addon.name]["dictionary"], {"extends": "org.example.dictionary.toy"})
            self.assertNotIn("dictionary", entries["org.example.dictionary.toy"])
            theme = entries["org.example.theme.light"]
            self.assertFalse({"description", "script", "input_method", "dictionary"} & set(theme))

    def test_an_example_the_scheme_does_not_type_is_refused(self):
        import shutil
        with tempfile.TemporaryDirectory() as tmp:
            packs = Path(tmp) / "packs"
            shutil.copytree(FIXTURES, packs)
            manifest = json.loads((packs / "org.example.input.toy/pack.json").read_text())
            manifest["input_method"]["example"]["output"] = "कमना"
            (packs / "org.example.input.toy/pack.json").write_text(json.dumps(manifest))
            result = self.run_builder(Path(tmp) / "out", packs)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn('typing "kaman" and Space commits "कमन"', result.stderr)
            self.assertFalse((Path(tmp) / "out/catalog.json").exists())
            check = subprocess.run([str(PACKTOOL), "check", str(packs)], capture_output=True, text=True)
            self.assertNotEqual(check.returncode, 0)
            self.assertIn('not "कमना"', check.stderr)

    def theme(self, root, version="1.0.0"):
        import shutil
        target = Path(root) / version
        shutil.copytree(FIXTURES / "org.example.theme.light", target)
        manifest = json.loads((target / "pack.json").read_text())
        manifest["version"] = version
        (target / "pack.json").write_text(json.dumps(manifest))
        return target

    def test_missing_dependency_leaves_existing_catalog_unchanged(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "out"
            theme = self.theme(tmp)
            self.assertEqual(self.run_builder(out, theme).returncode, 0)
            previous = (out / "catalog.json").read_bytes()
            result = self.run_builder(out, FIXTURES / "org.example.input.latin")
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("needs org.example.layout.letters", result.stderr)
            self.assertEqual((out / "catalog.json").read_bytes(), previous)

    def test_duplicate_resource_version_is_refused(self):
        with tempfile.TemporaryDirectory() as tmp:
            theme = self.theme(tmp)
            result = self.run_builder(Path(tmp) / "out", theme, theme)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("duplicate org.example.theme.light 1.0.0", result.stderr)

    def test_semver_order_is_not_lexical(self):
        with tempfile.TemporaryDirectory() as tmp:
            old = self.theme(tmp, "1.9.0")
            new = self.theme(tmp, "1.10.0")
            out = Path(tmp) / "out"
            self.assertEqual(self.run_builder(out, new, old).returncode, 0)
            entries = json.loads((out / "catalog.json").read_bytes())["packs"]
            self.assertEqual([p["version"] for p in entries], ["1.9.0", "1.10.0"])
            self.assertEqual(entries[1]["install"], [{"id":"org.example.theme.light", "version":"1.10.0"}])

    def test_malformed_payload_is_refused(self):
        with tempfile.TemporaryDirectory() as tmp:
            theme = self.theme(tmp)
            (theme / "tokens.json").write_text("{}")
            result = self.run_builder(Path(tmp) / "out", theme)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("content doesn't match pack.json", result.stderr)
            self.assertFalse((Path(tmp) / "out/catalog.json").exists())

    def test_manifest_id_traversal_is_rejected_without_creating_output(self):
        with tempfile.TemporaryDirectory() as tmp:
            theme = self.theme(tmp)
            manifest = json.loads((theme / "pack.json").read_text())
            manifest["id"] = "../outside"
            (theme / "pack.json").write_text(json.dumps(manifest))
            result = self.run_builder(Path(tmp) / "out", theme)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("reverse-DNS", result.stderr)
            self.assertFalse((Path(tmp) / "out").exists())

    def test_accepts_existing_standard_zip_without_rewriting_its_bytes(self):
        with tempfile.TemporaryDirectory() as tmp:
            archive = Path(tmp) / "theme.zip"
            result = subprocess.run([str(PACKTOOL), "zip", str(FIXTURES / "org.example.theme.light"), str(archive)], capture_output=True)
            self.assertEqual(result.returncode, 0)
            out = Path(tmp) / "out"
            result = self.run_builder(out, archive)
            self.assertEqual(result.returncode, 0, result.stderr)
            entry = json.loads((out / "catalog.json").read_text())["packs"][0]
            self.assertEqual((out / "objects" / (entry["sha256"] + ".zip")).read_bytes(), archive.read_bytes())

    def test_metadata_exceeding_api_limits_is_refused_before_replacement(self):
        with tempfile.TemporaryDirectory() as tmp:
            theme = self.theme(tmp)
            manifest = json.loads((theme / "pack.json").read_text())
            manifest["attribution"] = "x" * 65537
            (theme / "pack.json").write_text(json.dumps(manifest))
            result = self.run_builder(Path(tmp) / "out", theme)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("registry metadata exceeds limits", result.stderr)

    def test_source_directory_symlink_is_refused(self):
        with tempfile.TemporaryDirectory() as tmp:
            theme = self.theme(tmp)
            alias = Path(tmp) / "alias"
            alias.symlink_to(theme, target_is_directory=True)
            result = self.run_builder(Path(tmp) / "out", alias)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("symlink", result.stderr)


if __name__ == "__main__":
    unittest.main()
