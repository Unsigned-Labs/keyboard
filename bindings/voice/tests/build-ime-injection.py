#!/usr/bin/env python3
"""Build the disposable in-process audio-injection instrumentation for the debug IME.

    build-ime-injection.py SPEECH_PCM OUT_DIR

SPEECH_PCM is licensed signed 16-bit mono 16 kHz PCM (e.g. the pinned samples/jfk.wav frames).
The APK is signed with the repository's public debug key so it can instrument
in.unsigned.keyboard.debug. Output stays outside Git. Requires SDK build-tools 34 and JDK 17.
Results obtained with it are labelled "injected audio", never live-microphone acceptance.
"""
import argparse
import os
import subprocess
import zipfile
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pcm", type=Path)
    parser.add_argument("out", type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[3]
    out = args.out.resolve()
    (out / "classes").mkdir(parents=True, exist_ok=True)
    (out / "dex").mkdir(exist_ok=True)
    sdk = Path(os.environ["ANDROID_HOME"])
    java = Path(os.environ["JAVA_HOME"]) / "bin"
    tools = sdk / "build-tools/34.0.0"
    android = sdk / "platforms/android-34/android.jar"
    subprocess.run([str(java / "javac"), "-source", "8", "-target", "8", "-classpath", str(android), "-d", str(out / "classes"),
                    str(Path(__file__).parent / "android/ImeAudioInjection.java")], check=True)
    manifest = out / "AndroidManifest.xml"
    manifest.write_text('''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.unsigned.voiceinjection">
    <uses-sdk android:minSdkVersion="24" android:targetSdkVersion="34"/>
    <application android:label="Voice injection test" android:hasCode="true"/>
    <instrumentation android:name="dev.unsigned.voiceinjection.ImeAudioInjection" android:targetPackage="in.unsigned.keyboard.debug"/>
</manifest>''')
    base = out / "base.apk"
    subprocess.run([str(tools / "aapt2"), "link", "-I", str(android), "--manifest", str(manifest), "-o", str(base)], check=True)
    subprocess.run([str(tools / "d8"), "--min-api", "24", "--lib", str(android), "--output", str(out / "dex"),
                    *map(str, (out / "classes").rglob("*.class"))], check=True)
    with zipfile.ZipFile(base, "a") as target:
        target.write(out / "dex/classes.dex", "classes.dex")
        target.write(args.pcm, "assets/speech.pcm")
    aligned = out / "aligned.apk"
    subprocess.run([str(tools / "zipalign"), "-f", "4", str(base), str(aligned)], check=True)
    apk = out / "voice-injection.apk"
    subprocess.run([str(tools / "apksigner"), "sign", "--ks", str(root / "apps/android/app/debug.keystore"),
                    "--ks-pass", "pass:android", "--ks-key-alias", "androiddebugkey", "--key-pass", "pass:android",
                    "--out", str(apk), str(aligned)], check=True)
    print(apk)


if __name__ == "__main__":
    main()
