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
