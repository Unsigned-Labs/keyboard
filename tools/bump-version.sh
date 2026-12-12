#!/usr/bin/env bash
# Bump version numbers for a single release track (android, linux or extension).
# Usage:
#   tools/bump-version.sh android 1.3.0
#   tools/bump-version.sh linux 1.2.1
#   tools/bump-version.sh extension 1.1.0
set -euo pipefail

if [ $# -ne 2 ]; then
  echo "Usage: $0 <android|linux|extension> <X.Y.Z>" >&2
  exit 2
fi

TRACK="$1"
VERSION="$2"

if ! [[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  echo "Error: version must match X.Y.Z (got '$VERSION')" >&2
  exit 2
fi

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

# set_version <file> <ERE with the text before the version as group 1 and after it as group 2>
set_version() {
  local file="$REPO_ROOT/$1"
  if [ "$(grep -Ec "$2" "$file")" != 1 ]; then
    echo "Error: $1 has no single version matching $2" >&2
    exit 1
  fi
  sed -i -E "s|$2|\1${VERSION}\2|" "$file"
}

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
    # apps/linux/Cargo.toml is the source; package.sh, build-installer.sh, nfpm.yaml (via the
    # release workflow) and the Fcitx5 CMake project read it. These files can't, so they are set here.
    set_version apps/linux/Cargo.toml '^(version = ")[0-9]+\.[0-9]+\.[0-9]+(")'
    set_version apps/linux/gui/Cargo.toml '^(version = ")[0-9]+\.[0-9]+\.[0-9]+(")'
    set_version apps/linux/ibus-engine-unsigned.py '^(ENGINE_VERSION = ")[0-9]+\.[0-9]+\.[0-9]+(")'
    set_version apps/linux/unsigned.xml '(<version>)[0-9]+\.[0-9]+\.[0-9]+(</version>)'
    echo "Linux: version ${VERSION}"
    echo "Next: update CHANGELOG.md with ## [linux-v${VERSION}], then tag linux-v${VERSION}"
    ;;
  extension)
    set_version apps/extension/package.json '^(  "version": ")[0-9.]+(",)$'
    set_version apps/extension/package-lock.json '^(  "version": ")[0-9.]+(",)$'
    # The lockfile's root package (`"": {`) repeats the version.
    LOCK="$REPO_ROOT/apps/extension/package-lock.json"
    if ! sed -n '/^    "": {/,/^      "version": /p' "$LOCK" | grep -Eq '^      "version": "[0-9.]+",$'; then
      echo "Error: apps/extension/package-lock.json has no root package version" >&2
      exit 1
    fi
    sed -i -E '/^    "": \{/,/^      "version": / s|^(      "version": ")[0-9.]+(",)$|\1'"${VERSION}"'\2|' "$LOCK"
    set_version apps/extension/src/manifest.chrome.json '^( +"version": ")[0-9.]+(",)$'
    set_version apps/extension/src/manifest.firefox.json '^( +"version": ")[0-9.]+(",)$'
    echo "Browser extension: version ${VERSION}"
    echo "Next: update CHANGELOG.md with ## [extension-v${VERSION}], then tag extension-v${VERSION}"
    ;;
  *)
    echo "Error: unknown track '$TRACK' (expected 'android', 'linux' or 'extension')" >&2
    exit 2
    ;;
esac
