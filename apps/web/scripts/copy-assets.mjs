// Copies the wasm engine and the bundled packs into public/ before dev and build. The packs and
// their index.json come from packtool, the one index builder every platform uses, built from the
// default packs in $UNSIGNED_PACK_SOURCES (outside git; see docs/packs.md).

import { execFileSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const web = path.join(here, "..");
const repo = path.join(web, "..", "..");
const publicDir = path.join(web, "public");
const packsDir = path.join(publicDir, "packs");

const wasm = path.join(repo, "bindings", "wasm", "pkg", "transliterator_wasm_bg.wasm");
if (fs.existsSync(wasm)) {
  fs.copyFileSync(wasm, path.join(publicDir, "transliterator_wasm_bg.wasm"));
} else {
  console.warn("bindings/wasm/pkg is missing; run `wasm-pack build --target web --out-dir pkg` there");
}

fs.rmSync(packsDir, { recursive: true, force: true });
execFileSync("cargo", [
  "run", "--quiet", "--release", "--manifest-path", path.join(repo, "crates", "packtool", "Cargo.toml"), "--",
  "build", packsDir, "--platform", "web",
], { stdio: "inherit" });

// The site's downloads are build outputs of the other apps, never committed. Each is copied from
// where its own build writes it; a missing one leaves its download link dead and is reported.
const downloads = [
  ["unsigned-keyboard.apk", "apps/android/app/build/outputs/apk/release/app-release.apk",
    "the signed release APK (apps/android: ./gradlew assembleRelease with keystore.properties)"],
  ["extension-chrome.zip", "apps/extension/package/extension-chrome.zip", "apps/extension: npm run package"],
  ["extension-firefox.zip", "apps/extension/package/extension-firefox.zip", "apps/extension: npm run package"],
  ["unsigned-keyboard-linux-1.0.0.tar.gz", "apps/linux/package/unsigned-keyboard-linux-1.0.0.tar.gz",
    "apps/linux: ./build.sh && ./package.sh"],
];
for (const [name, source, how] of downloads) {
  const target = path.join(publicDir, name);
  fs.rmSync(target, { force: true });
  if (fs.existsSync(path.join(repo, source))) {
    fs.copyFileSync(path.join(repo, source), target);
  } else {
    console.warn(`public/${name} is missing: build ${how}; its download link is dead until then`);
  }
}
