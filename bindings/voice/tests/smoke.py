#!/usr/bin/env python3
"""Exercise the actual Java -> JNI -> whisper.cpp path using an operator-provided GGML.

No network calls and no substitute/fake decoder. Model weights must be obtained by
server-side preparation, never by the keyboard. Output/build files belong outside Git.
The licensed speech fixture is samples/jfk.wav from the pinned whisper.cpp source that the
CMake build fetches and checks (bindings/voice/deps.cmake).
"""
import argparse
import os
from pathlib import Path
import subprocess
import wave


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[3]
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    java = Path(os.environ["JAVA_HOME"]) / "bin"
    subprocess.run(["cmake", "-S", str(root / "bindings/voice"), "-B", str(out / "native"),
                    "-G", "Ninja", "-DCMAKE_BUILD_TYPE=Release"], check=True)
    subprocess.run(["cmake", "--build", str(out / "native"), "--target", "voice_whisper", "-j", "4"], check=True)
    classes = out / "java"
    classes.mkdir(exist_ok=True)
    subprocess.run([str(java / "javac"), "-d", str(classes),
                    str(root / "apps/android/app/src/main/java/in/unsigned/keyboard/voice/NativeWhisper.java"),
                    *map(str, Path(__file__).parent.glob("*.java"))], check=True)
    with wave.open(str(out / "native/_deps/whisper-src/samples/jfk.wav"), "rb") as fixture:
        if (fixture.getnchannels(), fixture.getsampwidth(), fixture.getframerate()) != (1, 2, 16000):
            raise ValueError("Pinned speech fixture must be mono signed16 PCM at 16 kHz")
        pcm = out / "jfk.pcm"
        pcm.write_bytes(fixture.readframes(fixture.getnframes()))
    subprocess.run([str(java / "java"), "-Xcheck:jni", "-Djava.library.path=" + str(out / "native"),
                    "-cp", str(classes), "in.unsigned.keyboard.voice.NativeWhisperSmoke",
                    str(args.model.resolve()), str(pcm)], check=True, timeout=180)


if __name__ == "__main__":
    main()
