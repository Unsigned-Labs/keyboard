#!/bin/bash

set -e

echo "Building Keyboard by Unsigned Input Method..."
echo ""

# Build Rust core first
echo "Building Rust core..."
cd ../../core
cargo build --release
cd -

# Build engine & CLI backend
echo "Building engine & CLI backend..."
cargo build --release

# Build native Rust/egui setup & settings GUI
echo "Building setup & settings GUI (egui)..."
(cd gui && cargo build --release)

# Build native C++ Fcitx5 addon when cmake + Fcitx5 dev headers are available
if command -v cmake >/dev/null 2>&1 && (pkg-config --exists Fcitx5Core 2>/dev/null || [ -n "${CMAKE_PREFIX_PATH:-}" ]); then
    echo "Building Fcitx5 addon..."
    cmake -S fcitx5 -B fcitx5/build -DCMAKE_BUILD_TYPE=Release
    cmake --build fcitx5/build --parallel
else
    echo "Skipping Fcitx5 addon (install fcitx5 dev headers + cmake to build it)."
fi

# Bundled packs (index.json + one ZIP per pack) from the default packs in $UNSIGNED_PACK_SOURCES
# (outside git; see docs/packs.md). packtool says what to set when it is missing.
echo "Building packs..."
rm -rf packs
cargo run --release --manifest-path ../../crates/packtool/Cargo.toml -- build packs --platform linux

echo ""
echo "Build completed successfully!"
echo ""
echo "Engine/CLI binary: target/release/ibus-engine-unsigned"
echo "GUI binary:        gui/target/release/unsigned-keyboard-gui"
if [ -f fcitx5/build/libunsigned-fcitx5.so ]; then
    echo "Fcitx5 addon:      fcitx5/build/libunsigned-fcitx5.so"
fi
echo "IBus wrapper:      ibus-engine-unsigned.py"
echo ""
echo "To install system-wide, run:"
echo "  sudo ./install.sh"
echo ""
