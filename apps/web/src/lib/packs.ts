import type { PackStore } from "@unsigned/transliterator-wasm";
import {
  addedInputMethods,
  addLearnedPair,
  countLearnedPairs,
  indexedDbPackStorage,
  loadStoredPacks,
  registrySource,
  getLearnedPairs,
  indexTypingInputMethods,
  resolvePackClosure,
  type Candidate,
  type InputStyle,
  type LearnedMap,
  type PackIndex,
  type PackIndexEntry,
  type PackState,
  type Language,
  type PackStorage,
} from "@unsigned/pack-client";

export {
  type Candidate,
  type InputStyle,
  type PackIndex,
  type PackIndexEntry,
  type PackState,
};

const STATE_KEY = "unsigned-keyboard.pack-state";
const LEARNED_KEY = "unsigned-keyboard.learned";
const REGISTRY_KEY = "unsigned-keyboard.registry";

/** Packs added from the registry, kept in this site's IndexedDB. */
export const packStorage: PackStorage = indexedDbPackStorage();

/** `pnpm dev` reads a local test registry from NEXT_PUBLIC_REGISTRY_TEST_URL; builds never do. */
export const REGISTRY_SOURCE = registrySource(
  process.env.NEXT_PUBLIC_REGISTRY_TEST_URL,
  process.env.NODE_ENV === "production"
);

export interface RegistrySettings {
  /** Downloads from the registry are allowed. Off until the person allows them. */
  allowed: boolean;
  /** Signing time of the newest verified catalog, so an older one is refused. */
  minCreatedAt: number;
}

export function registrySettings(): RegistrySettings {
  try {
    const saved = JSON.parse(localStorage.getItem(REGISTRY_KEY) ?? "{}") as Partial<RegistrySettings>;
    return { allowed: saved.allowed === true, minCreatedAt: Number(saved.minCreatedAt) || 0 };
  } catch {
    return { allowed: false, minCreatedAt: 0 };
  }
}

export function saveRegistrySettings(settings: RegistrySettings) {
  try {
    localStorage.setItem(REGISTRY_KEY, JSON.stringify(settings));
  } catch {
    // Private mode: the choice lasts for this page only.
  }
}

let languagesPromise: Promise<Language[]> | null = null;

/** The languages people can add, alphabetical by name. */
export function languages(): Promise<Language[]> {
  if (!languagesPromise) {
    languagesPromise = fetch("/languages.json").then((r) => {
      if (!r.ok) throw new Error(`Language list fetch failed: ${r.status}`);
      return r.json() as Promise<Language[]>;
    });
    languagesPromise.catch(() => {
      languagesPromise = null;
    });
  }
  return languagesPromise;
}

let indexPromise: Promise<PackIndex> | null = null;

export function packIndex(): Promise<PackIndex> {
  if (!indexPromise) {
    indexPromise = fetch("/packs/index.json").then((r) => {
      if (!r.ok) throw new Error(`Pack index fetch failed: ${r.status}`);
      return r.json() as Promise<PackIndex>;
    });
    indexPromise.catch(() => {
      indexPromise = null;
    });
  }
  return indexPromise;
}

/** The saved state, or "" for none. */
export function savedState(): string {
  try {
    return localStorage.getItem(STATE_KEY) ?? "";
  } catch {
    return "";
  }
}

export function saveState(store: PackStore) {
  try {
    localStorage.setItem(STATE_KEY, store.state());
  } catch {
    // Private mode: changes last for this page only.
  }
}

function readLearnedAll(): LearnedMap {
  try {
    const raw = localStorage.getItem(LEARNED_KEY);
    if (!raw) return {};
    const parsed = JSON.parse(raw);
    return parsed && typeof parsed === "object" ? (parsed as LearnedMap) : {};
  } catch {
    return {};
  }
}

function writeLearnedAll(map: LearnedMap) {
  try {
    localStorage.setItem(LEARNED_KEY, JSON.stringify(map));
  } catch {
    // Ignore storage errors in private browsing.
  }
}

export function learnedPairs(methodId: string, previous: string): [string, number][] {
  return getLearnedPairs(readLearnedAll(), methodId, previous);
}

export function learnedCount(methodId?: string): number {
  return countLearnedPairs(readLearnedAll(), methodId);
}

export function recordLearnedPair(methodId: string, previous: string, word: string) {
  const all = readLearnedAll();
  if (addLearnedPair(all, methodId, previous, word)) {
    writeLearnedAll(all);
  }
}

export function clearLearnedPairs(methodId?: string) {
  if (!methodId) {
    try {
      localStorage.removeItem(LEARNED_KEY);
    } catch {
      // Ignore storage errors.
    }
    return;
  }
  const all = readLearnedAll();
  delete all[methodId];
  writeLearnedAll(all);
}

