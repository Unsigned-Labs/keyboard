// The engine through wasm or N-API, with the packs packtool builds.
// Usage: node bindings/tests/pack-store.smoke.mjs <wasm-pack web .js | N-API .node> <packtool output dir>
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { createRequire } from "node:module";
import { resolve, join } from "node:path";
import { pathToFileURL } from "node:url";

const [artifact, packsDir, backupFixture] = process.argv.slice(2);
assert(artifact && packsDir, "Usage: node bindings/tests/pack-store.smoke.mjs <binding> <packtool output dir>");
const source = resolve(artifact);
const wasm = source.endsWith(".js");
const api = wasm ? await import(pathToFileURL(source)) : createRequire(import.meta.url)(source);
if (wasm) await api.default({ module_or_path: readFileSync(source.replace(/\.js$/, "_bg.wasm")) });
const bytes = (data) => (wasm ? new Uint8Array(data) : data);

const index = JSON.parse(readFileSync(join(packsDir, "index.json"), "utf8"));
const store = new api.PackStore();
for (const entry of index.packs) store.addBundled(JSON.stringify(entry), bytes(readFileSync(join(packsDir, entry.file))));
store.rebuild();
const list = JSON.parse(store.list());
assert.equal(list.length, index.packs.length);
assert.deepEqual(list.filter((p) => !p.active).map((p) => [p.id, p.problem]), []);
console.log(`${list.length} packs loaded and active`);

// A bundled file this version can't read is listed with its problem; the others still load.
const damaged = index.packs.find((p) => p.id === "in.unsigned.dictionary.as");
const partial = new api.PackStore();
for (const entry of index.packs) {
  const file = entry === damaged ? Buffer.from("not a zip") : readFileSync(join(packsDir, entry.file));
  partial.addBundled(JSON.stringify(entry), bytes(file));
}
partial.rebuild();
const partialList = JSON.parse(partial.list());
assert.equal(partialList.length, index.packs.length);
const listedDamaged = partialList.find((p) => p.id === damaged.id);
assert.equal(listedDamaged.active, false);
assert.match(listedDamaged.problem, /^not a pack file/);
assert.equal(partialList.find((p) => p.id === "in.unsigned.input.as.phonetic").active, true);
partial.free?.();
console.log(`a damaged bundled pack is listed with its problem: ${listedDamaged.problem}`);

const assamese = JSON.parse(store.packJson("in.unsigned.dictionary.as"));
assert.equal(assamese.dictionary.words, 40000);
assert.equal(store.convert("in.unsigned.input.as.phonetic", "moi nodi"), "মই নদী");
assert.equal(JSON.parse(store.candidates("in.unsigned.input.hi.phonetic", "bharat", 1))[0].text, "भारत");

// Switch off, dependents, remove, restore, unremovable.
assert.deepEqual(JSON.parse(store.dependents("in.unsigned.transliteration.bn")).map((p) => p.id), ["in.unsigned.input.bn.phonetic"]);
store.setDisabled("in.unsigned.transliteration.bn", true);
const bn = JSON.parse(store.list()).find((p) => p.id === "in.unsigned.input.bn.phonetic");
assert.equal(bn.problem, "needs in.unsigned.transliteration.bn, which is switched off");
store.setDisabled("in.unsigned.transliteration.bn", false);
assert.throws(() => store.setDisabled("in.unsigned.layout.qwerty", true), /can't be switched off/);
assert.equal(store.remove("in.unsigned.input.bn.phonetic"), "bundled");
assert.deepEqual(JSON.parse(store.state()).removed, ["in.unsigned.input.bn.phonetic"]);
store.restore("in.unsigned.input.bn.phonetic");
console.log("switch off, dependents, remove and restore behave as in the core");

if (backupFixture) {
  const before = store.list();
  assert.throws(() => store.planImport(bytes(readFileSync(backupFixture))), /use Backup and restore/);
  assert.equal(store.list(), before);
  console.log("backup envelope refused as content-pack import without changing live state");
}

// Import: same file is "same", a changed file is refused.
const scheme = index.packs.find((p) => p.id === "in.unsigned.transliteration.as");
const original = readFileSync(join(packsDir, scheme.file));
assert.equal(JSON.parse(store.planImport(bytes(original))).packs[0].status, "same");
const tampered = Buffer.from(original);
tampered[Math.floor(tampered.length / 2)] ^= 0xff;
assert.throws(() => store.planImport(bytes(tampered)), (error) => {
  console.log(`a damaged pack is refused: ${error.message ?? error}`);
  return true;
});

if (wasm) {
  const enPreds = JSON.parse(store.latinPredictions("in.unsigned.input.en", "hel", 5));
  assert(enPreds.length > 0, "expected English latinPredictions for hel");
  const enNext = JSON.parse(store.nextWords("in.unsigned.input.en", "thank", JSON.stringify([["unsigned", 5]]), 5));
  assert(enNext.includes("unsigned"), "expected learned nextWord to appear");
  assert.equal(typeof store.blockedWord("in.unsigned.input.en", "hello", true), "boolean");
  const darkTheme = store.theme("dark");
  if (darkTheme) {
    assert(JSON.parse(darkTheme).colors["md.sys.color.surface-container"] !== undefined);
  }
  console.log("wasm typing helpers (latinPredictions, nextWords, blockedWord, theme) passed");
}
