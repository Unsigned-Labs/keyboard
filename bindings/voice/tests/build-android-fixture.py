#!/usr/bin/env python3
"""Build a disposable Android decoder-boundary fixture; no models or downloads.

Requires an already built IME debug APK, SDK build-tools 34, JDK17, and an output
folder outside Git. Reuses the exact packaged x86_64 JNI bytes from the IME APK.
This is a test APK, signed with the repository's public Android debug key only.
"""
import argparse
from pathlib import Path
import os
import subprocess
import zipfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("ime_apk", type=Path)
    parser.add_argument("out", type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[3]
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    sdk = Path(os.environ["ANDROID_HOME"])
    java = Path(os.environ["JAVA_HOME"]) / "bin"
    tools = sdk / "build-tools/34.0.0"
    android = sdk / "platforms/android-34/android.jar"
    classes, dex = out / "classes", out / "dex"
    classes.mkdir(exist_ok=True)
    dex.mkdir(exist_ok=True)
    source = root / "apps/android/app/src/main/java/in/unsigned/keyboard/voice/NativeWhisper.java"
    fixture = Path(__file__).parent / "android/AndroidVoiceFixture.java"
    subprocess.run([str(java / "javac"), "-source", "8", "-target", "8", "-classpath", str(android),
                    "-d", str(classes), str(source), str(fixture)], check=True)
    manifest = out / "AndroidManifest.xml"
    manifest.write_text('''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.unsigned.voicefixture">
    <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="34"/>
    <application android:label="Offline voice decoder test" android:hasCode="true" android:extractNativeLibs="true"/>
    <instrumentation android:name="dev.unsigned.voicefixture.AndroidVoiceFixture" android:targetPackage="dev.unsigned.voicefixture"/>
</manifest>''')
    base = out / "base.apk"
    subprocess.run([str(tools / "aapt2"), "link", "-I", str(android), "--manifest", str(manifest), "-o", str(base)], check=True)
    subprocess.run([str(tools / "d8"), "--min-api", "26", "--lib", str(android), "--output", str(dex),
                    *map(str, classes.rglob("*.class"))], check=True)
    with zipfile.ZipFile(base, "a") as target, zipfile.ZipFile(args.ime_apk) as ime:
        target.write(dex / "classes.dex", "classes.dex")
        for name in ["libvoice_whisper.so", "libc++_shared.so"]:
            path = "lib/x86_64/" + name
            target.writestr(path, ime.read(path))
    aligned = out / "aligned.apk"
    subprocess.run([str(tools / "zipalign"), "-f", "4", str(base), str(aligned)], check=True)
    apk = out / "voice-fixture.apk"
    subprocess.run([str(tools / "apksigner"), "sign", "--ks", str(root / "apps/android/app/debug.keystore"),
                    "--ks-pass", "pass:android", "--ks-key-alias", "androiddebugkey", "--key-pass", "pass:android",
                    "--out", str(apk), str(aligned)], check=True)
    subprocess.run([str(tools / "apksigner"), "verify", str(apk)], check=True)
    print(apk)


if __name__ == "__main__":
    main()
