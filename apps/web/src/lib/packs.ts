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

export type InputStyle = "phonetic" | "latin";

const STATE_KEY = "unsigned-keyboard.pack-state";
const LEARNED_KEY = "unsigned-keyboard.learned";
const MAX_LEARNED_PREV = 200;
const MAX_LEARNED_NEXT = 16;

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

type LearnedMap = Record<string, Record<string, Record<string, number>>>;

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
  const key = previous.trim().toLowerCase();
  if (!key) return [];
  const all = readLearnedAll();
  const next = all[methodId]?.[key];
  if (!next) return [];
  return Object.entries(next).filter(([, count]) => typeof count === "number" && count > 0);
}

export function learnedCount(methodId?: string): number {
  const all = readLearnedAll();
  const methods = methodId ? [all[methodId] ?? {}] : Object.values(all);
  let total = 0;
  for (const prevMap of methods) {
    for (const nextMap of Object.values(prevMap)) {
      total += Object.keys(nextMap).length;
    }
  }
  return total;
}

export function recordLearnedPair(methodId: string, previous: string, word: string) {
  const prev = previous.trim().toLowerCase();
  const next = word.trim();
  if (!prev || !next || next.length > 40) return;
  const all = readLearnedAll();
  const byMethod = (all[methodId] ??= {});
  const keys = Object.keys(byMethod);
  if (!byMethod[prev] && keys.length >= MAX_LEARNED_PREV) {
    delete byMethod[keys[0]];
  }
  const followers = (byMethod[prev] ??= {});
  followers[next] = Math.min(1000, (followers[next] ?? 0) + 1);
  const followerEntries = Object.entries(followers);
  if (followerEntries.length > MAX_LEARNED_NEXT) {
    followerEntries.sort((a, b) => b[1] - a[1]);
    byMethod[prev] = Object.fromEntries(followerEntries.slice(0, MAX_LEARNED_NEXT));
  }
  writeLearnedAll(all);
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

export function inputMethodStyle(store: PackStore, id: string): InputStyle {
  const raw = store.packJson(id);
  if (!raw) return "latin";
  const parsed = JSON.parse(raw) as { input_method?: { transliteration?: string | null } };
  return parsed.input_method?.transliteration ? "phonetic" : "latin";
}

/**
 * Active hardware-keyboard typing methods (phonetic, Romanized Latin, and English);
 * the core decides which installed packs are usable.
 */
export async function typingInputMethods(store: PackStore): Promise<PackIndexEntry[]> {
  await ensureCatalog(store);
  const index = await packIndex();
  const active = new Map<string, InputStyle>();
  for (const p of JSON.parse(store.list()) as { id: string; kind: string; active: boolean }[]) {
    if (p.kind !== "input_method" || !p.active) continue;
    const detail = JSON.parse(store.packJson(p.id)!) as {
      script?: string;
      input_method?: { transliteration?: string | null };
    };
    if (detail.input_method?.transliteration) {
      active.set(p.id, "phonetic");
    } else if (detail.script?.toLowerCase() === "latn") {
      active.set(p.id, "latin");
    }
  }
  const order = (entry: PackIndexEntry) => {
    const style = active.get(entry.id);
    if (style === "phonetic") return 0;
    if (entry.language === "en") return 2;
    return 1;
  };
  return index.packs
    .filter((entry) => active.has(entry.id))
    .sort((a, b) => order(a) - order(b) || a.id.localeCompare(b.id));
}

export async function ensurePack(store: PackStore, id: string): Promise<void> {
  await ensureCatalog(store);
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

/** "অসমীয়া · Assamese (Phonetic)" / "অসমীয়া · Assamese (Latin)" / "English". */
export function languageLabel(entry: PackIndexEntry): string {
  if (!entry.language) return entry.name;
  const isLatinVariant = entry.id.endsWith(".latin");
  const isPhoneticVariant = entry.id.endsWith(".phonetic");
  const suffix = isPhoneticVariant ? " (Phonetic)" : isLatinVariant ? " (Latin)" : "";
  try {
    const native = new Intl.DisplayNames([entry.language], { type: "language" }).of(entry.language);
    const english = new Intl.DisplayNames(["en"], { type: "language" }).of(entry.language);
    const own = native && native !== english ? native : entry.name;
    const base = english && own !== english ? `${own} · ${english}` : own;
    return `${base}${suffix}`;
  } catch {
    return `${entry.name}${suffix}`;
  }
}
