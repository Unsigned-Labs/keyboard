#!/usr/bin/env python3
"""Exercise the actual Java -> JNI -> CTranslate2/SentencePiece path with operator-built packs.

    JAVA_HOME=/path/to/jdk17 python3 bindings/translate/tests/smoke.py \
        --en-indic en-indic.zip --indic-en indic-en.zip --out /scratch/translate

The packs come from tools/build-translate-packs.py + `packtool zip` (never from Git). The model
file regions are located with Python's zipfile, independently of the Rust verifier. No network
calls except CMake's pinned, hash-checked source fetch on the first build.
"""
import argparse
import os
import subprocess
import zipfile
from pathlib import Path

ENGINE_FILES = ["model.bin", "config.json", "source_vocabulary.json", "target_vocabulary.json", "source.spm", "target.spm"]


def regions(pack: Path, out: Path) -> Path:
    lines = []
    with zipfile.ZipFile(pack) as archive, pack.open("rb") as raw:
        for name in ENGINE_FILES:
            info = archive.getinfo(name)
            if info.compress_type != zipfile.ZIP_STORED:
                raise ValueError(f"{name} is compressed")
            raw.seek(info.header_offset)
            header = raw.read(30)
            offset = info.header_offset + 30 + int.from_bytes(header[26:28], "little") + int.from_bytes(header[28:30], "little")
            lines.append(f"{name} {offset} {info.file_size}")
    path = out / (pack.stem + ".regions")
    path.write_text("\n".join(lines) + "\n")
    return path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--en-indic", required=True, type=Path)
    parser.add_argument("--indic-en", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[3]
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    java = Path(os.environ["JAVA_HOME"]) / "bin"
    subprocess.run(["cmake", "-S", str(root / "bindings/translate"), "-B", str(out / "native"),
                    "-G", "Ninja", "-DCMAKE_BUILD_TYPE=Release"], check=True)
    subprocess.run(["cmake", "--build", str(out / "native"), "--target", "translate_ct2", "-j", "4"], check=True)
    classes = out / "java"
    classes.mkdir(exist_ok=True)
    subprocess.run([str(java / "javac"), "-d", str(classes),
                    str(root / "apps/android/app/src/main/java/in/unsigned/keyboard/translate/NativeTranslator.java"),
                    *map(str, Path(__file__).parent.glob("*.java"))], check=True)
    packs = [args.en_indic.resolve(), args.indic_en.resolve()]
    subprocess.run([str(java / "java"), "-Xcheck:jni", "-Djava.library.path=" + str(out / "native"),
                    "-cp", str(classes), "in.unsigned.keyboard.translate.NativeTranslatorSmoke",
                    str(packs[0]), str(regions(packs[0], out)), str(packs[1]), str(regions(packs[1], out))],
                   check=True, timeout=600)


if __name__ == "__main__":
    main()
