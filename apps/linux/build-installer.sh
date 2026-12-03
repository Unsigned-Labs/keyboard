#!/usr/bin/env bash
# Builds a single-file universal Linux installer (`package/unsigned-keyboard-linux-x86_64.run`).
# Users download ONE file, mark it executable (chmod +x or "Allow executing as program"), and run it.
set -euo pipefail

VERSION="${VERSION:-1.2.0}"
ARCH="${ARCH:-$(uname -m)}"
OUT_DIR="package"
PAYLOAD_TAR="${OUT_DIR}/unsigned-keyboard-linux-${VERSION}.tar.gz"
INSTALLER="${OUT_DIR}/unsigned-keyboard-linux-${ARCH}.run"

if [ ! -f "$PAYLOAD_TAR" ]; then
  echo "Building tarball first..."
  VERSION="$VERSION" ./package.sh
fi

cat > "$INSTALLER" << 'HEADER'
#!/usr/bin/env bash
# Unsigned Keyboard — Universal Linux Installer
# Works per-user (no sudo required) or system-wide when run with sudo.
set -euo pipefail

echo "============================================"
echo "  Unsigned Keyboard — Universal Installer"
echo "============================================"
echo ""

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

ARCHIVE_LINE=$(awk '/^__ARCHIVE_BELOW__$/{print NR + 1; exit 0;}' "$0")
tail -n +"$ARCHIVE_LINE" "$0" | tar -xz -C "$TMP_DIR"
SRC="$TMP_DIR/unsigned-keyboard-linux"

if [ "$EUID" -eq 0 ]; then
  BIN_DIR="/usr/local/bin"
  SHARE_DIR="/usr/share/unsigned-keyboard"
  LIBEXEC_DIR="/usr/libexec"
else
  BIN_DIR="${HOME}/.local/bin"
  SHARE_DIR="${XDG_DATA_HOME:-${HOME}/.local/share}/unsigned-keyboard"
  LIBEXEC_DIR="${SHARE_DIR}/libexec"
fi

mkdir -p "$BIN_DIR" "$SHARE_DIR/bundled-packs" "$LIBEXEC_DIR"

echo "Installing binary to $BIN_DIR..."
install -m755 "$SRC/ibus-engine-unsigned" "$BIN_DIR/ibus-engine-unsigned"
ln -sf "$BIN_DIR/ibus-engine-unsigned" "$BIN_DIR/unsigned-keyboard"

echo "Installing bundled packs to $SHARE_DIR/bundled-packs..."
rm -rf "$SHARE_DIR/bundled-packs"
mkdir -p "$SHARE_DIR/bundled-packs"
cp -a "$SRC/packs/." "$SHARE_DIR/bundled-packs/"

echo "Installing IBus & Fcitx5 wrappers to $LIBEXEC_DIR..."
install -m755 "$SRC/ibus-engine-unsigned.py" "$LIBEXEC_DIR/ibus-engine-unsigned.py"
if [ -f "$SRC/fcitx5-engine-unsigned.py" ]; then
  install -m755 "$SRC/fcitx5-engine-unsigned.py" "$LIBEXEC_DIR/fcitx5-engine-unsigned.py"
fi

echo ""
echo "Configuring input method framework (auto-detecting IBus / Fcitx5)..."
if ! "$BIN_DIR/unsigned-keyboard" setup --framework auto --bin "$BIN_DIR/ibus-engine-unsigned" --wrappers "$LIBEXEC_DIR"; then
  echo ""
  echo "Automatic framework setup reported missing prerequisites (see diagnostics below)."
fi

echo ""
"$BIN_DIR/unsigned-keyboard" doctor || true

if [[ ":$PATH:" != *":$BIN_DIR:"* ]]; then
  echo ""
  echo "Tip: Add $BIN_DIR to your PATH to run \`unsigned-keyboard\` from any terminal."
fi

echo ""
echo "Done! Run \`unsigned-keyboard registry list\` to browse signed offline voice & translate models."
exit 0
__ARCHIVE_BELOW__
HEADER

cat "$PAYLOAD_TAR" >> "$INSTALLER"
chmod +x "$INSTALLER"
echo "Universal installer created: $INSTALLER ($(du -h "$INSTALLER" | cut -f1))"
