"""Exercise the real Rust publishing-preparation CLI, never a parallel pack parser."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
PACKTOOL = Path(os.environ.get("PACKTOOL", ROOT / "crates/packtool/target/debug/packtool"))


class RegistryCatalogTest(unittest.TestCase):
    def run_builder(self, output, *sources):
        return subprocess.run([str(PACKTOOL), "registry", str(output), *map(str, sources)], capture_output=True, text=True)

    def test_builds_deterministic_standard_pack_inventory(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "catalog"
            result = self.run_builder(out, ROOT / "packs", ROOT / "extras/packs")
            self.assertEqual(result.returncode, 0, result.stderr)
            catalog = json.loads((out / "catalog.json").read_bytes())
            expected = sorted(json.loads(p.read_text())["id"] for directory in [ROOT / "packs", ROOT / "extras/packs"] for p in directory.glob("*/pack.json"))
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
            self.assertEqual(self.run_builder(out, ROOT / "extras/packs", ROOT / "packs").returncode, 0)
            self.assertEqual((out / "catalog.json").read_bytes(), first)

    def theme(self, root, version="1.0.0"):
        import shutil
        target = Path(root) / version
        shutil.copytree(ROOT / "extras/packs/in.unsigned.theme.plum", target)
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
            result = self.run_builder(out, ROOT / "packs/in.unsigned.input.en")
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("needs in.unsigned.layout.qwerty", result.stderr)
            self.assertEqual((out / "catalog.json").read_bytes(), previous)

    def test_duplicate_resource_version_is_refused(self):
        with tempfile.TemporaryDirectory() as tmp:
            theme = self.theme(tmp)
            result = self.run_builder(Path(tmp) / "out", theme, theme)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("duplicate in.unsigned.theme.plum 1.0.0", result.stderr)

    def test_semver_order_is_not_lexical(self):
        with tempfile.TemporaryDirectory() as tmp:
            old = self.theme(tmp, "1.9.0")
            new = self.theme(tmp, "1.10.0")
            out = Path(tmp) / "out"
            self.assertEqual(self.run_builder(out, new, old).returncode, 0)
            entries = json.loads((out / "catalog.json").read_bytes())["packs"]
            self.assertEqual([p["version"] for p in entries], ["1.9.0", "1.10.0"])
            self.assertEqual(entries[1]["install"], [{"id":"in.unsigned.theme.plum", "version":"1.10.0"}])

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
            result = subprocess.run([str(PACKTOOL), "zip", str(ROOT / "extras/packs/in.unsigned.theme.plum"), str(archive)], capture_output=True)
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

    def test_interrupted_catalog_replacement_keeps_old_snapshot(self):
        import signal
        import time
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "out"
            theme = self.theme(tmp)
            self.assertEqual(self.run_builder(out, theme).returncode, 0)
            previous = (out / "catalog.json").read_bytes()
            process = subprocess.Popen([str(PACKTOOL), "registry", str(out), str(ROOT / "packs"), str(ROOT / "extras/packs")], stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            try:
                deadline = time.monotonic() + 60
                while not (out / ".build-lock").exists():
                    if process.poll() is not None or time.monotonic() > deadline:
                        self.fail("builder never reached staging before commit")
                os.kill(process.pid, signal.SIGSTOP)
                self.assertEqual((out / "catalog.json").read_bytes(), previous)
                process.kill()
                process.communicate(timeout=5)
                self.assertEqual((out / "catalog.json").read_bytes(), previous)
                self.assertNotEqual(self.run_builder(out, theme).returncode, 0)
                (out / ".build-lock").unlink()
                self.assertEqual(self.run_builder(out, theme).returncode, 0)
                self.assertEqual((out / "catalog.json").read_bytes(), previous)
            finally:
                if process.poll() is None:
                    process.kill(); process.communicate(timeout=5)


if __name__ == "__main__":
    unittest.main()
