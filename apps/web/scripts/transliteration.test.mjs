import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import init, { assameseSchema, transliterate } from "@unsigned/transliterator-wasm";

// Same generated WASM binary that copy-assets puts in the site's public directory.
const wasm = new URL("../../../bindings/wasm/pkg/transliterator_wasm_bg.wasm", import.meta.url);
await init({ module_or_path: await readFile(wasm) });
const schema = assameseSchema();

test("the guide can read Assamese mappings from the real WASM schema", () => {
  assert.deepEqual(schema.consonants.get("ক"), ["k", "K"]);
  assert.deepEqual(schema.vowel_marks.get("া"), ["a"]);
  assert.deepEqual(schema.digits.get("৫"), ["5"]);
  assert.ok(schema.special_char.size > 0);
  assert.equal(schema.exceptions.special_combinations.get("gyy"), "জ্ঞ");
});

for (const [input, expected] of [
  ["k", "ক"], ["a", "আ"], ["ki", "কি"], ["mo.i", "মই"],
  ["jharru", "ঝাড়ু"], ["khongg", "খং"], ["5", "৫"],
  ["nomoskar", "নমস্কাৰ"], ["oxom", "অসম"], ["hello!", "হেল্ল!"],
  ["kene khobor apoonar?", "কেনে খবৰ আপোনাৰ?"],
]) {
  test(`Assamese transliteration: ${input}`, () => assert.equal(transliterate(input, schema), expected));
}