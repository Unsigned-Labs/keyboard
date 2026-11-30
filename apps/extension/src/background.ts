import init, { PackStore } from "@unsigned/transliterator-wasm";
import { packIndex, savedState, type Candidate } from "./packs";

// The engine and the language packs live here, not in every page: content scripts ask for
// candidates by message. The .wasm is fetched from the extension (scripts/build.js copies it):
// bundling it as an ArrayBuffer needs `window`, which a service worker doesn't have.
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
    const files = await Promise.all(index.packs.map(async (entry) => {
      const response = await fetch(chrome.runtime.getURL(`packs/${entry.file}`));
      if (!response.ok) throw new Error(`Pack fetch failed: ${entry.id}`);
      return { entry, bytes: new Uint8Array(await response.arrayBuffer()) };
    }));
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

async function inputMethods() {
  const store = await activeStore();
  const active = new Set<string>(JSON.parse(store.list())
    .filter((p: { id: string; kind: string; active: boolean }) =>
      p.kind === "input_method" && p.active && JSON.parse(store.packJson(p.id)!).input_method.transliteration)
    .map((p: { id: string }) => p.id));
  return (await packIndex()).packs.filter((p) => active.has(p.id));
}

async function currentInputMethod(): Promise<string> {
  const preferred = await new Promise<string | undefined>((resolve) =>
    chrome.storage.sync.get("inputMethod", (data) => resolve(data.inputMethod)));
  const methods = await inputMethods();
  const fallback = (await packIndex()).default_input_method;
  return methods.find((p) => p.id === preferred)?.id ?? methods.find((p) => p.id === fallback)?.id ?? methods[0]?.id ?? "";
}

async function candidates(word: string): Promise<Candidate[]> {
  const inputMethod = await currentInputMethod();
  const store = await activeStore();
  return JSON.parse(store.candidates(inputMethod, word, 6));
}

chrome.runtime.onInstalled.addListener(() => {
  chrome.storage.sync.get("isEnabled", (data) => {
    if (data.isEnabled === undefined) chrome.storage.sync.set({ isEnabled: true });
  });
});

chrome.runtime.onMessage.addListener((request, sender, sendResponse) => {
  if (request.action === "inputMethods") {
    inputMethods().then((methods) => sendResponse({ inputMethods: methods }))
      .catch((error) => sendResponse({ error: String(error) }));
    return true;
  } else if (request.action === "getState") {
    chrome.storage.sync.get("isEnabled", (data) => {
      sendResponse({ isEnabled: data.isEnabled ?? true });
    });
    return true;
  } else if (request.action === "toggleState") {
    chrome.storage.sync.get("isEnabled", (data) => {
      const newState = !data.isEnabled;
      chrome.storage.sync.set({ isEnabled: newState });
      sendResponse({ isEnabled: newState });
    });
    return true;
  } else if (request.action === "candidates" || request.action === "transliterate") {
    const word = typeof request.text === "string" ? request.text : "";
    candidates(word)
      .then((list) => sendResponse({ candidates: list, transliteratedText: list[0]?.text ?? word }))
      .catch((err) => {
        console.error(err);
        sendResponse({ candidates: [], transliteratedText: word });
      });
    return true;
  }
});
