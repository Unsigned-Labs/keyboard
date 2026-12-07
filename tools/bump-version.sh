#!/usr/bin/env bash
# Bump version numbers for a single release track (android or linux).
# Usage:
#   tools/bump-version.sh android 1.3.0
#   tools/bump-version.sh linux 1.2.1
set -euo pipefail

if [ $# -ne 2 ]; then
  echo "Usage: $0 <android|linux> <X.Y.Z>" >&2
  exit 2
fi

TRACK="$1"
VERSION="$2"

if ! [[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  echo "Error: version must match X.Y.Z (got '$VERSION')" >&2
  exit 2
fi

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

case "$TRACK" in
  android)
    GRADLE="$REPO_ROOT/apps/android/app/build.gradle"
    OLD_CODE=$(sed -nE 's/^[[:space:]]*versionCode[[:space:]]+([0-9]+).*/\1/p' "$GRADLE" | head -n1)
    OLD_NAME=$(sed -nE 's/^[[:space:]]*versionName[[:space:]]+"([^"]+)".*/\1/p' "$GRADLE" | head -n1)
    if [ -z "$OLD_CODE" ]; then
      echo "Error: could not read versionCode from $GRADLE" >&2
      exit 1
    fi
    NEW_CODE=$((OLD_CODE + 1))
    sed -i -E "s/^([[:space:]]*versionCode[[:space:]]+)[0-9]+/\1${NEW_CODE}/" "$GRADLE"
    sed -i -E "s/^([[:space:]]*versionName[[:space:]]+\")[^\"]+\"/\1${VERSION}\"/" "$GRADLE"
    echo "Android: versionName ${OLD_NAME} -> ${VERSION}, versionCode ${OLD_CODE} -> ${NEW_CODE}"
    echo "Next: update CHANGELOG.md with ## [android-v${VERSION}], then tag android-v${VERSION}"
    ;;
  linux)
    sed -i -E "s/^version = \"[0-9]+\.[0-9]+\.[0-9]+\"/version = \"${VERSION}\"/" "$REPO_ROOT/apps/linux/Cargo.toml"
    sed -i -E "s/^version = \"[0-9]+\.[0-9]+\.[0-9]+\"/version = \"${VERSION}\"/" "$REPO_ROOT/apps/linux/gui/Cargo.toml"
    sed -i -E "s/^(project\(fcitx5-unsigned VERSION )[0-9]+\.[0-9]+\.[0-9]+/\1${VERSION}/" "$REPO_ROOT/apps/linux/fcitx5/CMakeLists.txt"
    sed -i -E "s/^(VERSION[[:space:]]*=[[:space:]]*\")[0-9]+\.[0-9]+\.[0-9]+\"/\1${VERSION}\"/" "$REPO_ROOT/apps/linux/ibus-engine-unsigned.py"
    sed -i -E "s|<version>[0-9]+\.[0-9]+\.[0-9]+</version>|<version>${VERSION}</version>|" "$REPO_ROOT/apps/linux/unsigned.xml"
    sed -i -E "s/^VERSION=\"\$\{VERSION:-[0-9]+\.[0-9]+\.[0-9]+\}\"/VERSION=\"\$\{VERSION:-${VERSION}\}\"/" "$REPO_ROOT/apps/linux/package.sh"
    sed -i -E "s/^VERSION=\"\$\{VERSION:-[0-9]+\.[0-9]+\.[0-9]+\}\"/VERSION=\"\$\{VERSION:-${VERSION}\}\"/" "$REPO_ROOT/apps/linux/build-installer.sh"
    sed -i -E "s/^version: \"\$\{VERSION:-[0-9]+\.[0-9]+\.[0-9]+\}\"/version: \"\$\{VERSION:-${VERSION}\}\"/" "$REPO_ROOT/apps/linux/nfpm.yaml"
    echo "Linux: bumped 8 version references to ${VERSION}"
    echo "Next: update CHANGELOG.md with ## [linux-v${VERSION}], then tag linux-v${VERSION}"
    ;;
  *)
    echo "Error: unknown track '$TRACK' (expected 'android' or 'linux')" >&2
    exit 2
    ;;
esac
