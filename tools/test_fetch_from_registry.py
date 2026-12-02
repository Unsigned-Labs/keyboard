"""Tests for tools/fetch-packs-from-registry.py against a local static HTTP server."""
import functools
import http.server
import json
import os
from pathlib import Path
import subprocess
import tempfile
import threading
import unittest

ROOT = Path(__file__).resolve().parents[1]
FIXTURES = ROOT / "fixtures/packs"
PACKTOOL = Path(os.environ.get("PACKTOOL", ROOT / "crates/packtool/target/debug/packtool"))
FETCH = ROOT / "tools/fetch-packs-from-registry.py"


class QuietHandler(http.server.SimpleHTTPRequestHandler):
    def log_message(self, format, *args):
        pass


class FetchFromRegistryTest(unittest.TestCase):
    def test_fetches_verifies_and_unpacks_from_static_registry(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            reg_dir = tmp_path / "registry"
            res = subprocess.run([str(PACKTOOL), "registry", str(reg_dir), str(FIXTURES)], capture_output=True, text=True)
            self.assertEqual(res.returncode, 0, res.stderr)

            fixture_catalog = json.loads((FIXTURES / "catalog.json").read_text())
            fixture_ids = sorted(p.parent.name for p in FIXTURES.glob("*/pack.json"))
            policy_path = tmp_path / "policy.json"
            policy_path.write_text(json.dumps({"packs": fixture_ids, **fixture_catalog}))

            handler = functools.partial(QuietHandler, directory=str(reg_dir))
            server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
            port = server.server_address[1]
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            try:
                dest = tmp_path / "pack-sources"
                run = subprocess.run(
                    ["python3", str(FETCH), str(dest), "--registry", f"http://127.0.0.1:{port}", "--policy", str(policy_path)],
                    capture_output=True,
                    text=True,
                )
                self.assertEqual(run.returncode, 0, run.stderr)
                self.assertEqual(Path(run.stdout.strip()), dest.resolve())
                self.assertTrue((dest / "default/catalog.json").is_file())
                # Verify packtool check passes on the fetched pack-sources directory
                check = subprocess.run([str(PACKTOOL), "check", str(dest / "default")], capture_output=True, text=True)
                self.assertEqual(check.returncode, 0, check.stderr)
            finally:
                server.shutdown()
                server.server_close()
                thread.join(timeout=2)


if __name__ == "__main__":
    unittest.main()
