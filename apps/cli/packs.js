// Loads packs into the core engine the same way the Linux engine does:
// - bundled: index.json + pack ZIPs written by `packtool build --platform linux` (`npm run packs`
//   puts them in ./packs; installed systems have /usr/share/unsigned-keyboard/packs), or the
//   directories given with --packs;
// - imported: *.zip in ~/.local/share/unsigned-keyboard/packs;
// - the user's removed and switched-off packs: ~/.local/share/unsigned-keyboard/state.json.

const fs = require('fs');
const os = require('os');
const path = require('path');

const userDir = path.join(process.env.XDG_DATA_HOME || path.join(os.homedir(), '.local', 'share'), 'unsigned-keyboard');

function bundledDirs(extra = []) {
  if (extra.length) return extra;
  return [path.join(__dirname, 'packs'), '/usr/share/unsigned-keyboard/packs']
    .filter((dir) => fs.existsSync(path.join(dir, 'index.json'))).slice(0, 1);
}

function loadPacks(store, extraDirs = [], onError = () => {}) {
  const dirs = bundledDirs(extraDirs);
  if (!dirs.length) throw new Error('No packs found: run `npm run packs` or pass --packs <packtool output>.');
  for (const dir of dirs) {
    const index = JSON.parse(fs.readFileSync(path.join(dir, 'index.json'), 'utf8'));
    for (const entry of index.packs) {
      try {
        store.addBundled(JSON.stringify(entry), fs.readFileSync(path.join(dir, entry.file)));
      } catch (error) {
        onError(path.join(dir, entry.file), error);
      }
    }
  }
  const imported = path.join(userDir, 'packs');
  if (fs.existsSync(imported)) {
    for (const name of fs.readdirSync(imported).filter((n) => n.endsWith('.zip')).sort()) {
      try {
        store.addImported(fs.readFileSync(path.join(imported, name)));
      } catch (error) {
        onError(path.join(imported, name), error);
      }
    }
  }
  const state = path.join(userDir, 'state.json');
  if (fs.existsSync(state)) {
    try {
      store.setState(fs.readFileSync(state, 'utf8'));
    } catch (error) {
      onError(state, error);
    }
  }
  store.rebuild();
}

// Input methods that transliterate typed Latin text (the ones a terminal can use).
function inputMethods(store) {
  return JSON.parse(store.list())
    .filter((p) => p.kind === 'input_method' && p.active)
    .map((p) => ({ id: p.id, name: p.name, pack: JSON.parse(store.packJson(p.id)) }))
    .filter((im) => im.pack.input_method.transliteration);
}

// Converts a line with each word's best candidate, and lists every word's candidates.
function convertLine(store, inputMethodId, line, limit = 6) {
  const output = store.convert(inputMethodId, line);
  const words = (line.match(/[A-Za-z]+/g) || []).map((word) => ({
    word,
    candidates: JSON.parse(store.candidates(inputMethodId, word, limit)),
  }));
  return { output, words };
}

module.exports = { loadPacks, inputMethods, convertLine, bundledDirs };
