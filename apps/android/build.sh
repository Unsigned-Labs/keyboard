#!/bin/bash

set -e
cd "$(dirname "$0")"

echo "Building Keyboard by Unsigned for Android..."
echo ""

# Gradle builds the Rust engine too (bindings/android/build.sh) whenever its sources change.
if [ ! -f "gradlew" ]; then
    echo "Gradle wrapper not found. Please run from Android Studio or install Gradle."
    exit 1
fi

chmod +x gradlew
./gradlew assembleRelease

echo ""
echo "Build completed successfully!"
echo "APK location: app/build/outputs/apk/release/app-release-unsigned.apk"
echo ""
echo "To sign the APK, run:"
echo "  ./gradlew assembleRelease"
echo "  # Then sign with your keystore"
echo ""
