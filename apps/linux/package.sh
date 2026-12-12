#!/bin/bash

set -e

echo "Packaging Keyboard by Unsigned for Linux..."
echo ""

# Package name and version
PACKAGE_NAME="unsigned-keyboard-linux"
VERSION="${VERSION:-$(sed -nE 's/^version = "([^"]+)"/\1/p' "$(dirname "$0")/Cargo.toml" | head -n1)}"
PACKAGE_DIR="package/${PACKAGE_NAME}"

# Clean previous package
rm -rf package
mkdir -p "$PACKAGE_DIR"

# Copy engine binary
echo "Copying engine binary..."
cp target/release/ibus-engine-unsigned "$PACKAGE_DIR/"

# Copy native egui setup & settings GUI if built
if [ -f gui/target/release/unsigned-keyboard-gui ]; then
    echo "Copying setup & settings GUI..."
    cp gui/target/release/unsigned-keyboard-gui "$PACKAGE_DIR/"
    chmod +x "$PACKAGE_DIR/unsigned-keyboard-gui"
else
    echo "Warning: gui/target/release/unsigned-keyboard-gui not found (run ./build.sh to build it)." >&2
fi

if [ -f unsigned-keyboard.desktop ]; then
    cp unsigned-keyboard.desktop "$PACKAGE_DIR/"
fi

# Copy native Fcitx5 addon if built
if [ -f fcitx5/build/libunsigned-fcitx5.so ]; then
    echo "Copying Fcitx5 addon..."
    cp fcitx5/build/libunsigned-fcitx5.so "$PACKAGE_DIR/"
else
    echo "Warning: fcitx5/build/libunsigned-fcitx5.so not found (Fcitx5 addon will not be bundled)." >&2
fi

if [ -f fcitx5/unsigned.conf ]; then
    cp fcitx5/unsigned.conf "$PACKAGE_DIR/"
fi

# Copy packs
cp -r packs "$PACKAGE_DIR/"

# Copy Python IBus wrapper
echo "Copying IBus engine wrapper..."
cp ibus-engine-unsigned.py "$PACKAGE_DIR/"

# Copy XML component
echo "Copying IBus component..."
cp unsigned.xml "$PACKAGE_DIR/"

# Copy installation scripts
echo "Copying installation scripts..."
cp install.sh "$PACKAGE_DIR/"
cp uninstall.sh "$PACKAGE_DIR/"

# Create README
echo "Creating README..."
cat > "$PACKAGE_DIR/README.md" << 'EOF'
# Keyboard by Unsigned - Linux Desktop IME

Offline Indian-language and English input method engine for Linux with native Fcitx5 & IBus support, installable language packs, and a native egui setup/settings GUI.

## Input Method Frameworks

- **Fcitx5 (recommended on Hyprland, Sway, KDE Plasma, and Wayland compositors)**: Native C++ addon (`libunsigned-fcitx5.so`).
- **IBus (recommended on GNOME / X11)**: Python GObject wrapper (`ibus-engine-unsigned.py`).

## Installation

```bash
chmod +x install.sh
sudo ./install.sh
```

## Setup & Diagnostics

Launch the desktop setup & settings app:
```bash
unsigned-keyboard-gui
```

Or use the CLI:
```bash
unsigned-keyboard setup --framework auto
unsigned-keyboard doctor
```

### Activate Input Method

- **Fcitx5**: Run `fcitx5-configtool` and add **Keyboard by Unsigned**.
- **IBus**: Open **Settings** -> **Keyboard** -> **Input Sources** (or `ibus-setup`) and add your installed **(Keyboard by Unsigned)** language input sources.

## Uninstallation

```bash
sudo ./uninstall.sh
```

## License

MIT License - Copyright (c) Unsigned Labs
EOF

# Make scripts executable
chmod +x "$PACKAGE_DIR/install.sh"
chmod +x "$PACKAGE_DIR/uninstall.sh"
chmod +x "$PACKAGE_DIR/ibus-engine-unsigned.py"

# Create tarball
echo ""
echo "Creating archive..."
cd package
tar -czf "${PACKAGE_NAME}-${VERSION}.tar.gz" "$PACKAGE_NAME"
cd ..

echo ""
echo "Package created successfully!"
echo "Location: package/${PACKAGE_NAME}-${VERSION}.tar.gz"
echo "Size: $(du -h package/${PACKAGE_NAME}-${VERSION}.tar.gz | cut -f1)"
echo ""
