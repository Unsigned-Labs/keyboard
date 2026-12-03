import init, { PackStore } from "@unsigned/transliterator-wasm";
import {
  DEFAULT_SETTINGS,
  LEARNED_KEY,
  packIndex,
  savedState,
  type Candidate,
  type ExtensionSettings,
  type InputStyle,
} from "./packs";

const storeReady: Promise<PackStore> = init({
  module_or_path: chrome.runtime.getURL("transliterator_wasm_bg.wasm"),
}).then(() => new PackStore());
storeReady.catch((err) => console.error("Failed to initialize WASM module:", err));

let catalogReady: Promise<void> | null = null;
let lastState: string | null = null;

async function activeStore(): Promise<PackStore> {
  const store = await storeReady;
  catalogReady ??= (async () => {
    const index = await packIndex();
    const files = await Promise.all(
      index.packs.map(async (entry) => {
        const response = await fetch(chrome.runtime.getURL(`packs/${entry.file}`));
        if (!response.ok) throw new Error(`Pack fetch failed: ${entry.id}`);
        return { entry, bytes: new Uint8Array(await response.arrayBuffer()) };
      })
    );
    for (const { entry, bytes } of files) store.addBundled(bytes, entry.removable);
  })();
  await catalogReady;
  const state = await savedState();
  if (state !== lastState) {
    store.setState(state);
    store.rebuild();
    lastState = state;
  }
  return store;
}

function methodStyle(store: PackStore, id: string): InputStyle {
  const raw = store.packJson(id);
  if (!raw) return "latin";
  const parsed = JSON.parse(raw) as { input_method?: { transliteration?: string | null } };
  return parsed.input_method?.transliteration ? "phonetic" : "latin";
}

async function inputMethods() {
  const store = await activeStore();
  const active = new Map<string, InputStyle>();
  for (const p of JSON.parse(store.list()) as { id: string; kind: string; active: boolean }[]) {
    if (p.kind !== "input_method" || !p.active) continue;
    const detail = JSON.parse(store.packJson(p.id)!) as {
      script?: string;
      input_method?: { transliteration?: string | null };
    };
    if (detail.input_method?.transliteration) active.set(p.id, "phonetic");
    else if (detail.script?.toLowerCase() === "latn") active.set(p.id, "latin");
  }
  const order = (id: string, lang?: string) => {
    if (active.get(id) === "phonetic") return 0;
    if (lang === "en") return 2;
    return 1;
  };
  return (await packIndex()).packs
    .filter((p) => active.has(p.id))
    .sort((a, b) => order(a.id, a.language) - order(b.id, b.language) || a.id.localeCompare(b.id));
}

async function getSettings(): Promise<ExtensionSettings> {
  return new Promise((resolve) =>
    chrome.storage.sync.get(["isEnabled", "autocorrect", "nextWord", "incognito"], (data) => {
      resolve({
        isEnabled: data.isEnabled ?? DEFAULT_SETTINGS.isEnabled,
        autocorrect: data.autocorrect ?? DEFAULT_SETTINGS.autocorrect,
        nextWord: data.nextWord ?? DEFAULT_SETTINGS.nextWord,
        incognito: data.incognito ?? DEFAULT_SETTINGS.incognito,
      });
    })
  );
}

async function currentInputMethod(): Promise<string> {
  const preferred = await new Promise<string | undefined>((resolve) =>
    chrome.storage.sync.get("inputMethod", (data) => resolve(data.inputMethod))
  );
  const methods = await inputMethods();
  const fallback = (await packIndex()).default_input_method;
  return methods.find((p) => p.id === preferred)?.id ?? methods.find((p) => p.id === fallback)?.id ?? methods[0]?.id ?? "";
}

type LearnedMap = Record<string, Record<string, Record<string, number>>>;

async function readLearned(): Promise<LearnedMap> {
  return new Promise((resolve) =>
    chrome.storage.local.get(LEARNED_KEY, (data) => {
      const val = data[LEARNED_KEY];
      resolve(val && typeof val === "object" ? (val as LearnedMap) : {});
    })
  );
}

async function recordLearned(methodId: string, previous: string, word: string) {
  const settings = await getSettings();
  if (settings.incognito) return;
  const prev = previous.trim().toLowerCase();
  const next = word.trim();
  if (!prev || !next || next.length > 40) return;
  const all = await readLearned();
  const byMethod = (all[methodId] ??= {});
  const keys = Object.keys(byMethod);
  if (!byMethod[prev] && keys.length >= 200) delete byMethod[keys[0]];
  const followers = (byMethod[prev] ??= {});
  followers[next] = Math.min(1000, (followers[next] ?? 0) + 1);
  const entries = Object.entries(followers);
  if (entries.length > 16) {
    entries.sort((a, b) => b[1] - a[1]);
    byMethod[prev] = Object.fromEntries(entries.slice(0, 16));
  }
  await new Promise<void>((resolve) => chrome.storage.local.set({ [LEARNED_KEY]: all }, () => resolve()));
}

