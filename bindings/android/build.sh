#!/bin/bash
# Builds libtransliterator.so into apps/android/app/src/main/jniLibs/<abi>/. The Android Gradle
# build runs this (task buildJniLibs) whenever the engine sources change, with ANDROID_NDK_HOME
# and ANDROID_ABIS taken from the app's NDK version and ABI filters.

set -e
cd "$(dirname "$0")"

echo "Building Android JNI bindings..."
echo ""

# Check if cargo-ndk is installed
if ! command -v cargo-ndk &> /dev/null; then
    echo "cargo-ndk is not installed. Installing..."
    cargo install cargo-ndk --locked
fi

# Check if Android NDK is set up
if [ -z "$ANDROID_NDK_HOME" ] && [ -z "$NDK_HOME" ]; then
    echo "Error: Android NDK not found."
    echo "Please set ANDROID_NDK_HOME or NDK_HOME environment variable"
    echo ""
    echo "Example:"
    echo "  export ANDROID_NDK_HOME=~/Android/Sdk/ndk/26.1.10909125"
    exit 1
fi

NDK_PATH="${ANDROID_NDK_HOME:-$NDK_HOME}"
echo "Using NDK: $NDK_PATH"
echo ""

ABIS="${ANDROID_ABIS:-arm64-v8a armeabi-v7a x86_64}"
triple() {
    case "$1" in
        arm64-v8a) echo aarch64-linux-android ;;
        armeabi-v7a) echo armv7-linux-androideabi ;;
        x86_64) echo x86_64-linux-android ;;
        x86) echo i686-linux-android ;;
        *) echo "Unknown Android ABI: $1" >&2; return 1 ;;
    esac
}

# Add the Rust targets that are missing.
INSTALLED=$(rustup target list --installed)
for abi in $ABIS; do
    target=$(triple "$abi")
    if ! grep -qx "$target" <<< "$INSTALLED"; then
        echo "Adding Rust target $target..."
        rustup target add "$target"
    fi
done

# The libraries are copied from the target directory because the `cargo ndk -o` copy step strips
# the JNI exports in cargo-ndk 4.
TARGET_DIR="${CARGO_TARGET_DIR:-target}"
JNI_LIBS=../../apps/android/app/src/main/jniLibs
for abi in $ABIS; do
    echo ""
    echo "Building for $abi..."
    cargo ndk -t "$abi" build --release
    mkdir -p "$JNI_LIBS/$abi"
    cp "$TARGET_DIR/$(triple "$abi")/release/libtransliterator.so" "$JNI_LIBS/$abi/"
done

echo ""
echo "Build completed successfully!"
echo "Native libraries location: apps/android/app/src/main/jniLibs/"
echo ""
for abi in $ABIS; do
    ls -lh "$JNI_LIBS/$abi/libtransliterator.so"
done
echo ""
