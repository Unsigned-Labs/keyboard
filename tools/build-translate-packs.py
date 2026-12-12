#!/usr/bin/env python3
"""Build translation pack directories for the registry from operator-supplied IndicTrans2 files.

    tools/build-translate-packs.py UPSTREAM_DIR OUT_DIR

UPSTREAM_DIR holds one sub-directory per model named in tools/data/translate/models.json
(`en-indic`, `indic-en`) with the upstream files listed there; each must match its recorded size
and SHA-256 exactly. This tool never downloads anything.

The upstream PyTorch weights are converted to the CTranslate2 format (int8) with the
`ctranslate2` Python package at the version pinned in models.json, plus `numpy` and
`safetensors` (or `torch` for a `pytorch_model.bin`). The converted files must reproduce the
SHA-256 values recorded in models.json, so every operator publishes identical bytes. OUT_DIR
receives one pack directory per entry (pack.json, model files, LICENSE, PROVENANCE.md), ready
for `packtool registry <catalog> OUT_DIR/*`. Keep OUT_DIR outside Git: weights are never
committed or bundled into apps.
"""
import hashlib
import json
import os
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
DATA = ROOT / "data" / "translate"

# Files the app reads, in pack order. The CTranslate2 directory files keep their upstream names.
CT2_FILES = ["model.bin", "config.json", "source_vocabulary.json", "target_vocabulary.json"]


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def file_entry(path: Path, name: str) -> dict:
    return {"path": name, "sha256": sha256(path), "size": path.stat().st_size}


def check_upstream(directory: Path, files: dict) -> None:
    for name, expected in files.items():
        path = directory / name
        if not path.is_file() or path.is_symlink():
            raise SystemExit(f"{path}: missing (supply the upstream file; this tool does not download)")
        if path.stat().st_size != expected["size"] or sha256(path) != expected["sha256"]:
            raise SystemExit(f"{path}: size/SHA-256 differ from models.json; refusing to publish")


def load_weights(directory: Path, files: dict):
    """Name -> float32 numpy array from the pinned upstream weights file."""
    if "model.safetensors" in files:
        from safetensors.numpy import load_file

        return load_file(str(directory / "model.safetensors"))
    import torch

    state = torch.load(str(directory / "pytorch_model.bin"), map_location="cpu", weights_only=True)
    return {name: tensor.float().numpy() for name, tensor in state.items()}


def vocabulary(path: Path) -> list:
    tokens = json.loads(path.read_text(encoding="utf-8"))
    ordered = sorted(tokens.items(), key=lambda item: item[1])
    if [index for _, index in ordered] != list(range(len(ordered))):
        raise SystemExit(f"{path}: token ids are not 0..n-1")
    # CTranslate2 calls the padding token <blank>.
    return ["<blank>" if token == "<pad>" else token for token, _ in ordered]


def convert(directory: Path, model: dict, output: Path) -> None:
    """IndicTrans2 (Hugging Face port of the fairseq model) -> CTranslate2 TransformerSpec."""
    import ctranslate2
    import numpy as np
    from ctranslate2.converters import utils
    from ctranslate2.converters.converter import Converter
    from ctranslate2.specs import common_spec, transformer_spec

    if ctranslate2.__version__ != model["converter"]["ctranslate2"]:
        raise SystemExit(f"needs ctranslate2=={model['converter']['ctranslate2']} (found {ctranslate2.__version__})")
    arch = model["architecture"]
    weights = load_weights(directory, model["files"])

    def tensor(name):
        return np.ascontiguousarray(weights[name], dtype=np.float32)

    def linear(spec, prefix):
        spec.weight = tensor(prefix + ".weight")
        spec.bias = tensor(prefix + ".bias")

    def norm(spec, prefix):
        spec.gamma = tensor(prefix + ".weight")
        spec.beta = tensor(prefix + ".bias")

    def attention(spec, prefix, self_attention):
        if self_attention:
            parts = [common_spec.LinearSpec() for _ in range(3)]
            for part, name in zip(parts, ["q_proj", "k_proj", "v_proj"]):
                linear(part, f"{prefix}.{name}")
            utils.fuse_linear(spec.linear[0], parts)
        else:
            linear(spec.linear[0], f"{prefix}.q_proj")
            parts = [common_spec.LinearSpec() for _ in range(2)]
            for part, name in zip(parts, ["k_proj", "v_proj"]):
                linear(part, f"{prefix}.{name}")
            utils.fuse_linear(spec.linear[1], parts)
        linear(spec.linear[-1], f"{prefix}.out_proj")

    def positions(count, dim):
        # fairseq/IndicTrans sinusoidal table; rows 0..padding_idx are skipped (offset 2).
        half = dim // 2
        scale = np.exp(np.arange(half, dtype=np.float32) * -(np.log(10000.0) / (half - 1)))
        angles = np.arange(count + 2, dtype=np.float32)[:, None] * scale[None, :]
        table = np.concatenate([np.sin(angles), np.cos(angles)], axis=1).astype(np.float32)
        return table[2:]

    def inputs(spec, prefix):
        spec.position_encodings.encodings = positions(arch["max_positions"], arch["d_model"])
        embeddings = spec.embeddings[0] if isinstance(spec.embeddings, list) else spec.embeddings
        embeddings.weight = tensor(prefix + ".embed_tokens.weight")
        spec.scale_embeddings = float(np.sqrt(arch["d_model"]))
        norm(spec.layernorm_embedding, prefix + ".layernorm_embedding")
        norm(spec.layer_norm, prefix + ".layer_norm")

    class IndicTransConverter(Converter):
        def _load(self):
            spec = transformer_spec.TransformerSpec.from_config(
                (arch["encoder_layers"], arch["decoder_layers"]),
                arch["heads"],
                pre_norm=True,
                activation=common_spec.Activation.GELU,
                layernorm_embedding=True,
            )
            inputs(spec.encoder, "model.encoder")
            for i, layer in enumerate(spec.encoder.layer):
                p = f"model.encoder.layers.{i}"
                attention(layer.self_attention, p + ".self_attn", True)
                norm(layer.self_attention.layer_norm, p + ".self_attn_layer_norm")
                linear(layer.ffn.linear_0, p + ".fc1")
                linear(layer.ffn.linear_1, p + ".fc2")
                norm(layer.ffn.layer_norm, p + ".final_layer_norm")
            inputs(spec.decoder, "model.decoder")
            spec.decoder.projection.weight = tensor("lm_head.weight")
            for i, layer in enumerate(spec.decoder.layer):
                p = f"model.decoder.layers.{i}"
                attention(layer.self_attention, p + ".self_attn", True)
                norm(layer.self_attention.layer_norm, p + ".self_attn_layer_norm")
                attention(layer.attention, p + ".encoder_attn", False)
                norm(layer.attention.layer_norm, p + ".encoder_attn_layer_norm")
                linear(layer.ffn.linear_0, p + ".fc1")
                linear(layer.ffn.linear_1, p + ".fc2")
                norm(layer.ffn.layer_norm, p + ".final_layer_norm")
            spec.register_source_vocabulary(vocabulary(directory / "dict.SRC.json"))
            spec.register_target_vocabulary(vocabulary(directory / "dict.TGT.json"))
            # IndicTransTokenizer appends </s> to the source; generation starts from </s> (id 2).
            spec.config.add_source_eos = True
            spec.config.decoder_start_token = "</s>"
            return spec

    IndicTransConverter().convert(str(output), quantization=model["converter"]["quantization"], force=True)