async function queryCandidates(word: string): Promise<{
  candidates: Candidate[];
  style: InputStyle;
  correction?: string;
}> {
  const inputMethod = await currentInputMethod();
  const store = await activeStore();
  const settings = await getSettings();
  const style = methodStyle(store, inputMethod);
  if (style === "phonetic") {
    const list = (JSON.parse(store.candidates(inputMethod, word, 6)) as Candidate[])
      .filter((c) => !store.blockedWord(inputMethod, c.text, true));
    const correction = settings.autocorrect ? store.phoneticCorrection(inputMethod, word) ?? undefined : undefined;
    return { candidates: list, style, correction };
  }
  const preds = (JSON.parse(store.latinPredictions(inputMethod, word, 6)) as string[])
    .filter((w) => !store.blockedWord(inputMethod, w, true))
    .map((text) => ({ text, kind: "word" as const }));
  const correction = settings.autocorrect ? store.latinCorrection(inputMethod, word) ?? undefined : undefined;
  return { candidates: preds, style, correction };
}

async function queryNextWords(previous: string): Promise<string[]> {
  const settings = await getSettings();
  if (!settings.nextWord || !previous.trim()) return [];
  const inputMethod = await currentInputMethod();
  const store = await activeStore();
  let learned: [string, number][] = [];
  if (!settings.incognito) {
    const all = await readLearned();
    const map = all[inputMethod]?.[previous.trim().toLowerCase()];
    if (map) learned = Object.entries(map).filter(([, c]) => typeof c === "number" && c > 0);
  }
  const words = JSON.parse(store.nextWords(inputMethod, previous, JSON.stringify(learned), 8)) as string[];
  return words.filter((w) => !store.blockedWord(inputMethod, w, true)).slice(0, 5);
}

chrome.runtime.onInstalled.addListener(() => {
  chrome.storage.sync.get(["isEnabled", "autocorrect", "nextWord", "incognito"], (data) => {
    const initPatch: Partial<ExtensionSettings> = {};
    if (data.isEnabled === undefined) initPatch.isEnabled = DEFAULT_SETTINGS.isEnabled;
    if (data.autocorrect === undefined) initPatch.autocorrect = DEFAULT_SETTINGS.autocorrect;
    if (data.nextWord === undefined) initPatch.nextWord = DEFAULT_SETTINGS.nextWord;
    if (data.incognito === undefined) initPatch.incognito = DEFAULT_SETTINGS.incognito;
    if (Object.keys(initPatch).length) chrome.storage.sync.set(initPatch);
  });
});

chrome.runtime.onMessage.addListener((request, _sender, sendResponse) => {
  if (request.action === "inputMethods") {
    inputMethods()
      .then((methods) => sendResponse({ inputMethods: methods }))
      .catch((error) => sendResponse({ error: String(error) }));
    return true;
  } else if (request.action === "getState" || request.action === "getSettings") {
    getSettings().then((settings) => sendResponse(settings));
    return true;
  } else if (request.action === "updateSettings") {
    const patch: Partial<ExtensionSettings> = {};
    for (const key of ["isEnabled", "autocorrect", "nextWord", "incognito"] as const) {
      if (typeof request[key] === "boolean") patch[key] = request[key];
    }
    chrome.storage.sync.set(patch, () => {
      getSettings().then((settings) => sendResponse(settings));
    });
    return true;
  } else if (request.action === "toggleState") {
    getSettings().then((settings) => {
      const next = !settings.isEnabled;
      chrome.storage.sync.set({ isEnabled: next }, () => sendResponse({ isEnabled: next }));
    });
    return true;
  } else if (request.action === "candidates" || request.action === "transliterate") {
    const word = typeof request.text === "string" ? request.text : "";
    queryCandidates(word)
      .then((res) =>
        sendResponse({
          candidates: res.candidates,
          style: res.style,
          correction: res.correction,
          transliteratedText: res.correction ?? res.candidates[0]?.text ?? word,
        })
      )
      .catch((err) => {
        console.error(err);
        sendResponse({ candidates: [], style: "phonetic", transliteratedText: word });
      });
    return true;
  } else if (request.action === "nextWords") {
    const previous = typeof request.previous === "string" ? request.previous : "";
    queryNextWords(previous)
      .then((predictions) => sendResponse({ predictions }))
      .catch((err) => {
        console.error(err);
        sendResponse({ predictions: [] });
      });
    return true;
  } else if (request.action === "learn") {
    const prev = typeof request.previous === "string" ? request.previous : "";
    const word = typeof request.word === "string" ? request.word : "";
    currentInputMethod()
      .then((im) => recordLearned(im, prev, word))
      .then(() => sendResponse({ ok: true }))
      .catch(() => sendResponse({ ok: false }));
    return true;
  } else if (request.action === "clearLearned") {
    chrome.storage.local.remove(LEARNED_KEY, () => sendResponse({ ok: true }));
    return true;
  }
});
