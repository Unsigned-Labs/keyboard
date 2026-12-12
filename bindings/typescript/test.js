// node test.js [binding.node] after `npm run build`: loads the default packs from $UNSIGNED_PACK_SOURCES
// (built by packtool, which names the variable when it is missing) and checks typing.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { execFileSync } = require('node:child_process');
const { PackStore, Transliterator } = require(process.argv[2] || './index.js');

const repo = path.join(__dirname, '..', '..');
const out = fs.mkdtempSync(path.join(require('node:os').tmpdir(), 'packs-'));
execFileSync('cargo', ['run', '-q', '--release', '--manifest-path', path.join(repo, 'crates/packtool/Cargo.toml'), '--',
  'build', out, '--platform', 'linux'], { stdio: 'inherit' });
const index = JSON.parse(fs.readFileSync(path.join(out, 'index.json'), 'utf8'));
const store = new PackStore();
for (const entry of index.packs) store.addBundled(JSON.stringify(entry), fs.readFileSync(path.join(out, entry.file)));
store.rebuild();

assert.equal(store.convert('in.unsigned.input.hi.phonetic', 'namaste bharat'), 'नमस्ते भारत');
assert.equal(JSON.parse(store.candidates('in.unsigned.input.as.phonetic', 'oxom', 2))[0].text, 'অসম');
const scheme = JSON.stringify(JSON.parse(store.packJson('in.unsigned.transliteration.bn')).schema);
assert.equal(new Transliterator(scheme).transliterate('bangla'), 'বাঙ্লা');
assert.throws(() => store.remove('in.unsigned.layout.qwerty'), /can't be removed/);
console.log(`${index.packs.length} packs loaded; Hindi, Assamese and Bengali typing checked`);
