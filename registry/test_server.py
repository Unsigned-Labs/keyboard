import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from fastapi.testclient import TestClient

SERVER = Path(__file__).resolve().with_name("server.py")


class RegistryApiTest(unittest.TestCase):
    def test_list_search_detail_download_and_read_only_updates(self):
        self.assertTrue(SERVER.is_file(), "registry server not implemented")
        spec = importlib.util.spec_from_file_location("registry_server", SERVER)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "objects").mkdir()
            import hashlib
            data = b"test content; production artifacts come from packtool"
            digest = hashlib.sha256(data).hexdigest()
            (root / "objects" / (digest + ".zip")).write_bytes(data)
            entry = dict(id="org.example.theme", version="1.10.0", kind="theme", name="Example", languages=[], dependencies=[], size=len(data), sha256=digest, license="MIT", attribution="Test fixture", install=[])
            old = dict(entry, version="1.9.0")
            (root / "catalog.json").write_text(json.dumps(dict(schema_version=1, packs=[old, entry])))
            before = {p.relative_to(root): p.read_bytes() for p in root.rglob("*") if p.is_file()}
            with TestClient(module.create_app(root)) as client:
                self.assertEqual(client.get("/v1/packs").json()["packs"], [entry])
                self.assertEqual(client.get("/v1/packs", params={"q":"missing"}).json()["packs"], [])
                self.assertEqual(client.get("/v1/packs", params={"q":"example"}).json()["total"], 1)
                self.assertEqual(client.get("/v1/packs/org.example.theme").json(), entry)
                self.assertEqual(client.get("/v1/packs/org.example.theme/1.10.0/download").content, data)
                self.assertEqual(client.get("/v1/updates/org.example.theme", params={"version":"1.9.0"}).json()["status"], "update_available")
                result = client.post("/v1/updates", json={"resources":[{"id":"org.example.theme","version":"1.10.0"},{"id":"org.example.unknown","version":"1.0.0"},{"id":"org.example.theme","version":"2.0.0"}]}).json()
                self.assertEqual([r["status"] for r in result["results"]], ["current","not_found","newer_installed"])
                self.assertEqual(client.get("/v1/packs/org.example.unknown").status_code, 404)
                self.assertEqual(client.post("/v1/packs", json={}).status_code, 405)
                self.assertEqual(client.post("/v1/updates", json={"resources":[{"id":"../secret","version":"1.0.0"}]}).status_code, 422)
                self.assertEqual(client.post("/v1/updates", json={"resources":[{"id":"org.example.theme","version":"broken"}]}).status_code, 422)
                self.assertEqual(client.post("/v1/updates", content=b" " * 65537, headers={"content-type":"application/json"}).status_code, 413)
                schema = client.get("/openapi.json").json()
                self.assertEqual(set(schema["paths"]), {"/v1/packs","/v1/packs/{resource_id}","/v1/packs/{resource_id}/{version}/download","/v1/updates/{resource_id}","/v1/updates"})
                (root / "objects" / (digest + ".zip")).write_bytes(b"corrupted")
                self.assertEqual(client.get("/v1/packs/org.example.theme/1.10.0/download").status_code, 503)
                (root / "objects" / (digest + ".zip")).write_bytes(data)
            after = {p.relative_to(root): p.read_bytes() for p in root.rglob("*") if p.is_file()}
            self.assertEqual(after, before)


if __name__ == "__main__":
    unittest.main()
