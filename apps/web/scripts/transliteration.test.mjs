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
  assert.equal(index.default_input_method, "in.unsigned.input.as.phonetic");
});

test("the Assamese scheme the guide describes comes from its pack", () => {
  const { schema } = JSON.parse(store.packJson("in.unsigned.transliteration.as"));
  assert.deepEqual(schema.consonants["ক"], ["k", "K"]);
  assert.deepEqual(schema.vowel_marks["া"], ["a"]);
  assert.deepEqual(schema.digits["৫"], ["5"]);
  assert.equal(schema.exceptions.special_combinations.gyy, "জ্ঞ");
});

for (const [input, expected] of [
  ["k", "ক"], ["a", "আ"], ["ki", "কি"], ["mo.i", "মই"],
  ["jharru", "ঝাড়ু"], ["khongg", "খং"], ["5", "৫"],
  ["nomoskar", "নমস্কাৰ"], ["oxom", "অসম"], ["hello!", "হেল্ল!"],
  ["kene khobor apoonar?", "কেনে খবৰ আপোনাৰ?"],
]) {
  test(`Assamese transliteration: ${input}`, () => assert.equal(store.transliterate("in.unsigned.transliteration.as", input), expected));
}
