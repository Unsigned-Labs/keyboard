# Keyboard by Unsigned

Offline keyboard for **Indian languages and English**, powered by installable language packs across Android, Linux, Web, and Browser extensions.

The Android APK includes English out of the box; select and install Indian language packs from the signed pack registry during onboarding or in Settings.

- **Website & browser demo**: https://keyboard.unsigned.in
- **Downloads**: [GitHub Releases](https://github.com/Unsigned-Labs/keyboard/releases) · [Zapstore](https://zapstore.dev) (`in.unsigned.keyboard`)
- **Pack registry**: https://registry.keyboard.unsigned.in (Nostr-signed static catalog)

## Repository Layout

```text
core/                  # Shared Rust typing, prediction, swipe, emoji & pack engine
crates/
├── resource-format/   # Pack v2 schema, CLDR/AOSP/DTCG parsers, BIP-340 catalog verifier
└── packtool/          # Pack & static registry builder / verifier CLI
bindings/              # Android (JNI), Web/Extension (WASM), Node.js (N-API), native CMake
apps/
├── android/           # Android IME & settings app
├── linux/             # Linux IME engine (IBus & Fcitx5), companion CLI & universal installer
├── web/               # Next.js static site, browser demo & Pack Studio
├── extension/         # Chrome & Firefox browser extensions
└── cli/               # CLI test harness
tools/                 # Build scripts, APK signer, Nostr catalog signer & NIP-34 publisher
docs/                  # Pack spec, registry protocol & maintainer runbook
```

## Building from Source

Language packs live outside git (see [docs/packs.md](docs/packs.md)). Set `UNSIGNED_PACK_SOURCES` to your local pack sources directory, or fetch the verified default packs from the static registry:

```sh
export UNSIGNED_PACK_SOURCES="$(tools/fetch-pack-sources.sh "" "" /tmp/pack-sources)"
```

- **Rust core**: `cargo build --release --manifest-path core/Cargo.toml`
- **WASM bindings**: `(cd bindings/wasm && wasm-pack build --target web --out-dir pkg)`
- **Web app**: `(cd apps/web && corepack enable && pnpm install --frozen-lockfile && pnpm dev)`
- **Browser extension**: `(cd apps/extension && npm ci && npm run package)`
- **Linux app & universal installer**: `(cd apps/linux && ./build.sh && ./package.sh && ./build-installer.sh)`. Like Android it bundles English only; add an Indian language from the registry with `unsigned-keyboard registry install <pack-id>` (for example `in.unsigned.input.hi.phonetic`), which also installs the packs that way to type needs.
- **Android debug APK**: `(cd apps/android && ./gradlew assembleDebug)`. Gradle builds the Rust engine (`libtransliterator.so`) for each ABI from source with `bindings/android/build.sh` whenever the engine changes; it needs `cargo` on `PATH`, `cargo-ndk` (`cargo install cargo-ndk --locked`) and the NDK version named in `apps/android/app/build.gradle`. Missing Android Rust targets are added with `rustup`.

## Documentation

- [Pack format & authoring](docs/packs.md)
- [Static pack registry](docs/registry.md)
- [Maintainer setup, signing, bunker & releases](docs/maintainer.md)

## License

MIT
