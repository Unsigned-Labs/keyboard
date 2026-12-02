#!/usr/bin/env python3
"""Run after JNI cargo build and Gradle compileDebugKotlin/copyPacks (uses real compiled classes)."""
import os
from pathlib import Path
import re
import subprocess
import tempfile

root = Path(__file__).resolve().parents[3]
app = root / 'apps/android/app'
gradle = Path(os.environ.get('GRADLE_USER_HOME', str(Path.home() / '.gradle')))
jars = []
for pattern in ['modules-2/files-2.1/org.json/json/*/*/json-*.jar',
                'modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/1.9.*/*/kotlin-stdlib-*.jar']:
    matches = sorted((gradle / 'caches').glob(pattern))
    if not matches:
        raise SystemExit('Missing Gradle dependency: ' + pattern)
    jars.append(str(matches[-1]))
java_home = os.environ.get('JAVA_HOME')
java = str(Path(java_home) / 'bin/java') if java_home else 'java'
javac = str(Path(java_home) / 'bin/javac') if java_home else 'javac'
classes = app / 'build/tmp/kotlin-classes/debug'
cp = os.pathsep.join([str(classes), *jars])
with tempfile.TemporaryDirectory(prefix='unsigned-jni-smoke-') as output:
    subprocess.run([javac, '-cp', cp, '-d', output, str(Path(__file__).with_name('EngineSmoke.java')),
                    str(Path(__file__).with_name('NativeLayoutSmoke.java')),
                    str(Path(__file__).with_name('GestureSmoke.java'))], check=True)
    subprocess.run([java, '-ea', '-Djava.library.path=' + str(root / 'bindings/android/target/debug'),
                    '-cp', os.pathsep.join([output, cp]), 'GestureSmoke',
                    os.environ.get('GESTURE_PACK_FIXTURE_DIR', str(app / 'build/generated/packAssets/packs'))], check=True)
    if os.environ.get('BANGLA_PACK_FIXTURE_DIR'):
        subprocess.run([java, '-ea', '-Djava.library.path=' + str(root / 'bindings/android/target/debug'),
                        '-cp', os.pathsep.join([output, cp]), 'NativeLayoutSmoke', os.environ['BANGLA_PACK_FIXTURE_DIR'],
                        str(root / 'bindings/tests/bangla-native-cases.json'), str(app / 'build/generated/packAssets/packs')], check=True)
    subprocess.run([java, '-ea', '-Djava.library.path=' + str(root / 'bindings/android/target/debug'),
                    '-cp', os.pathsep.join([output, cp]), 'EngineSmoke', str(app / 'build/generated/packAssets/packs'),
                    *([os.environ['PACK_FIXTURE_DIR']] if os.environ.get('PACK_FIXTURE_DIR') else [])], check=True)

# Every Kotlin external must have an unmangled native export, identically across ABIs.
ndk = Path(os.environ['ANDROID_NDK_HOME'])
nm = ndk / 'toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-nm'
expected = set(re.findall(r'external fun (\w+)\(', (app / 'src/main/kotlin/in/unsigned/keyboard/Engine.kt').read_text()))
for abi in ['arm64-v8a', 'armeabi-v7a', 'x86_64']:
    lib = app / 'src/main/jniLibs' / abi / 'libtransliterator.so'
    exports = subprocess.check_output([nm, '-D', '--defined-only', lib], text=True)
    actual = set(re.findall(r'Java_in_unsigned_keyboard_Engine_(\w+)', exports))
    assert actual == expected, (abi, sorted(expected - actual), sorted(actual - expected))
    print(abi + ': ' + str(len(actual)) + ' JNI exports match Kotlin', flush=True)
