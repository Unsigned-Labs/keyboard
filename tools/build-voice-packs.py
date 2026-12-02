#!/usr/bin/env python3
"""Build speech_to_text pack directories for the registry from operator-supplied Whisper GGML files.

    tools/build-voice-packs.py MODELS_DIR OUT_DIR

MODELS_DIR holds the upstream files named in tools/data/voice/models.json; each must match its
recorded size and SHA-256 exactly. This tool never downloads anything. OUT_DIR receives one pack
directory per entry (pack.json, model.bin, LICENSE, PROVENANCE.md), ready for
`packtool registry <catalog> OUT_DIR/*` or `packtool zip`. Keep OUT_DIR outside Git: weights are
never committed or bundled into apps.
"""
import hashlib
import json
import os
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
DATA = ROOT / "data" / "voice"


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def file_entry(path: Path, name: str) -> dict:
    return {"path": name, "sha256": sha256(path), "size": path.stat().st_size}


def build(models: Path, out: Path, spec_path: Path = DATA / "models.json") -> list[Path]:
    spec = json.loads(spec_path.read_text())
    upstream = spec["upstream"]
    licence = DATA / "openai-whisper-LICENSE.txt"
    built = []
    for pack in spec["packs"]:
        source = models / pack["source"]
        if not source.is_file() or source.is_symlink():
            raise SystemExit(f"{source}: missing (supply the upstream file; this tool does not download)")
        if source.stat().st_size != pack["size"] or sha256(source) != pack["sha256"]:
            raise SystemExit(f"{source}: size/SHA-256 differ from models.json; refusing to publish")
        target = out / pack["id"]
        if target.exists():
            shutil.rmtree(target)
        target.mkdir(parents=True)
        model = target / "model.bin"
        try:
            os.link(source, model)  # no second copy when on the same filesystem
        except OSError:
            shutil.copyfile(source, model)
        shutil.copyfile(licence, target / "LICENSE")
        provenance = (
            f"# {pack['name']}\n\n"
            f"Upstream whisper.cpp GGML file `{pack['source']}` from {upstream['repository']} revision "
            f"`{upstream['revision']}`, {pack['size']} bytes, SHA-256 `{pack['sha256']}`. {upstream['quantization']}.\n\n"
            f"Model weights: OpenAI Whisper, {upstream['weights_license']} ({upstream['weights_license_source']}); "
            "full licence in `LICENSE`. GGML conversion by the whisper.cpp contributors (MIT).\n\n"
            f"Languages offered: {', '.join(pack['languages'])}. Evaluation: {pack['evaluation']}\n"
        )
        (target / "PROVENANCE.md").write_text(provenance)
        manifest = {
            "format_version": 2,
            "id": pack["id"],
            "kind": "speech_to_text",
            "version": pack["version"],
            "name": pack["name"],
            "license": upstream["weights_license"],
            "attribution": "OpenAI Whisper model weights, Copyright (c) 2022 OpenAI (MIT). GGML conversion by the whisper.cpp contributors (MIT).",
            "engine": {"abi": 1},
            "files": [
                {"path": "model.bin", "sha256": pack["sha256"], "size": pack["size"]},
                file_entry(target / "LICENSE", "LICENSE"),
                file_entry(target / "PROVENANCE.md", "PROVENANCE.md"),
            ],
            "speech_to_text": {"format": "whisper.cpp-ggml", "languages": pack["languages"]},
        }
        (target / "pack.json").write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n")
        built.append(target)
        print(target)
    return built


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    build(Path(sys.argv[1]), Path(sys.argv[2]))
