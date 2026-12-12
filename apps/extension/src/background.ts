import init, { PackStore } from "@unsigned/transliterator-wasm";
import {
  addedInputMethods,
  addLearnedPair,
  getLearnedPairs,
  indexTypingInputMethods,
  loadStoredPacks,
  resolvePackClosure,
  type LearnedMap,
} from "@unsigned/pack-client";
import {
  DEFAULT_SETTINGS,
  LEARNED_KEY,
  STATE_KEY,
  packIndex,
  packStorage,
  savedState,
  type Candidate,
  type ExtensionSettings,
  type InputStyle,
} from "./packs";

let storePromise: Promise<PackStore> | null = null;
const loadedPacks = new Set<string>();
const inflightPacks = new Map<string, Promise<void>>();
let lastState: string | null = null;

function getStore(): Promise<PackStore> {
  if (!storePromise) {
    storePromise = init({
      module_or_path: chrome.runtime.getURL("transliterator_wasm_bg.wasm"),
    }).then(async () => {
      const store = new PackStore();
      await loadBundled(store, await loadStoredPacks(store, packStorage));
      lastState = await savedState();
      store.setState(lastState);
      store.rebuild();
      return store;
    });
    storePromise.catch((err) => {
      console.error("Failed to initialize WASM module:", err);
      storePromise = null;
      loadedPacks.clear();
      inflightPacks.clear();
      lastState = null;
    });
  }
  return storePromise;
}

/** Forget the store, so the next use loads the bundled and added packs again. */
function packsChanged() {
  storePromise = null;
  loadedPacks.clear();
  inflightPacks.clear();
  lastState = null;
}

/** Load bundled packs `ids` with the bundled packs they need. Returns whether any was new. */
async function loadBundled(store: PackStore, ids: string[]): Promise<boolean> {
  const index = await packIndex();
  const closure = resolvePackClosure(index, ids);
  let addedAny = false;

  await Promise.all(
    closure.map(async (entry) => {
      if (loadedPacks.has(entry.id)) return;
      let pending = inflightPacks.get(entry.id);
      if (!pending) {
        pending = (async () => {
          const response = await fetch(chrome.runtime.getURL(`packs/${entry.file}`));
          if (!response.ok) throw new Error(`Pack fetch failed: ${entry.id}`);
          const bytes = new Uint8Array(await response.arrayBuffer());
          store.addBundled(JSON.stringify(entry), bytes);
          loadedPacks.add(entry.id);
          addedAny = true;
        })();
        inflightPacks.set(entry.id, pending);
        pending.finally(() => inflightPacks.delete(entry.id));
      }
      await pending;
    })
  );
  return addedAny;
}

/** Lazy-load only the requested input method and its transitive `requires` closure. */
async function ensurePackLoaded(inputMethodId: string): Promise<PackStore> {
  const store = await getStore();
  const addedAny = await loadBundled(store, [inputMethodId]);
  const state = await savedState();
  if (addedAny || state !== lastState) {
    store.setState(state);
    store.rebuild();
    lastState = state;
  }
  const info = JSON.parse(store.list()).find((p: { id: string }) => p.id === inputMethodId);
  if (!info?.active) throw new Error(info?.problem ?? `Unavailable input method: ${inputMethodId}`);
  return store;
}

function methodStyle(store: PackStore, id: string): InputStyle {
  const raw = store.packJson(id);
  if (!raw) return "latin";
  const parsed = JSON.parse(raw) as { input_method?: { transliteration?: string | null } };
  return parsed.input_method?.transliteration ? "phonetic" : "latin";
}

async function inputMethods() {
  const [index, state, store] = await Promise.all([packIndex(), savedState(), getStore()]);
  return [...indexTypingInputMethods(index, state), ...addedInputMethods(store)];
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
  const all = await readLearned();
  if (!addLearnedPair(all, methodId, previous, word)) return;
  await new Promise<void>((resolve) => chrome.storage.local.set({ [LEARNED_KEY]: all }, () => resolve()));
}

async function queryCandidates(word: string): Promise<{
  candidates: Candidate[];
  style: InputStyle;
  correction?: string;
}> {
  const inputMethod = await currentInputMethod();
  if (!inputMethod) return { candidates: [], style: "phonetic" };
  const store = await ensurePackLoaded(inputMethod);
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
  if (!inputMethod) return [];
  const store = await ensurePackLoaded(inputMethod);
  let learned: [string, number][] = [];
  if (!settings.incognito) {
    learned = getLearnedPairs(await readLearned(), inputMethod, previous);
  }
  const words = JSON.parse(store.nextWords(inputMethod, previous, JSON.stringify(learned), 8)) as string[];
  return words.filter((w) => !store.blockedWord(inputMethod, w, true)).slice(0, 5);
}

chrome.storage.onChanged.addListener((changes, area) => {
  if (area !== "local" || !(STATE_KEY in changes)) return;
  const next = changes[STATE_KEY].newValue ?? "";
  storePromise?.then((store) => {
    store.setState(next);
    store.rebuild();
    lastState = next;
  });
});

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
  if (request.action === "packsChanged") {
    packsChanged();
    sendResponse({ ok: true });
  } else if (request.action === "inputMethods") {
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
