import json
import os
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LINUX_FILES = [
    "apps/linux/Cargo.toml",
    "apps/linux/gui/Cargo.toml",
    "apps/linux/ibus-engine-unsigned.py",
    "apps/linux/unsigned.xml",
]
EXTENSION_FILES = [
    "apps/extension/package.json",
    "apps/extension/package-lock.json",
    "apps/extension/src/manifest.chrome.json",
    "apps/extension/src/manifest.firefox.json",
]
VERSION = re.compile(r'^version = "([^"]+)"', re.M)


def cargo_version(root):
    return VERSION.search((root / "apps/linux/Cargo.toml").read_text()).group(1)


class BumpVersionTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.tmp)
        for path in ["tools/bump-version.sh", "apps/linux/package.sh", *LINUX_FILES, *EXTENSION_FILES]:
            (self.tmp / path).parent.mkdir(parents=True, exist_ok=True)
            shutil.copy(ROOT / path, self.tmp / path)

    def bump(self, *args):
        return subprocess.run(["bash", str(self.tmp / "tools/bump-version.sh"), *args], capture_output=True, text=True)

    def test_linux_sets_every_file(self):
        old = cargo_version(ROOT)
        self.assertEqual(self.bump("linux", "9.8.7").returncode, 0)
        for path in LINUX_FILES:
            text = (self.tmp / path).read_text()
            self.assertIn("9.8.7", text, path)
            self.assertNotIn(old, text, path)

    def test_extension_sets_the_package_and_both_manifests(self):
        self.assertEqual(self.bump("extension", "9.8.7").returncode, 0)
        for path in EXTENSION_FILES:
            self.assertEqual(json.loads((self.tmp / path).read_text())["version"], "9.8.7", path)
        lock = json.loads((self.tmp / "apps/extension/package-lock.json").read_text())
        self.assertEqual(lock["packages"][""]["version"], "9.8.7")
        self.assertNotIn("9.8.7", (self.tmp / "apps/linux/Cargo.toml").read_text())

    def test_fails_when_a_version_is_missing(self):
        xml = self.tmp / "apps/linux/unsigned.xml"
        xml.write_text(re.sub(r"<version>[^<]*</version>", "", xml.read_text()))
        result = self.bump("linux", "9.8.7")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("apps/linux/unsigned.xml", result.stderr)

    def test_package_script_reads_cargo_toml(self):
        script = (self.tmp / "apps/linux/package.sh").read_text()
        line = next(l for l in script.splitlines() if l.startswith("VERSION="))
        env = {k: v for k, v in os.environ.items() if k != "VERSION"}
        out = subprocess.run(
            ["bash", "-c", f'{line}; echo "$VERSION"', str(self.tmp / "apps/linux/package.sh")],
            capture_output=True, text=True, env=env, cwd=self.tmp,
        )
        self.assertEqual(out.stdout.strip(), cargo_version(self.tmp))


class VersionsAgreeTest(unittest.TestCase):
    def test_every_linux_file_has_the_cargo_version(self):
        version = cargo_version(ROOT)
        for path in LINUX_FILES:
            self.assertIn(version, (ROOT / path).read_text(), path)

    def test_the_extension_package_and_manifests_have_one_version(self):
        versions = {json.loads((ROOT / path).read_text())["version"] for path in EXTENSION_FILES}
        self.assertEqual(len(versions), 1, versions)


if __name__ == "__main__":
    unittest.main()
