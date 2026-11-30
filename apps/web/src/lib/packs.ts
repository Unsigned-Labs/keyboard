import type { PackStore } from "@unsigned/transliterator-wasm";

/** public/packs/index.json, written by packtool (`packtool build … --platform web`). */
export interface PackIndex {
  format_version: number;
  platform: string;
  default_input_method: string;
  packs: PackIndexEntry[];
}

export interface PackIndexEntry {
  id: string;
  kind: string;
  version: string;
  name: string;
  language?: string;
  script?: string;
  requires?: { id: string; version: string; optional?: boolean }[];
  file: string;
  size: number;
  sha256: string;
  removable: boolean;
}

/** state.json kept by the core: packs the user removed or switched off. */
export interface PackState {
  format: string;
  version: number;
  removed: string[];
  disabled: string[];
}

export interface Candidate {
  text: string;
  kind: "word" | "transliteration" | "completion" | "latin";
}

const STATE_KEY = "unsigned-keyboard.pack-state";

let indexPromise: Promise<PackIndex> | null = null;

export function packIndex(): Promise<PackIndex> {
  indexPromise ??= fetch("/packs/index.json").then((r) => r.json());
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

const catalogs = new WeakMap<PackStore, Promise<void>>();

/** File IO only: all dependency, version and enabled-state policy is in the core. */
async function ensureCatalog(store: PackStore): Promise<void> {
  let pending = catalogs.get(store);
  if (!pending) {
    pending = (async () => {
      const index = await packIndex();
      const files = await Promise.all(index.packs.map(async (entry) => {
        const response = await fetch(`/packs/${entry.file}`);
        if (!response.ok) throw new Error(`Pack fetch failed: ${entry.id}`);
        return { entry, bytes: new Uint8Array(await response.arrayBuffer()) };
      }));
      for (const { entry, bytes } of files) store.addBundled(bytes, entry.removable);
      store.setState(savedState());
      store.rebuild();
    })();
    pending.catch(() => catalogs.delete(store));
    catalogs.set(store, pending);
  }
  return pending;
}

/** Only active phonetic methods; the core decides which installed packs are usable. */
export async function typingInputMethods(store: PackStore): Promise<PackIndexEntry[]> {
  await ensureCatalog(store);
  const index = await packIndex();
  const active = new Set<string>(JSON.parse(store.list())
    .filter((p: { id: string; kind: string; active: boolean }) =>
      p.kind === "input_method" && p.active && JSON.parse(store.packJson(p.id)!).input_method.transliteration)
    .map((p: { id: string }) => p.id));
  return index.packs.filter((entry) => active.has(entry.id));
}

export async function ensurePack(store: PackStore, id: string): Promise<void> {
  await ensureCatalog(store);
  const info = JSON.parse(store.list()).find((p: { id: string }) => p.id === id);
  if (!info?.active) throw new Error(info?.problem ?? `Unavailable input method: ${id}`);
}

export function candidates(store: PackStore, inputMethodId: string, word: string, limit = 8): Candidate[] {
  return JSON.parse(store.candidates(inputMethodId, word, limit));
}

/** Converts typed text word by word with each word's best candidate (see PackStore::convert). */
export function convertText(store: PackStore, entry: PackIndexEntry, text: string): string {
  return store.convert(entry.id, text);
}

/** "অসমীয়া · Assamese": the language's own name and its English name, from CLDR via Intl. */
export function languageLabel(entry: PackIndexEntry): string {
  if (!entry.language) return entry.name;
  try {
    const native = new Intl.DisplayNames([entry.language], { type: "language" }).of(entry.language);
    const english = new Intl.DisplayNames(["en"], { type: "language" }).of(entry.language);
    // Browsers without the language's own CLDR names return the English name; the pack's name is
    // in the language itself.
    const own = native && native !== english ? native : entry.name;
    return english && own !== english ? `${own} · ${english}` : own;
  } catch {
    return entry.name;
  }
}