interface StoreLoadState {
  loaded: Set<string>;
  inflight: Map<string, Promise<void>>;
  lastState: string | null;
}

const storeStates = new WeakMap<PackStore, StoreLoadState>();

function getStoreState(store: PackStore): StoreLoadState {
  let state = storeStates.get(store);
  if (!state) {
    state = { loaded: new Set(), inflight: new Map(), lastState: null };
    storeStates.set(store, state);
  }
  return state;
}

/** Load bundled packs `targetIds` with the bundled packs they need. */
export async function loadPackClosure(store: PackStore, targetIds: string[]): Promise<void> {
  const index = await packIndex();
  const closure = resolvePackClosure(index, targetIds);
  const st = getStoreState(store);
  let addedAny = false;

  await Promise.all(
    closure.map(async (entry) => {
      if (st.loaded.has(entry.id)) return;
      let pending = st.inflight.get(entry.id);
      if (!pending) {
        pending = (async () => {
          const response = await fetch(`/packs/${entry.file}`);
          if (!response.ok) throw new Error(`Pack fetch failed: ${entry.id}`);
          const bytes = new Uint8Array(await response.arrayBuffer());
          store.addBundled(JSON.stringify(entry), bytes);
          st.loaded.add(entry.id);
          addedAny = true;
        })();
        st.inflight.set(entry.id, pending);
        pending.finally(() => st.inflight.delete(entry.id));
      }
      await pending;
    })
  );

  const state = savedState();
  if (addedAny || state !== st.lastState) {
    store.setState(state);
    store.rebuild();
    st.lastState = state;
  }
}

export function inputMethodStyle(store: PackStore, id: string): InputStyle {
  const raw = store.packJson(id);
  if (!raw) return "latin";
  const parsed = JSON.parse(raw) as { input_method?: { transliteration?: string | null } };
  return parsed.input_method?.transliteration ? "phonetic" : "latin";
}

/** The manifest's typing example: what to type, or the text itself when the style types it as it is. */
export function inputMethodExample(store: PackStore, id: string): string {
  const raw = store.packJson(id);
  if (!raw) return "";
  const parsed = JSON.parse(raw) as { input_method?: { example?: { input?: string; output?: string } } };
  const example = parsed.input_method?.example;
  return example?.input ?? example?.output ?? "";
}

/**
 * Active hardware-keyboard typing methods (phonetic, Romanized Latin, and English),
 * resolved from packs/index.json + saved state without fetching all pack ZIPs upfront.
 */
export async function typingInputMethods(store: PackStore): Promise<PackIndexEntry[]> {
  const index = await packIndex();
  return [...indexTypingInputMethods(index, savedState()), ...addedInputMethods(store)];
}

/** Add the packs kept from earlier visits, with the bundled packs they need. */
export async function loadAddedPacks(store: PackStore): Promise<void> {
  await loadPackClosure(store, await loadStoredPacks(store, packStorage));
  store.setState(savedState());
  store.rebuild();
}

/** Lazy-load only the requested pack and its transitive `requires` closure. */
export async function ensurePack(store: PackStore, id: string): Promise<void> {
  await loadPackClosure(store, [id]);
  const info = JSON.parse(store.list()).find((p: { id: string }) => p.id === id);
  if (!info?.active) throw new Error(info?.problem ?? `Unavailable input method: ${id}`);
}

export function candidates(store: PackStore, inputMethodId: string, word: string, limit = 8): Candidate[] {
  if (inputMethodStyle(store, inputMethodId) === "phonetic") {
    return (JSON.parse(store.candidates(inputMethodId, word, limit)) as Candidate[])
      .filter((c) => !store.blockedWord(inputMethodId, c.text, true));
  }
  const words = JSON.parse(store.latinPredictions(inputMethodId, word, limit)) as string[];
  return words
    .filter((w) => !store.blockedWord(inputMethodId, w, true))
    .map((text) => ({ text, kind: "word" as const }));
}

export function autocorrect(store: PackStore, inputMethodId: string, word: string): string | undefined {
  const style = inputMethodStyle(store, inputMethodId);
  const corrected = style === "phonetic"
    ? store.phoneticCorrection(inputMethodId, word)
    : store.latinCorrection(inputMethodId, word);
  return corrected ?? undefined;
}

export function nextWords(
  store: PackStore,
  inputMethodId: string,
  previous: string,
  learned: [string, number][],
  limit = 6
): string[] {
  if (!previous.trim()) return [];
  const words = JSON.parse(store.nextWords(inputMethodId, previous, JSON.stringify(learned), limit + 4)) as string[];
  return words.filter((w) => !store.blockedWord(inputMethodId, w, true)).slice(0, limit);
}

/** Converts typed text word by word with each word's best candidate (see PackStore::convert). */
export function convertText(store: PackStore, entry: PackIndexEntry, text: string): string {
  return store.convert(entry.id, text);
}
