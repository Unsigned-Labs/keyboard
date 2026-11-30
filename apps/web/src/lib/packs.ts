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
const loaded = new Set<string>();
const loading = new Map<string, Promise<void>>();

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

function parsedState(): PackState | null {
  try {
    return JSON.parse(savedState());
  } catch {
    return null;
  }
}

/** Whether a pack and everything it needs are installed and switched on. */
function usable(index: PackIndex, id: string, state: PackState | null, depth = 0): boolean {
  const entry = index.packs.find((p) => p.id === id);
  if (!entry || depth > 16) return false;
  if (state?.removed.includes(id)) return false;
  if (state?.disabled.includes(id) && entry.removable) return false;
  return (entry.requires ?? []).every((r) => r.optional || usable(index, r.id, state, depth + 1));
}

/** Input methods that turn typed Latin text into a script; the ones a physical keyboard can use. */
export async function typingInputMethods(): Promise<PackIndexEntry[]> {
  const index = await packIndex();
  const state = parsedState();
  const kind = (id: string) => index.packs.find((p) => p.id === id)?.kind;
  return index.packs.filter((p) =>
    p.kind === "input_method" &&
    (p.requires ?? []).some((r) => kind(r.id) === "transliteration") &&
    usable(index, p.id, state));
}

/** Loads an input method and the packs it needs (the core checks hashes, versions and state). */
export async function ensurePack(store: PackStore, id: string): Promise<void> {
  if (loaded.has(id)) return;
  let pending = loading.get(id);
  if (!pending) {
    pending = (async () => {
      const index = await packIndex();
      const needed: PackIndexEntry[] = [];
      const visit = (packId: string) => {
        const entry = index.packs.find((p) => p.id === packId);
        if (!entry || needed.includes(entry) || loaded.has(packId)) return;
        needed.push(entry);
        (entry.requires ?? []).forEach((r) => visit(r.id));
      };
      visit(id);
      const files = await Promise.all(needed.map(async (entry) => {
        const buffer: ArrayBuffer = await fetch(`/packs/${entry.file}`).then((r) => r.arrayBuffer());
        return { entry, bytes: new Uint8Array(buffer) };
      }));
      for (const { entry, bytes } of files) {
        store.addBundled(bytes, entry.removable);
        loaded.add(entry.id);
      }
      store.setState(savedState());
      store.rebuild();
      const problem = JSON.parse(store.list()).find((p: { id: string; problem?: string }) => p.id === id)?.problem;
      if (problem) throw new Error(`${id}: ${problem}`);
    })();
    pending.catch(() => loading.delete(id));
    loading.set(id, pending);
  }
  return pending;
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
