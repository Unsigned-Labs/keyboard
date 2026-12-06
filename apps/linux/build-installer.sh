#!/usr/bin/env bash
# Builds a single-file universal Linux installer (`package/unsigned-keyboard-linux-x86_64.run`).
# Users download ONE file, mark it executable (chmod +x or "Allow executing as program"), and run it.
set -euo pipefail

VERSION="${VERSION:-1.2.0}"
ARCH="${ARCH:-$(uname -m)}"
OUT_DIR="package"
PAYLOAD_TAR="${OUT_DIR}/unsigned-keyboard-linux-${VERSION}.tar.gz"
INSTALLER="${OUT_DIR}/unsigned-keyboard-linux-${ARCH}.run"

echo "Building fresh payload tarball..."
VERSION="$VERSION" ./package.sh

cat > "$INSTALLER" << 'HEADER'
#!/usr/bin/env bash
# Unsigned Keyboard — Universal Linux Installer
# Works per-user (no sudo required) or system-wide when run with sudo.
# When launched from a graphical file manager without a terminal, re-launches inside one.
set -euo pipefail

IN_GUI_TERM=0
if [ "${1:-}" = "--in-terminal" ]; then
  IN_GUI_TERM=1
  shift
elif [ ! -t 0 ] && [ ! -t 1 ] && [ -n "${DISPLAY:-}${WAYLAND_DISPLAY:-}" ]; then
  SELF="$(readlink -f "$0" 2>/dev/null || printf '%s' "$0")"
  for term in ghostty kitty foot alacritty wezterm konsole gnome-terminal xfce4-terminal x-terminal-emulator xterm; do
    if command -v "$term" >/dev/null 2>&1; then
      case "$term" in
        gnome-terminal) exec "$term" -- bash -c '"$1" --in-terminal' _ "$SELF" ;;
        wezterm)        exec "$term" start -- "$SELF" --in-terminal ;;
        konsole|xfce4-terminal|x-terminal-emulator|xterm|alacritty|ghostty)
                        exec "$term" -e "$SELF" --in-terminal ;;
        kitty|foot)     exec "$term" "$SELF" --in-terminal ;;
      esac
    fi
  done
fi

TMP_DIR=""
finish() {
  local code=$?
  [ -n "$TMP_DIR" ] && rm -rf "$TMP_DIR"
  if [ "$IN_GUI_TERM" -eq 1 ]; then
    echo ""
    read -rp "Press Enter to close..." _ || true
  fi
  exit "$code"
}
trap finish EXIT

echo "============================================"
echo "  Unsigned Keyboard — Universal Installer"
echo "============================================"
echo ""

TMP_DIR="$(mktemp -d)"

MARKER_LINE=$(LC_ALL=C grep -anm1 '^__ARCHIVE_BELOW__$' "$0" | cut -d: -f1)
ARCHIVE_LINE=$((MARKER_LINE + 1))
# Disable pipefail around tail|tar because tar exits as soon as gzip EOF is reached.
set +o pipefail
tail -n +"$ARCHIVE_LINE" "$0" | tar -xz -C "$TMP_DIR"
set -o pipefail
SRC="$TMP_DIR/unsigned-keyboard-linux"

if [ "$EUID" -eq 0 ]; then
  BIN_DIR="/usr/local/bin"
  SHARE_DIR="/usr/share/unsigned-keyboard"
  PACKS_DIR="${SHARE_DIR}/packs"
  LIBEXEC_DIR="/usr/libexec"
  IBUS_XML="/usr/share/ibus/component/unsigned.xml"
else
  BIN_DIR="${HOME}/.local/bin"
  SHARE_DIR="${XDG_DATA_HOME:-${HOME}/.local/share}/unsigned-keyboard"
  PACKS_DIR="${SHARE_DIR}/bundled-packs"
  LIBEXEC_DIR="${SHARE_DIR}/libexec"
  IBUS_XML="${HOME}/.local/share/ibus/component/unsigned.xml"
fi

if [ "${1:-}" = "--uninstall" ]; then
  echo "Removing Unsigned Keyboard..."
  rm -f "$BIN_DIR/ibus-engine-unsigned" "$BIN_DIR/unsigned-keyboard" "$LIBEXEC_DIR/ibus-engine-unsigned.py" "$IBUS_XML"
  rm -rf "$PACKS_DIR"
  if command -v ibus >/dev/null 2>&1; then
    ibus write-cache >/dev/null 2>&1 || true
  fi
  echo "Uninstalled. User settings/learned data in ${XDG_DATA_HOME:-${HOME}/.local/share}/unsigned-keyboard were kept."
  exit 0
fi

mkdir -p "$BIN_DIR" "$PACKS_DIR" "$LIBEXEC_DIR"

echo "Installing binary to $BIN_DIR..."
install -m755 "$SRC/ibus-engine-unsigned" "$BIN_DIR/ibus-engine-unsigned"
ln -sf "$BIN_DIR/ibus-engine-unsigned" "$BIN_DIR/unsigned-keyboard"

echo "Installing bundled packs to $PACKS_DIR..."
rm -rf "$PACKS_DIR"
mkdir -p "$PACKS_DIR"
cp -a "$SRC/packs/." "$PACKS_DIR/"

echo "Installing IBus wrapper to $LIBEXEC_DIR..."
install -m755 "$SRC/ibus-engine-unsigned.py" "$LIBEXEC_DIR/ibus-engine-unsigned.py"

rm -rf "$TMP_DIR"
TMP_DIR=""

echo ""
echo "Configuring IBus input method..."
if ! "$BIN_DIR/unsigned-keyboard" setup --framework ibus --bin "$BIN_DIR/ibus-engine-unsigned" --wrappers "$LIBEXEC_DIR"; then
  echo ""
  echo "Automatic IBus setup reported missing prerequisites (see diagnostics below)."
fi

if [ "$EUID" -ne 0 ] && command -v ibus >/dev/null 2>&1 && pgrep -x ibus-daemon >/dev/null 2>&1; then
  ibus restart >/dev/null 2>&1 || true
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
