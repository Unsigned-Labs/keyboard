#!/bin/bash

set -e

# Check if running as root
if [ "$EUID" -ne 0 ]; then
    echo "Please run with sudo: sudo ./uninstall.sh"
    exit 1
fi

echo "Uninstalling Keyboard by Unsigned Input Method..."

# Remove binaries, GUI, desktop entry, wrappers, and addons
rm -f /usr/local/bin/ibus-engine-unsigned
rm -f /usr/local/bin/unsigned-keyboard
rm -f /usr/local/bin/unsigned-keyboard-gui
rm -f /usr/share/applications/unsigned-keyboard.desktop
rm -f /usr/libexec/ibus-engine-unsigned.py
rm -f /usr/libexec/libunsigned-fcitx5.so
rm -f /usr/share/ibus/component/unsigned.xml
rm -f /usr/share/fcitx5/addon/unsigned.conf
rm -f /usr/lib/fcitx5/libunsigned-fcitx5.so
rm -f /usr/lib64/fcitx5/libunsigned-fcitx5.so
rm -f /usr/lib/x86_64-linux-gnu/fcitx5/libunsigned-fcitx5.so
rm -f /usr/lib/aarch64-linux-gnu/fcitx5/libunsigned-fcitx5.so
rm -rf /usr/share/unsigned-keyboard

if command -v update-desktop-database >/dev/null 2>&1; then
    update-desktop-database /usr/share/applications >/dev/null 2>&1 || true
fi

# Reload active input method daemons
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
echo "Uninstallation completed successfully!"
echo "You may need to remove the input source from your system settings."
