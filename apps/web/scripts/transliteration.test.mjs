import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import init, { PackStore } from "@unsigned/transliterator-wasm";

// The same WASM binary and packs that copy-assets puts in the site's public directory.
const wasm = new URL("../../../bindings/wasm/pkg/transliterator_wasm_bg.wasm", import.meta.url);
await init({ module_or_path: await readFile(wasm) });
const packs = new URL("../public/packs/", import.meta.url);
const index = JSON.parse(await readFile(new URL("index.json", packs), "utf8"));
const store = new PackStore();
for (const entry of index.packs) store.addBundled(JSON.stringify(entry), new Uint8Array(await readFile(new URL(entry.file, packs))));
store.rebuild();

test("the site's packs all load", () => {
  const inactive = JSON.parse(store.list()).filter((p) => !p.active);
  assert.deepEqual(inactive, []);
  assert.equal(index.default_input_method, "in.unsigned.input.en");
});

test("the site bundles English only; Indian languages come from the registry", () => {
  const languages = new Set(index.packs.map((p) => p.language).filter(Boolean));
  assert.deepEqual([...languages], ["en"]);
});

test("English suggests words from its bundled word list", () => {
  assert.ok(JSON.parse(store.latinPredictions("in.unsigned.input.en", "hel", 8)).includes("hello"));
});
