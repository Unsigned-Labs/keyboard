# Unsigned Keyboard

Transliteration engine for English to Indian languages (Hindi, Assamese, Bengali).

## Structure

```
keyboard/
├── core/                  # Rust transliteration engine
├── bindings/
│   ├── typescript/        # Node.js (N-API)
│   ├── wasm/              # Browser (WebAssembly)
│   └── android/           # Android (JNI)
└── apps/
    ├── web/               # Next.js web app
    ├── extension/         # Browser extension
    ├── linux/             # Linux desktop app
    ├── android/           # Android app
    └── cli/               # CLI tool
```

## Build

### Core
```bash
cd core && cargo build --release
```

### Bindings
```bash
cd bindings/typescript && npm install && npm run build
cd bindings/wasm && wasm-pack build --target bundler
cd bindings/android && cargo build --target aarch64-linux-android --release
```

### Web app

```bash
corepack enable
(cd bindings/wasm && wasm-pack build --target web --out-dir pkg)
cd apps/web
pnpm install --frozen-lockfile
pnpm dev
```

### Linux app

```bash
cd apps/linux && cargo build --release
```

## Usage

### Packs and bindings

All clients load ZIP packs through the shared core. See [Authoring keyboard packs](docs/packs.md) for formats, validation, dependencies and installed state. Build a catalog first:

```sh
cargo run --manifest-path crates/packtool/Cargo.toml -- build packs out/packs --platform linux
```

### Node.js
```javascript
const { PackStore } = require('@unsigned/transliterator-native');
const fs = require('node:fs');
const store = new PackStore();
const dir = './out/packs';
const index = JSON.parse(fs.readFileSync(`${dir}/index.json`, 'utf8'));
for (const pack of index.packs) store.addBundled(fs.readFileSync(`${dir}/${pack.file}`), pack.removable);
store.rebuild();
console.log(store.convert('in.unsigned.input.hi.phonetic', 'namaste')); // नमस्ते
```

### Browser
```javascript
import init, { PackStore } from '@unsigned/transliterator-wasm';
await init();
const store = new PackStore();
const index = await fetch('/packs/index.json').then(r => r.json());
for (const pack of index.packs) {
  const bytes = new Uint8Array(await fetch(`/packs/${pack.file}`).then(r => r.arrayBuffer()));
  store.addBundled(bytes, pack.removable);
}
store.rebuild();
console.log(store.convert('in.unsigned.input.hi.phonetic', 'namaste')); // नमस्ते
```

### Android

Gradle builds pack assets using packtool. `PackRepository.ensureLoaded(context)` loads the catalog, imported ZIPs and saved state; the keyboard and spell checker call `Engine` through JNI. No schemes, dictionaries or layouts are compiled into Kotlin.

### CLI
```sh
cd apps/cli
npm run packs
npm start
```

### Linux Desktop (Rust)

```sh
cd apps/linux
./build.sh
UNSIGNED_KEYBOARD_PACKS="$PWD/packs" target/release/ibus-engine-unsigned --ibus-xml
```

The backend reads pack files, and IBus engines are generated from active installed phonetic methods. No language resources are embedded in the executable.

## Prod

The Android app is published via [Zapstore](https://zapstore.dev/docs/publish). The config and .env for Zapstore are inside of `apps/android`.

## License

MIT
