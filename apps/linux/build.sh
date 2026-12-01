#!/bin/bash

set -e

echo "Building Unsigned Keyboard Input Method..."
echo ""

# Build Rust core first
echo "Building Rust core..."
cd ../../core
cargo build --release
cd -

# Build IBus engine
echo "Building IBus engine..."
cargo build --release

# Bundled packs (index.json + one ZIP per pack) from the default packs in $UNSIGNED_PACK_SOURCES
# (outside git; see docs/packs.md). packtool says what to set when it is missing.
echo "Building packs..."
rm -rf packs
cargo run --release --manifest-path ../../crates/packtool/Cargo.toml -- build packs --platform linux

echo ""
echo "Build completed successfully!"
echo ""
echo "Binary location: target/release/ibus-engine-unsigned"
echo "Python wrapper: ibus-engine-unsigned.py"
echo ""
echo "To install system-wide, run:"
echo "  sudo ./install.sh"
echo ""
