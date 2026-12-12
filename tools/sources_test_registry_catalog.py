"""The registry builder over the real packs in $UNSIGNED_PACK_SOURCES (run with
`python3 -m unittest discover -s tools -p 'sources_test*.py'`). Fails saying what to set when the
directory is missing."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
from packfiles import default_packs, extra_packs  # noqa: E402

PACKTOOL = Path(os.environ.get("PACKTOOL", ROOT / "crates/packtool/target/debug/packtool"))
DEFAULT, EXTRAS = default_packs(), extra_packs()


class RegistryCatalogSourcesTest(unittest.TestCase):
    def run_builder(self, output, *sources):
        return subprocess.run([str(PACKTOOL), "registry", str(output), *map(str, sources)], capture_output=True, text=True)

    def theme(self, root):
        import shutil
        target = Path(root) / "1.0.0"
        shutil.copytree(EXTRAS / "in.unsigned.theme.plum", target)
        return target

    def test_builds_deterministic_standard_pack_inventory(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "catalog"
            result = self.run_builder(out, DEFAULT, EXTRAS)
            self.assertEqual(result.returncode, 0, result.stderr)
            catalog = json.loads((out / "catalog.json").read_bytes())
            expected = sorted(json.loads(p.read_text())["id"] for directory in [DEFAULT, EXTRAS] for p in directory.glob("*/pack.json"))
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
            self.assertEqual(self.run_builder(out, EXTRAS, DEFAULT).returncode, 0)
            self.assertEqual((out / "catalog.json").read_bytes(), first)

    # Large real inputs keep the builder in staging long enough to interrupt it.
    def test_interrupted_catalog_replacement_keeps_old_snapshot(self):
        import signal
        import time
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "out"
            theme = self.theme(tmp)
            self.assertEqual(self.run_builder(out, theme).returncode, 0)
            previous = (out / "catalog.json").read_bytes()
            process = subprocess.Popen([str(PACKTOOL), "registry", str(out), str(DEFAULT), str(EXTRAS)], stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            try:
                # The builder runs every typing example through the engine before staging.
                deadline = time.monotonic() + 300
                while not (out / ".build-lock").exists():
                    if process.poll() is not None or time.monotonic() > deadline:
                        self.fail("builder never reached staging before commit")
                    time.sleep(0.01)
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
