#!/bin/bash

set -e

# Check if running as root
if [ "$EUID" -ne 0 ]; then
    echo "Please run with sudo: sudo ./install.sh"
    exit 1
fi

echo "Installing Unsigned Keyboard Input Method..."
echo ""

# Detect IBus directories
IBUS_COMPONENT_DIR="/usr/share/ibus/component"
IBUS_ENGINE_DIR="/usr/libexec"

# Check if directories exist, create if needed
mkdir -p "$IBUS_COMPONENT_DIR"
mkdir -p "$IBUS_ENGINE_DIR"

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

# Install the bundled packs (built by build.sh with packtool)
echo "Installing packs..."
rm -rf /usr/share/unsigned-keyboard/packs
install -d /usr/share/unsigned-keyboard/packs
install -m644 packs/* /usr/share/unsigned-keyboard/packs/

# Install Python wrappers (IBus & Fcitx5 bridge)
echo "Installing IME wrappers..."
install -Dm755 ibus-engine-unsigned.py "$IBUS_ENGINE_DIR/ibus-engine-unsigned.py"
if [ -f "fcitx5-engine-unsigned.py" ]; then
    install -Dm755 fcitx5-engine-unsigned.py "$IBUS_ENGINE_DIR/fcitx5-engine-unsigned.py"
fi

# Install component XML
echo "Installing IBus component..."
sed "s|\${libexecdir}|$IBUS_ENGINE_DIR|g; s|\${bindir}|/usr/local/bin|g" unsigned.xml > /tmp/unsigned.xml
install -Dm644 /tmp/unsigned.xml "$IBUS_COMPONENT_DIR/unsigned.xml"
rm /tmp/unsigned.xml

# Restart IBus daemon
echo ""
echo "Restarting IBus daemon..."
if pgrep -x "ibus-daemon" > /dev/null; then
    pkill -f ibus-daemon || true
    sleep 1
fi

# Start IBus for the current user if not running
REAL_USER="${SUDO_USER:-$USER}"
if [ "$REAL_USER" != "root" ]; then
    su - "$REAL_USER" -c "export DISPLAY=:0 && ibus-daemon -drx" 2>/dev/null || true
fi

echo ""
echo "Installation completed successfully!"
echo ""
echo "To activate the input method:"
echo "  1. Open 'Settings' → 'Keyboard' → 'Input Sources'"
echo "  2. Click '+' to add input source"
echo "  3. Search for 'Assamese (Unsigned)' or 'Bangla (Unsigned)' or 'Hindi (Unsigned)'"
echo "  4. Add your preferred language(s)"
echo "  5. Use Super+Space (Windows+Space) to switch between input methods"
echo ""
echo "Or run: ibus-setup"
echo ""
echo "To uninstall, run: sudo ./uninstall.sh"
