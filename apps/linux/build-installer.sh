#!/usr/bin/env bash
# Builds a single-file universal Linux installer (`package/unsigned-keyboard-linux-x86_64.run`).
# Users download ONE file, mark it executable (chmod +x), and run it with sudo.
set -euo pipefail

VERSION="${VERSION:-$(sed -nE 's/^version = "([^"]+)"/\1/p' "$(dirname "$0")/Cargo.toml" | head -n1)}"
ARCH="${ARCH:-$(uname -m)}"
OUT_DIR="package"
PAYLOAD_TAR="${OUT_DIR}/unsigned-keyboard-linux-${VERSION}.tar.gz"
INSTALLER="${OUT_DIR}/unsigned-keyboard-linux-${ARCH}.run"

echo "Building fresh payload tarball..."
VERSION="$VERSION" ./package.sh

cat > "$INSTALLER" << 'HEADER'
#!/usr/bin/env bash
# Keyboard by Unsigned — Universal Linux Installer
# Installs system-wide when run with sudo (recommended for Fcitx5/IBus), or per-user without sudo.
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
echo "  Keyboard by Unsigned — Universal Installer"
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
  DESKTOP_DIR="/usr/share/applications"
  IBUS_XML="/usr/share/ibus/component/unsigned.xml"
  FCITX5_CONF="/usr/share/fcitx5/addon/unsigned.conf"
else
  DATA_HOME="${XDG_DATA_HOME:-${HOME}/.local/share}"
  CONFIG_HOME="${XDG_CONFIG_HOME:-${HOME}/.config}"
  BIN_DIR="${HOME}/.local/bin"
  SHARE_DIR="${DATA_HOME}/unsigned-keyboard"
  PACKS_DIR="${SHARE_DIR}/bundled-packs"
  LIBEXEC_DIR="${SHARE_DIR}/libexec"
  DESKTOP_DIR="${DATA_HOME}/applications"
  IBUS_XML="${DATA_HOME}/ibus/component/unsigned.xml"
  FCITX5_CONF="${DATA_HOME}/fcitx5/addon/unsigned.conf"
  FCITX5_USER_LIB="${HOME}/.local/lib/fcitx5/libunsigned-fcitx5.so"
  ENV_D_CONF="${CONFIG_HOME}/environment.d/unsigned-keyboard.conf"
fi

if [ "${1:-}" = "--uninstall" ]; then
  echo "Removing Keyboard by Unsigned..."
  rm -f "$BIN_DIR/ibus-engine-unsigned" "$BIN_DIR/unsigned-keyboard" "$BIN_DIR/unsigned-keyboard-gui"
  rm -f "$DESKTOP_DIR/unsigned-keyboard.desktop"
  rm -f "$LIBEXEC_DIR/ibus-engine-unsigned.py" "$LIBEXEC_DIR/libunsigned-fcitx5.so"
  rm -f "$IBUS_XML" "$FCITX5_CONF"
  if [ "$EUID" -eq 0 ]; then
    rm -f /usr/lib/fcitx5/libunsigned-fcitx5.so /usr/lib64/fcitx5/libunsigned-fcitx5.so /usr/lib/x86_64-linux-gnu/fcitx5/libunsigned-fcitx5.so /usr/lib/aarch64-linux-gnu/fcitx5/libunsigned-fcitx5.so
  else
    rm -f "$FCITX5_USER_LIB" "$ENV_D_CONF" "${CONFIG_HOME}/hypr/unsigned-keyboard.conf"
    if [ -f "${CONFIG_HOME}/hypr/hyprland.conf" ]; then
      sed -i '/# Keyboard by Unsigned/d; /unsigned-keyboard\.conf/d' "${CONFIG_HOME}/hypr/hyprland.conf" 2>/dev/null || true
    fi
  fi
  rm -rf "$PACKS_DIR"
  if command -v update-desktop-database >/dev/null 2>&1; then
    update-desktop-database "$DESKTOP_DIR" >/dev/null 2>&1 || true
  fi
  if command -v ibus >/dev/null 2>&1; then
    ibus write-cache >/dev/null 2>&1 || true
  fi
  if command -v fcitx5-remote >/dev/null 2>&1; then
    fcitx5-remote -r >/dev/null 2>&1 || true
  fi
  echo "Uninstalled. User settings/learned data in ${XDG_DATA_HOME:-${HOME}/.local/share}/unsigned-keyboard were kept."
  exit 0
fi

mkdir -p "$BIN_DIR" "$PACKS_DIR" "$LIBEXEC_DIR" "$DESKTOP_DIR"

echo "Installing engine & CLI binary to $BIN_DIR..."
install -m755 "$SRC/ibus-engine-unsigned" "$BIN_DIR/ibus-engine-unsigned"
ln -sf "$BIN_DIR/ibus-engine-unsigned" "$BIN_DIR/unsigned-keyboard"

if [ -f "$SRC/unsigned-keyboard-gui" ]; then
  echo "Installing setup & settings GUI to $BIN_DIR..."
  install -m755 "$SRC/unsigned-keyboard-gui" "$BIN_DIR/unsigned-keyboard-gui"
fi

if [ -f "$SRC/unsigned-keyboard.desktop" ]; then
  if [ "$EUID" -eq 0 ]; then
    install -m644 "$SRC/unsigned-keyboard.desktop" "$DESKTOP_DIR/unsigned-keyboard.desktop"
  else
    sed "s|^Exec=unsigned-keyboard-gui$|Exec=${BIN_DIR}/unsigned-keyboard-gui|" "$SRC/unsigned-keyboard.desktop" > "$DESKTOP_DIR/unsigned-keyboard.desktop"
    chmod 644 "$DESKTOP_DIR/unsigned-keyboard.desktop"
  fi
  if command -v update-desktop-database >/dev/null 2>&1; then
    update-desktop-database "$DESKTOP_DIR" >/dev/null 2>&1 || true
  fi
fi

echo "Installing bundled packs to $PACKS_DIR..."
rm -rf "$PACKS_DIR"
mkdir -p "$PACKS_DIR"
cp -a "$SRC/packs/." "$PACKS_DIR/"

echo "Installing input method wrappers to $LIBEXEC_DIR..."
install -m755 "$SRC/ibus-engine-unsigned.py" "$LIBEXEC_DIR/ibus-engine-unsigned.py"
if [ -f "$SRC/libunsigned-fcitx5.so" ]; then
  install -m755 "$SRC/libunsigned-fcitx5.so" "$LIBEXEC_DIR/libunsigned-fcitx5.so"
fi

rm -rf "$TMP_DIR"
TMP_DIR=""

echo ""
echo "Configuring input method framework (auto-detecting Fcitx5 / IBus)..."
if ! "$BIN_DIR/unsigned-keyboard" setup --framework auto --bin "$BIN_DIR/ibus-engine-unsigned" --wrappers "$LIBEXEC_DIR"; then
  echo ""
  echo "Automatic setup reported missing prerequisites (see diagnostics below)."
fi

if [ "$EUID" -ne 0 ]; then
  if command -v fcitx5-remote >/dev/null 2>&1 && pgrep -x fcitx5 >/dev/null 2>&1; then
    fcitx5-remote -r >/dev/null 2>&1 || true
  fi
  if command -v ibus >/dev/null 2>&1 && pgrep -x ibus-daemon >/dev/null 2>&1; then
    ibus restart >/dev/null 2>&1 || true
  fi
else
  echo ""
  echo "Next: restart your input method daemon as your normal user:"
  echo "  fcitx5 -dr   (Fcitx5)   or   ibus restart   (IBus)"
fi

echo ""
"$BIN_DIR/unsigned-keyboard" doctor || true

if [[ ":$PATH:" != *":$BIN_DIR:"* ]]; then
  echo ""
  echo "Tip: Add $BIN_DIR to your PATH to run \`unsigned-keyboard\` and \`unsigned-keyboard-gui\` from any terminal."
fi

echo ""
echo "Done! Launch \`unsigned-keyboard-gui\` (or 'Keyboard by Unsigned' in your app launcher) to configure, or run \`unsigned-keyboard registry list\`."
exit 0
__ARCHIVE_BELOW__
HEADER

cat "$PAYLOAD_TAR" >> "$INSTALLER"
chmod +x "$INSTALLER"
echo "Universal installer created: $INSTALLER ($(du -h "$INSTALLER" | cut -f1))"
