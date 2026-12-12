"""Translation pack preparation: exact upstream and conversion identity, standard manifest, packtool acceptance."""
import hashlib
import importlib.util
import json
import subprocess
import tempfile
import unittest
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("build_translate_packs", TOOLS / "build-translate-packs.py")
translate = importlib.util.module_from_spec(spec)
spec.loader.exec_module(translate)
PACKTOOL = TOOLS.parent / "crates/packtool/target/debug/packtool"


def ct2_model() -> bytes:
    # Synthetic CTranslate2 header + filler: a format fixture, not model weights.
    name = b"TransformerSpec"
    return (6).to_bytes(4, "little") + (len(name) + 1).to_bytes(2, "little") + name + b"\0" + bytes(range(256)) * 16


def digest(data: bytes) -> dict:
    return {"size": len(data), "sha256": hashlib.sha256(data).hexdigest()}


class TranslatePackTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        upstream = self.root / "upstream" / "en-indic"
        upstream.mkdir(parents=True)
        self.upstream_files = {
            "LICENSE": (translate.DATA / "indictrans2-LICENSE.txt").read_bytes(),
            "dict.SRC.json": b"{}", "dict.TGT.json": b"{}",
            "model.SRC": b"source spm", "model.TGT": b"target spm", "model.safetensors": b"weights",
        }
        for name, data in self.upstream_files.items():
            (upstream / name).write_bytes(data)
        vocabulary = json.dumps(["<s>", "<blank>", "</s>", "<unk>", "eng_Latn", "hin_Deva", "asm_Beng"]).encode()
        self.converted = {
            "model.bin": ct2_model(),
            "config.json": json.dumps({"add_source_eos": True, "decoder_start_token": "</s>"}).encode(),
            "source_vocabulary.json": vocabulary, "target_vocabulary.json": vocabulary,
        }
        self.ct2 = self.root / "ct2"
        self.ct2.mkdir()
        for name, data in self.converted.items():
            (self.ct2 / name).write_bytes(data)
        real = json.loads((translate.DATA / "models.json").read_text())
        model = real["models"]["en-indic"]
        model["files"] = {name: digest(data) for name, data in self.upstream_files.items()}
        model["converted"] = {name: hashlib.sha256(data).hexdigest() for name, data in self.converted.items()}
        model["packs"] = [dict(model["packs"][0], id="org.example.translate.en-indic", target_languages=["hi", "as"])]
        real["models"] = {"en-indic": model}
        self.spec = self.root / "models.json"
        self.spec.write_text(json.dumps(real))

    def tearDown(self):
        self.tmp.cleanup()

    def build(self):
        return translate.build(self.root / "upstream", self.root / "out", self.spec, converted={"en-indic": self.ct2})

    def test_pack_carries_exact_model_files_licence_provenance_and_directions(self):
        [pack] = self.build()
        manifest = json.loads((pack / "pack.json").read_text())
        self.assertEqual(manifest["kind"], "translation")
        self.assertEqual(manifest["license"], "MIT")
        self.assertEqual(manifest["translation"], {"format": "ctranslate2", "preprocessing": "indictrans2",
                                                   "source_languages": ["en"], "target_languages": ["hi", "as"],
                                                   "preview_directions": [{"source": "en", "target": "as"}]})
        self.assertEqual([f["path"] for f in manifest["files"]], ["model.bin", "config.json", "source_vocabulary.json",
                         "target_vocabulary.json", "source.spm", "target.spm", "LICENSE", "PROVENANCE.md"])
        self.assertEqual((pack / "model.bin").read_bytes(), self.converted["model.bin"])
        self.assertEqual((pack / "source.spm").read_bytes(), b"source spm")
        self.assertEqual((pack / "target.spm").read_bytes(), b"target spm")
        self.assertIn("Copyright (c) AI4Bharat", (pack / "LICENSE").read_text())
        self.assertIn(hashlib.sha256(b"weights").hexdigest(), (pack / "PROVENANCE.md").read_text())
        self.assertIn("Directions offered: en->hi, en->as. Published as a preview (clearly weaker, awaiting review): en->as.",
                      (pack / "PROVENANCE.md").read_text())
        for entry in manifest["files"]:
            self.assertEqual(hashlib.sha256((pack / entry["path"]).read_bytes()).hexdigest(), entry["sha256"])
        if PACKTOOL.is_file():
            catalog = self.root / "catalog"
            subprocess.run([str(PACKTOOL), "registry", str(catalog), str(pack)], check=True, capture_output=True)
            [entry] = json.loads((catalog / "catalog.json").read_text())["packs"]
            self.assertEqual((entry["id"], entry["kind"], entry["languages"]), ("org.example.translate.en-indic", "translation", ["en", "hi", "as"]))

    def test_changed_missing_or_differently_converted_files_are_refused(self):
        (self.root / "upstream" / "en-indic" / "model.safetensors").write_bytes(b"weightz")
        with self.assertRaises(SystemExit) as changed:
            self.build()
        self.assertIn("model.safetensors: size/SHA-256 differ from models.json; refusing to publish", str(changed.exception))
        (self.root / "upstream" / "en-indic" / "model.safetensors").unlink()
        with self.assertRaises(SystemExit) as missing:
            self.build()
        self.assertIn("does not download", str(missing.exception))
        (self.root / "upstream" / "en-indic" / "model.safetensors").write_bytes(b"weights")
        (self.ct2 / "model.bin").write_bytes(ct2_model() + b"!")
        with self.assertRaises(SystemExit) as converted:
            self.build()
        self.assertIn("model.bin: conversion output differs from models.json; refusing to publish", str(converted.exception))


if __name__ == "__main__":
    unittest.main()
