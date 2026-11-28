// Run with Node and the path to either wasm-pack's web .js or a compiled N-API .node.
// Optionally pass a directory containing the browser smoke's initial/updated bundle downloads.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { createRequire } from "node:module";
import { resolve } from "node:path";
import { pathToFileURL } from "node:url";

const [artifact, fixtureDirectory] = process.argv.slice(2);
assert(artifact, "Usage: node bindings/tests/pack-store.smoke.mjs <binding> [fixture-directory]");
const source = resolve(artifact);
const wasm = source.endsWith(".js");
const api = wasm ? await import(pathToFileURL(source)) : createRequire(import.meta.url)(source);
if (wasm) await api.default({ module_or_path: readFileSync(source.replace(/\.js$/, "_bg.wasm")) });

const store = new api.PackStore();
const raw = readFileSync(new URL("../../modules/languages/en/dictionary.json", import.meta.url), "utf8");
const english = JSON.parse(raw);
store.loadPack(raw);
const words = JSON.parse(store.packJson(english.resource.id)).dictionary.words;
assert.equal(words.keyboard, english.dictionary.words.keyboard);
assert.deepEqual(words, english.dictionary.words);
console.log(`English packJson returned all ${Object.keys(words).length} words`);

const readPack = (path) => JSON.parse(readFileSync(new URL(`../../modules/${path}`, import.meta.url)));
const wrongKind = readPack("layouts/qwerty/layout.json");
wrongKind.resource.id = english.resource.id;
wrongKind.resource.version = "9.0.0";
assert.throws(() => store.loadPack(JSON.stringify(wrongKind)), /different kind of resource/);
assert.equal(JSON.parse(store.packJson(english.resource.id)).resource.kind, "dictionary");

if (wasm) {
  const layout = readPack("languages/as/layout-native.json");
  const method = readPack("languages/as/input-native.json");
  delete method.input_method.dictionary;
  const installed = JSON.parse(api.buildBundle(JSON.stringify({ bundle_version: 1, resources: [layout, method] })));
  method.language.tag = "bn";
  installed.resources[1].language.tag = "bn";
  assert.throws(() => api.buildBundle(JSON.stringify({ bundle_version: 1, resources: [layout, method] })), /input_method\.layout.*language\/script/);
  assert.throws(() => api.validateBundle(Buffer.from(JSON.stringify(installed))), /input_method\.layout.*language\/script/);
  console.log("WASM rejected a bundle pairing a Bangla method with an Assamese direct layout");
}

if (fixtureDirectory) {
  for (const [revision, expected] of [["initial", "জ্খ"], ["updated", "খ"]]) {
    const bytes = readFileSync(resolve(fixtureDirectory, `${revision}.bundle.json`));
    if (wasm) api.validateBundle(bytes);
    const { resources } = JSON.parse(bytes);
    for (const item of resources) store.loadPack(JSON.stringify(item));
    const method = resources.find(({ resource }) => resource.kind === "input_method");
    assert.equal(JSON.parse(store.candidates(method.resource.id, "zk", 8))[0].text, expected);
    assert.equal(store.convert(method.resource.id, "zk"), expected);
    console.log(`${revision}: zk -> ${expected}`);
  }
}
