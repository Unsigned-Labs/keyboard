#!/usr/bin/env bash
# Sign an unsigned release APK locally with zipalign + apksigner, verify the signature,
# and print the final APK SHA-256 and signing certificate fingerprint.
#
# Keystore passwords are never passed on the command line: apksigner prompts interactively
# (or reads your local untracked apps/android/keystore.properties when --keystore-properties
# is explicitly passed).
#
# Usage:
#   tools/sign-release-apk.sh <unsigned.apk> [signed-out.apk]
#   KEYSTORE_PATH=/path/to/release.jks KEY_ALIAS=release tools/sign-release-apk.sh <unsigned.apk> [signed-out.apk]
set -euo pipefail

usage() {
  echo "Usage: $0 [--keystore <path>] [--alias <alias>] [--keystore-properties <file>] <unsigned.apk> [signed-out.apk]" >&2
  exit 2
}

KEYSTORE_PATH="${KEYSTORE_PATH:-}"
KEY_ALIAS="${KEY_ALIAS:-}"
KEYSTORE_PROPS=""

while [ $# -gt 0 ]; do
  case "$1" in
    --keystore)
      KEYSTORE_PATH="${2:-}"; shift 2 ;;
    --alias)
      KEY_ALIAS="${2:-}"; shift 2 ;;
    --keystore-properties)
      KEYSTORE_PROPS="${2:-}"; shift 2 ;;
    -h|--help)
      usage ;;
    --)
      shift; break ;;
    -*)
      echo "Unknown option: $1" >&2; usage ;;
    *)
      break ;;
  esac
done

[ $# -ge 1 ] && [ $# -le 2 ] || usage
UNSIGNED_APK="$1"
[ -f "$UNSIGNED_APK" ] || { echo "Error: file not found: $UNSIGNED_APK" >&2; exit 1; }

if [ $# -eq 2 ]; then
  SIGNED_APK="$2"
else
  SIGNED_APK="${UNSIGNED_APK%-unsigned.apk}.apk"
  if [ "$SIGNED_APK" = "$UNSIGNED_APK" ]; then
    SIGNED_APK="${UNSIGNED_APK%.apk}-signed.apk"
  fi
fi

find_tool() {
  local name="$1"
  if command -v "$name" >/dev/null 2>&1; then
    command -v "$name"
    return 0
  fi
  local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  if [ -n "$sdk" ] && [ -d "$sdk/build-tools" ]; then
    local found
    found=$(find "$sdk/build-tools" -maxdepth 2 -name "$name" -type f 2>/dev/null | sort -V | tail -n1 || true)
    if [ -n "$found" ]; then
      printf '%s\n' "$found"
      return 0
    fi
  fi
  echo "Error: $name not found. Install Android SDK build-tools or set ANDROID_HOME." >&2
  exit 1
}

ZIPALIGN=$(find_tool zipalign)
APKSIGNER=$(find_tool apksigner)

echo "Input unsigned APK SHA-256:"
sha256sum "$UNSIGNED_APK"

TMP_DIR=$(mktemp -d)
trap 'rm -rf "$TMP_DIR"' EXIT
ALIGNED_APK="$TMP_DIR/aligned.apk"

echo "Aligning APK..."
"$ZIPALIGN" -f -p 4 "$UNSIGNED_APK" "$ALIGNED_APK"
"$ZIPALIGN" -c -v 4 "$ALIGNED_APK" >/dev/null

SIGN_ARGS=(
  sign
  --v1-signing-enabled true
  --v2-signing-enabled true
  --v3-signing-enabled true
  --out "$SIGNED_APK"
)

if [ -n "$KEYSTORE_PROPS" ]; then
  [ -f "$KEYSTORE_PROPS" ] || { echo "Error: keystore properties not found: $KEYSTORE_PROPS" >&2; exit 1; }
  props_dir=$(cd "$(dirname "$KEYSTORE_PROPS")" && pwd)
  read_prop() {
    sed -nE "s/^[[:space:]]*$1[[:space:]]*=[[:space:]]*(.*)/\1/p" "$KEYSTORE_PROPS" | head -n1 | tr -d '\r'
  }
  prop_store=$(read_prop storeFile)
  prop_alias=$(read_prop keyAlias)
  prop_ks_pass=$(read_prop storePassword)
  prop_key_pass=$(read_prop keyPassword)
  if [ "${prop_store#/}" = "$prop_store" ]; then
    # Android build.gradle resolves storeFile relative to apps/android/app/
    if [ -f "$props_dir/app/$prop_store" ]; then
      prop_store="$props_dir/app/$prop_store"
    else
      prop_store="$props_dir/$prop_store"
    fi
  fi
  [ -f "$prop_store" ] || { echo "Error: keystore not found at $prop_store" >&2; exit 1; }
  KS_PASS_FILE="$TMP_DIR/ks.pass"
  KEY_PASS_FILE="$TMP_DIR/key.pass"
  chmod 700 "$TMP_DIR"
  printf '%s\n' "$prop_ks_pass" > "$KS_PASS_FILE"
  printf '%s\n' "$prop_key_pass" > "$KEY_PASS_FILE"
  chmod 600 "$KS_PASS_FILE" "$KEY_PASS_FILE"
  SIGN_ARGS+=(
    --ks "$prop_store"
    --ks-key-alias "$prop_alias"
    --ks-pass "file:$KS_PASS_FILE"
    --key-pass "file:$KEY_PASS_FILE"
  )
else
  if [ -z "$KEYSTORE_PATH" ]; then
    read -r -p "Path to release keystore (.jks/.keystore): " KEYSTORE_PATH
  fi
  [ -f "$KEYSTORE_PATH" ] || { echo "Error: keystore not found: $KEYSTORE_PATH" >&2; exit 1; }
  SIGN_ARGS+=(--ks "$KEYSTORE_PATH")
  if [ -n "$KEY_ALIAS" ]; then
    SIGN_ARGS+=(--ks-key-alias "$KEY_ALIAS")
  fi
fi

echo "Signing APK..."
"$APKSIGNER" "${SIGN_ARGS[@]}" "$ALIGNED_APK"

echo ""
echo "Verifying signed APK..."
"$APKSIGNER" verify --print-certs "$SIGNED_APK"
echo ""
echo "Signed APK ready:"
ls -lh "$SIGNED_APK"
sha256sum "$SIGNED_APK" | tee "${SIGNED_APK}.sha256"
