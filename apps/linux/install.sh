#!/bin/bash

set -e

# Check if running as root
if [ "$EUID" -ne 0 ]; then
    echo "Please run with sudo: sudo ./install.sh"
    exit 1
fi

echo "Installing Keyboard by Unsigned Input Method..."
echo ""

# Detect IBus directories
IBUS_COMPONENT_DIR="/usr/share/ibus/component"
IBUS_ENGINE_DIR="/usr/libexec"

mkdir -p "$IBUS_COMPONENT_DIR" "$IBUS_ENGINE_DIR" /usr/share/applications

# Install Rust backend (works both from an extracted tarball and from a source checkout)
echo "Installing engine backend..."
if [ -f "./ibus-engine-unsigned" ]; then
    BIN_SRC="./ibus-engine-unsigned"
elif [ -f "target/release/ibus-engine-unsigned" ]; then
    BIN_SRC="target/release/ibus-engine-unsigned"
else
    echo "Error: ibus-engine-unsigned binary not found. Run ./build.sh first." >&2
    exit 1
fi
install -Dm755 "$BIN_SRC" /usr/local/bin/ibus-engine-unsigned
ln -sf /usr/local/bin/ibus-engine-unsigned /usr/local/bin/unsigned-keyboard

# Install native egui setup & settings GUI if present
GUI_SRC=""
if [ -f "./unsigned-keyboard-gui" ]; then
    GUI_SRC="./unsigned-keyboard-gui"
elif [ -f "gui/target/release/unsigned-keyboard-gui" ]; then
    GUI_SRC="gui/target/release/unsigned-keyboard-gui"
fi
if [ -n "$GUI_SRC" ]; then
    echo "Installing setup & settings GUI..."
    install -Dm755 "$GUI_SRC" /usr/local/bin/unsigned-keyboard-gui
fi

if [ -f "./unsigned-keyboard.desktop" ]; then
    install -Dm644 ./unsigned-keyboard.desktop /usr/share/applications/unsigned-keyboard.desktop
    if command -v update-desktop-database >/dev/null 2>&1; then
        update-desktop-database /usr/share/applications >/dev/null 2>&1 || true
    fi
fi

# Install the bundled packs (built by build.sh with packtool)
echo "Installing packs..."
rm -rf /usr/share/unsigned-keyboard/packs
install -d /usr/share/unsigned-keyboard/packs
install -m644 packs/* /usr/share/unsigned-keyboard/packs/

# Install Python IBus wrapper & component XML
echo "Installing IBus engine wrapper..."
install -Dm755 ibus-engine-unsigned.py "$IBUS_ENGINE_DIR/ibus-engine-unsigned.py"

echo "Installing IBus component..."
TMP_XML="$(mktemp)"
sed "s|\${libexecdir}|$IBUS_ENGINE_DIR|g; s|\${bindir}|/usr/local/bin|g" unsigned.xml > "$TMP_XML"
install -Dm644 "$TMP_XML" "$IBUS_COMPONENT_DIR/unsigned.xml"
rm -f "$TMP_XML"

# Install native Fcitx5 addon if present
FCITX5_SO=""
if [ -f "./libunsigned-fcitx5.so" ]; then
    FCITX5_SO="./libunsigned-fcitx5.so"
elif [ -f "fcitx5/build/libunsigned-fcitx5.so" ]; then
    FCITX5_SO="fcitx5/build/libunsigned-fcitx5.so"
fi

FCITX5_CONF=""
if [ -f "./unsigned.conf" ]; then
    FCITX5_CONF="./unsigned.conf"
elif [ -f "fcitx5/unsigned.conf" ]; then
    FCITX5_CONF="fcitx5/unsigned.conf"
fi

if [ -n "$FCITX5_SO" ]; then
    echo "Installing Fcitx5 addon..."
    FCITX5_LIB_DIR=""
    for d in /usr/lib/x86_64-linux-gnu/fcitx5 /usr/lib/aarch64-linux-gnu/fcitx5 /usr/lib64/fcitx5 /usr/lib/fcitx5; do
        if [ -d "$d" ]; then
            FCITX5_LIB_DIR="$d"
            break
        fi
    done
    [ -z "$FCITX5_LIB_DIR" ] && FCITX5_LIB_DIR="/usr/lib/fcitx5"
    install -Dm755 "$FCITX5_SO" "$FCITX5_LIB_DIR/libunsigned-fcitx5.so"
    install -Dm755 "$FCITX5_SO" "$IBUS_ENGINE_DIR/libunsigned-fcitx5.so"
    if [ -n "$FCITX5_CONF" ]; then
        install -Dm644 "$FCITX5_CONF" /usr/share/fcitx5/addon/unsigned.conf
    fi
fi

# Reload active input method daemons for the invoking user
REAL_USER="${SUDO_USER:-$USER}"
if [ "$REAL_USER" != "root" ]; then
    if pgrep -x "fcitx5" > /dev/null 2>&1; then
        echo "Reloading Fcitx5..."
        su - "$REAL_USER" -c "fcitx5-remote -r" 2>/dev/null || true
    fi
    if pgrep -x "ibus-daemon" > /dev/null 2>&1; then
        echo "Restarting IBus daemon..."
        pkill -f ibus-daemon || true
        sleep 1
        su - "$REAL_USER" -c "export DISPLAY=:0 && ibus-daemon -drx" 2>/dev/null || true
    fi
fi

echo ""
echo "Installation completed successfully!"
echo ""
echo "Launch the setup & settings GUI:"
echo "  unsigned-keyboard-gui"
echo ""
echo "Or configure from your desktop:"
echo "  - Fcitx5 (recommended on Hyprland/Wayland/KDE): open fcitx5-configtool and add 'Keyboard by Unsigned'"
echo "  - IBus (GNOME/X11): Settings -> Keyboard -> Input Sources -> add your installed Unsigned language input sources"
echo "  - Diagnostics: unsigned-keyboard doctor"
echo ""
echo "To uninstall, run: sudo ./uninstall.sh"