def build(upstream: Path, out: Path, spec_path: Path = DATA / "models.json", converted: dict | None = None) -> list[Path]:
    """`converted` maps a model key to an already converted CTranslate2 directory (tests)."""
    spec = json.loads(spec_path.read_text())
    licence = DATA / "indictrans2-LICENSE.txt"
    built = []
    for key, model in spec["models"].items():
        directory = upstream / key
        check_upstream(directory, model["files"])
        work = out / f".{key}-ct2"
        if converted and key in converted:
            work = converted[key]
        else:
            convert(directory, model, work)
        for name in CT2_FILES:
            expected = model["converted"].get(name)
            if expected is None or sha256(work / name) != expected:
                raise SystemExit(f"{work / name}: conversion output differs from models.json; refusing to publish")
        for pack in model["packs"]:
            target = out / pack["id"]
            if target.exists():
                shutil.rmtree(target)
            target.mkdir(parents=True)
            for name in CT2_FILES:
                try:
                    os.link(work / name, target / name)  # no second copy on the same filesystem
                except OSError:
                    shutil.copyfile(work / name, target / name)
            shutil.copyfile(directory / "model.SRC", target / "source.spm")
            shutil.copyfile(directory / "model.TGT", target / "target.spm")
            shutil.copyfile(licence, target / "LICENSE")
            previews = [f"{d['source']}->{d['target']}" for d in pack.get("preview_directions", [])]
            upstream_lines = "\n".join(
                f"- `{name}`: {info['size']} bytes, SHA-256 `{info['sha256']}`" for name, info in model["files"].items()
            )
            (target / "PROVENANCE.md").write_text(
                f"# {pack['name']}\n\n"
                f"Upstream model: {model['repository']} revision `{model['revision']}` (AI4Bharat IndicTrans2, "
                f"distilled). Model checkpoints: {spec['weights_license']} ({spec['weights_license_source']}); "
                "full licence in `LICENSE`.\n\n"
                f"Upstream files used:\n{upstream_lines}\n\n"
                f"Converted to CTranslate2 {model['converter']['ctranslate2']} ({model['converter']['quantization']}) by "
                "tools/build-translate-packs.py; `source.spm`/`target.spm` are the upstream SentencePiece models "
                "`model.SRC`/`model.TGT` unchanged.\n\n"
                f"Directions offered: {', '.join(s + '->' + t for s in pack['source_languages'] for t in pack['target_languages'] if s != t)}. "
                + (f"Published as a preview (clearly weaker, awaiting review): {', '.join(previews)}. " if previews else "")
                + f"Evaluation: {pack['evaluation']}\n"
            )
            files = [file_entry(target / name, name) for name in CT2_FILES + ["source.spm", "target.spm", "LICENSE", "PROVENANCE.md"]]
            manifest = {
                "format_version": 2,
                "id": pack["id"],
                "kind": "translation",
                "version": pack["version"],
                "name": pack["name"],
                "license": spec["weights_license"],
                "attribution": spec["attribution"],
                "engine": {"abi": 1},
                "files": files,
                "translation": {
                    "format": "ctranslate2",
                    "preprocessing": "indictrans2",
                    "source_languages": pack["source_languages"],
                    "target_languages": pack["target_languages"],
                },
            }
            if pack.get("preview_directions"):
                manifest["translation"]["preview_directions"] = pack["preview_directions"]
            (target / "pack.json").write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n")
            built.append(target)
            print(target)
        if not (converted and key in converted):
            shutil.rmtree(work)
    return built


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    build(Path(sys.argv[1]), Path(sys.argv[2]))
