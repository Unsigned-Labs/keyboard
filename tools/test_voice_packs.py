"""Voice pack preparation: exact upstream identity, standard manifest, and packtool acceptance."""
import hashlib
import importlib.util
import json
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("build_voice_packs", TOOLS / "build-voice-packs.py")
voice = importlib.util.module_from_spec(spec)
spec.loader.exec_module(voice)
PACKTOOL = TOOLS.parent / "crates/packtool/target/debug/packtool"


def ggml() -> bytes:
    # Synthetic whisper.cpp GGML header + filler: a format fixture, not model weights.
    header = (0x67676D6C).to_bytes(4, "little")
    for value in [51865, 1500, 384, 6, 4, 448, 384, 6, 4, 80, 1008]:
        header += value.to_bytes(4, "little", signed=True)
    return header + bytes(range(256)) * 64


class VoicePackTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        (self.root / "models").mkdir()
        self.model = ggml()
        (self.root / "models" / "ggml-test.bin").write_bytes(self.model)
        real = json.loads((voice.DATA / "models.json").read_text())
        real["packs"] = [dict(real["packs"][0], id="org.example.voice.test", source="ggml-test.bin",
                              size=len(self.model), sha256=hashlib.sha256(self.model).hexdigest())]
        self.spec = self.root / "models.json"
        self.spec.write_text(json.dumps(real))

    def tearDown(self):
        self.tmp.cleanup()

    def test_pack_carries_exact_model_licence_provenance_and_languages(self):
        [pack] = voice.build(self.root / "models", self.root / "out", self.spec)
        manifest = json.loads((pack / "pack.json").read_text())
        self.assertEqual(manifest["kind"], "speech_to_text")
        self.assertEqual(manifest["license"], "MIT")
        self.assertEqual(manifest["speech_to_text"], {"format": "whisper.cpp-ggml", "languages": ["en"]})
        self.assertEqual((pack / "model.bin").read_bytes(), self.model)
        self.assertIn("Copyright (c) 2022 OpenAI", (pack / "LICENSE").read_text())
        self.assertIn(hashlib.sha256(self.model).hexdigest(), (pack / "PROVENANCE.md").read_text())
        for entry in manifest["files"]:
            self.assertEqual(hashlib.sha256((pack / entry["path"]).read_bytes()).hexdigest(), entry["sha256"])
        if PACKTOOL.is_file():
            catalog = self.root / "catalog"
            subprocess.run([str(PACKTOOL), "registry", str(catalog), str(pack)], check=True, capture_output=True)
            [entry] = json.loads((catalog / "catalog.json").read_text())["packs"]
            self.assertEqual((entry["id"], entry["kind"], entry["languages"]), ("org.example.voice.test", "speech_to_text", ["en"]))

    def test_changed_or_missing_upstream_files_are_refused(self):
        (self.root / "models" / "ggml-test.bin").write_bytes(self.model[:-1] + b"x")
        with self.assertRaises(SystemExit) as refused:
            voice.build(self.root / "models", self.root / "out", self.spec)
        self.assertIn("refusing to publish", str(refused.exception))
        os.remove(self.root / "models" / "ggml-test.bin")
        with self.assertRaises(SystemExit) as missing:
            voice.build(self.root / "models", self.root / "out", self.spec)
        self.assertIn("does not download", str(missing.exception))


if __name__ == "__main__":
    unittest.main()
