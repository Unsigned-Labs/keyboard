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
                self.assertEqual(set(schema["paths"]), {"/catalog.json", "/catalog.json.sig", "/objects/{sha256}.zip", "/v1/packs","/v1/packs/{resource_id}","/v1/packs/{resource_id}/{version}/download","/v1/updates/{resource_id}","/v1/updates"})
                (root / "objects" / (digest + ".zip")).write_bytes(b"corrupted")
                self.assertEqual(client.get("/v1/packs/org.example.theme/1.10.0/download").status_code, 503)
                (root / "objects" / (digest + ".zip")).write_bytes(data)
            after = {p.relative_to(root): p.read_bytes() for p in root.rglob("*") if p.is_file()}
            self.assertEqual(after, before)


    def test_speech_models_may_exceed_the_typing_pack_limit_and_stream_verified(self):
        spec = importlib.util.spec_from_file_location("registry_server", SERVER)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        import hashlib
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "objects").mkdir()
            data = bytes(range(256)) * (33 * 4096)  # 33 MiB: over the typing limit
            digest = hashlib.sha256(data).hexdigest()
            (root / "objects" / (digest + ".zip")).write_bytes(data)
            speech = dict(id="org.example.voice", version="1.0.0", kind="speech_to_text", name="Voice", languages=["en", "hi"], dependencies=[], size=len(data), sha256=digest, license="MIT", attribution="Test fixture", install=[{"id": "org.example.voice", "version": "1.0.0"}])
            (root / "catalog.json").write_text(json.dumps(dict(schema_version=1, packs=[speech])))
            with TestClient(module.create_app(root)) as client:
                self.assertEqual(client.get("/v1/packs", params={"kind": "speech_to_text", "language": "hi"}).json()["packs"], [speech])
                response = client.get("/v1/packs/org.example.voice/1.0.0/download")
                self.assertEqual((response.status_code, response.headers["content-length"]), (200, str(len(data))))
                self.assertEqual(hashlib.sha256(response.content).hexdigest(), digest)
                (root / "objects" / (digest + ".zip")).write_bytes(data[:-1] + b"x")
                self.assertEqual(client.get("/v1/packs/org.example.voice/1.0.0/download").status_code, 503)
            # The same size is refused for a typing pack kind: the catalog becomes unavailable.
            (root / "catalog.json").write_text(json.dumps(dict(schema_version=1, packs=[dict(speech, kind="theme")])))
            with TestClient(module.create_app(root)) as client:
                self.assertEqual(client.get("/v1/packs").status_code, 503)

    def test_typing_style_parts_and_descriptions_pass_through_unchanged(self):
        spec = importlib.util.spec_from_file_location("registry_server", SERVER)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        import hashlib
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "objects").mkdir()
            data = b"test content; production artifacts come from packtool"
            digest = hashlib.sha256(data).hexdigest()
            (root / "objects" / (digest + ".zip")).write_bytes(data)
            base = dict(version="1.0.0", languages=["hi"], dependencies=[], size=len(data), sha256=digest, license="MIT", attribution="Test fixture", install=[])
            style = dict(base, id="org.example.input.hi", kind="input_method", name="Hindi", script="Deva",
                         description="Type how it sounds in English letters. You get Hindi script.",
                         input_method={"layout": "org.example.layout.qwerty", "transliteration": "org.example.transliteration.hi",
                                       "dictionary": "org.example.dictionary.hi", "example": {"input": "namaste", "output": "नमस्ते"}})
            latin = dict(base, id="org.example.input.hi.latin", kind="input_method", name="Hinglish", script="Latn",
                         input_method={"layout": "org.example.layout.qwerty", "secondary_dictionaries": ["org.example.dictionary.en"], "example": {"output": "namaste kaise ho"}})
            addon = dict(base, id="org.example.dictionary.hi.wikipedia", kind="dictionary", name="Hindi Wikipedia words", script="Deva",
                         dictionary={"extends": "org.example.dictionary.hi"})
            (root / "catalog.json").write_text(json.dumps(dict(schema_version=1, packs=[addon, style, latin])))
            with TestClient(module.create_app(root)) as client:
                self.assertEqual(client.get("/v1/packs").json()["packs"], [addon, style, latin])
                self.assertEqual(client.get("/v1/packs/org.example.input.hi").json(), style)
            for bad in [dict(style, description="x" * 201), dict(style, script="deva"), dict(addon, input_method=style["input_method"]),
                        dict(style, input_method=dict(style["input_method"], example={"input": "namaste"})),
                        dict(style, input_method=dict(style["input_method"], colour="red"))]:
                (root / "catalog.json").write_text(json.dumps(dict(schema_version=1, packs=[bad])))
                with TestClient(module.create_app(root)) as client:
                    self.assertEqual(client.get("/v1/packs").status_code, 503)

    def test_translation_models_have_their_own_larger_limit(self):
        spec = importlib.util.spec_from_file_location("registry_server", SERVER)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        import hashlib
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "objects").mkdir()
            data = bytes(range(256)) * (200 * 4096)  # 200 MiB: over the speech model limit
            digest = hashlib.sha256(data).hexdigest()
            (root / "objects" / (digest + ".zip")).write_bytes(data)
            model = dict(id="org.example.translate", version="1.0.0", kind="translation", name="Translate", languages=["en", "hi", "as"], dependencies=[], size=len(data), sha256=digest, license="MIT", attribution="Test fixture", install=[{"id": "org.example.translate", "version": "1.0.0"}])
            (root / "catalog.json").write_text(json.dumps(dict(schema_version=1, packs=[model])))
            with TestClient(module.create_app(root)) as client:
                self.assertEqual(client.get("/v1/packs", params={"kind": "translation", "language": "as"}).json()["packs"], [model])
                response = client.get("/v1/packs/org.example.translate/1.0.0/download")
                self.assertEqual((response.status_code, response.headers["content-length"]), (200, str(len(data))))
                self.assertEqual(hashlib.sha256(response.content).hexdigest(), digest)
            # The same size is refused for a voice model: the catalog becomes unavailable.
            (root / "catalog.json").write_text(json.dumps(dict(schema_version=1, packs=[dict(model, kind="speech_to_text")])))
            with TestClient(module.create_app(root)) as client:
                self.assertEqual(client.get("/v1/packs").status_code, 503)


if __name__ == "__main__":
    unittest.main()
