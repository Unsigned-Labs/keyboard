// Exact shared-core edits through fresh WASM or Node artifacts and real optional ZIP imports.
// Native browser automation is deliberately not attempted here.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { createRequire } from "node:module";
import { resolve, join } from "node:path";
import { pathToFileURL } from "node:url";

const [artifact, packsDir, fixturesDir] = process.argv.slice(2);
assert(artifact && packsDir && fixturesDir, "Usage: <binding> <default packs> <build-bangla-fixtures output>");
const source = resolve(artifact), wasm = source.endsWith(".js");
const api = wasm ? await import(pathToFileURL(source)) : createRequire(import.meta.url)(source);
if (wasm) await api.default({ module_or_path: readFileSync(source.replace(/\.js$/, "_bg.wasm")) });
const bytes = (data) => wasm ? new Uint8Array(data) : data;
const fixture = JSON.parse(readFileSync(new URL("./bangla-native-cases.json", import.meta.url), "utf8"));
const store = new api.PackStore();
for (const entry of JSON.parse(readFileSync(join(packsDir, "index.json"), "utf8")).packs) {
  assert(!/bn\.(jatiyo|unijoy)$/.test(entry.id), "optional pack cannot enter a default index");
  store.addBundled(JSON.stringify(entry), bytes(readFileSync(join(packsDir, entry.file))));
}
store.rebuild();
for (const style of ["jatiyo", "unijoy"]) assert.equal(store.layout(`in.unsigned.layout.bn.${style}`) ?? null, null);

const base = "`1234567890-=qwertyuiop[]\\asdfghjkl;'zxcvbnm,./";
const shift = '~!@#$%^&*()_+QWERTYUIOP{}|ASDFGHJKL:"ZXCVBNM<>?';
const rows = ["1234567890-=", "qwertyuiop[]\\", "asdfghjkl;'", "zxcvbnm,./"];
function positional(layout, key) {
  const alt = key.startsWith("ALT:");
  let ch = alt ? key.slice(4) : key;
  const shifted = !alt && shift.includes(ch);
  if (shifted) ch = base[shift.indexOf(ch)];
  const page = layout.pages.find((p) => p.id === (alt ? "altgr" : "base"));
  for (let r = 0; r < rows.length; r++) {
    const c = rows[r].indexOf(ch);
    if (c < 0) continue;
    const k = page.rows[r].keys[c];
    return shifted ? (k.shift?.output ?? k.output.toUpperCase()) : k.output;
  }
  const keys = page.rows[4].keys;
  return keys[keys.length - (ch === "`" ? 4 : 3)].output;
}
let cases = 0;
for (const style of ["jatiyo", "unijoy"]) {
  const id = `in.unsigned.layout.bn.${style}`;
  const pair = bytes(readFileSync(join(fixturesDir, `qa-bangla-${style}.zip`)));
  assert.equal(JSON.parse(store.planImport(pair)).needs_confirmation, false);
  assert.deepEqual(JSON.parse(store.import(pair, false)).sort(), [id, `in.unsigned.input.bn.${style}`].sort());
  const layout = JSON.parse(store.layout(id));
  assert(layout.composition.transforms.length > 0);
  assert.equal(layout.pages[0].rows[2].keys[4].output, "্\\m{dead}");
  assert.equal(layout.pages[1].rows[2].keys[4].output, "্");
  const stores = [store];
  if (wasm) {
    const draft = JSON.parse(api.openDraft(pair));
    assert.equal(draft.layout.manifest.license, "LGPL-2.1-or-later");
    assert.match(draft.layout.manifest.attribution, /GNU LESSER GENERAL PUBLIC LICENSE/);
    const authored = new api.PackStore();
    authored.import(api.buildDraft(JSON.stringify(draft)), false);
    assert.deepEqual(JSON.parse(authored.layout(id)).composition, layout.composition);
    stores.push(authored);
  }
  for (const test of fixture.cases.filter((c) => c.layouts.includes(style))) {
    for (const runtime of stores) {
      let text = "", context = "";
      for (const step of test.steps) {
        if (step.reset) { context = ""; continue; }
        if (step.before !== undefined) { text = step.before; continue; }
        const input = step.key === undefined ? "" : positional(layout, step.key);
        const edit = JSON.parse(runtime.directEdit(id, text, context, input, !!step.delete));
        assert(edit.delete_utf16 >= 0 && edit.delete_utf16 <= text.length);
        text = text.slice(0, text.length - edit.delete_utf16) + edit.text;
        context = edit.context;
      }
      assert.equal(text, test.expected, `${style}: ${test.name}`);
    }
    cases++;
  }
  for (const runtime of stores.slice(1)) runtime.free();
  store.setDisabled(id, true);
  assert.throws(() => store.directEdit(id, "", "", "x", false), /not active/);
  store.setDisabled(id, false);
}
assert.equal(cases, 87);
assert.equal(JSON.parse(store.candidates("in.unsigned.input.bn.phonetic", "bangla", 1))[0].text, "বাংলা");
assert.equal(JSON.parse(store.candidates("in.unsigned.input.as.phonetic", "moi", 1))[0].text, "মই");
assert.equal(JSON.parse(store.candidates("in.unsigned.input.hi.phonetic", "namaste", 1))[0].text, "नमस्ते");
console.log(JSON.stringify({ runtime: wasm ? "wasm" : "node", exactNativeCases: cases, optionalImports: 2, defaultAbsent: true, phoneticRegressions: 3, inactiveRefusals: 2 }));
