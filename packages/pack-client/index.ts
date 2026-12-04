export interface PackDependency {
  id: string;
  version: string;
  optional?: boolean;
}

export interface PackIndexEntry {
  id: string;
  kind: string;
  version: string;
  name: string;
  language?: string;
  script?: string;
  requires?: PackDependency[];
  file: string;
  size?: number;
  sha256?: string;
  removable: boolean;
}

export interface PackIndex {
  format_version: number;
  platform: string;
  default_input_method: string;
  packs: PackIndexEntry[];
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

export type LearnedMap = Record<string, Record<string, Record<string, number>>>;

export const MAX_LEARNED_PREV = 200;
export const MAX_LEARNED_NEXT = 16;
export const MAX_LEARNED_WORD_LEN = 40;
export const MAX_LEARNED_COUNT = 1000;

export const EDGE_PUNCTUATION =
  /^[.,!?;:'"()[\]{}<>«»“”‘’।॥\-—–]+|[.,!?;:'"()[\]{}<>«»“”‘’।॥\-—–]+$/g;

export function stripEdgePunctuation(word: string): string {
  return word.replace(EDGE_PUNCTUATION, "");
}

export function wordBeforeCaretInText(
  text: string,
  caret: number
): { start: number; end: number; text: string } | null {
  const before = text.slice(0, caret);
  const match = /\S+$/.exec(before);
  if (!match) return null;
  return { start: caret - match[0].length, end: caret, text: match[0] };
}

export function previousWordBefore(text: string): string {
  const parts = text.trim().split(/\s+/).filter(Boolean);
  return parts.length ? stripEdgePunctuation(parts[parts.length - 1]) : "";
}

export function previousTwoWords(text: string): [string, string] | null {
  const parts = text.trim().split(/\s+/u).filter(Boolean);
  if (parts.length < 2) return null;
  const a = stripEdgePunctuation(parts[parts.length - 2]);
  const b = stripEdgePunctuation(parts[parts.length - 1]);
  return a && b ? [a, b] : null;
}

export function parsePackState(raw: string): { removed: Set<string>; disabled: Set<string> } {
  if (!raw.trim()) return { removed: new Set(), disabled: new Set() };
  try {
    const parsed = JSON.parse(raw) as Partial<PackState>;
    return {
      removed: new Set(Array.isArray(parsed.removed) ? parsed.removed : []),
      disabled: new Set(Array.isArray(parsed.disabled) ? parsed.disabled : []),
    };
  } catch {
    return { removed: new Set(), disabled: new Set() };
  }
}

/**
 * Resolve the transitive `requires` closure (including optional packs present in the index)
 * for one or more target pack IDs, preserving index order without duplicates.
 */
export function resolvePackClosure(index: PackIndex, targetIds: string[]): PackIndexEntry[] {
  const byId = new Map<string, PackIndexEntry>(index.packs.map((p) => [p.id, p]));
  const needed = new Set<string>();
  const queue = [...targetIds];
  while (queue.length > 0) {
    const id = queue.shift()!;
    if (needed.has(id)) continue;
    const entry = byId.get(id);
    if (!entry) continue;
    needed.add(id);
    for (const dep of entry.requires ?? []) {
      if (!needed.has(dep.id) && byId.has(dep.id)) {
        queue.push(dep.id);
      }
    }
  }
  return index.packs.filter((p) => needed.has(p.id));
}

/** Determine whether an index entry is a phonetic or Latin hardware-keyboard typing method. */
export function indexEntryInputStyle(index: PackIndex, entry: PackIndexEntry): InputStyle | null {
  if (entry.kind !== "input_method") return null;
  const byId = new Map<string, PackIndexEntry>(index.packs.map((p) => [p.id, p]));
  const hasTranslit = (entry.requires ?? []).some((dep) => {
    const target = byId.get(dep.id);
    return target?.kind === "transliteration" || dep.id.includes(".transliteration.");
  });
  if (hasTranslit || entry.id.endsWith(".phonetic")) return "phonetic";
  if (entry.script?.toLowerCase() === "latn" || entry.id.endsWith(".latin")) return "latin";
  return null;
}

/**
 * List active hardware-keyboard typing methods from the pack index and saved state
 * without fetching every pack ZIP upfront.
 */
export function indexTypingInputMethods(index: PackIndex, rawState = ""): PackIndexEntry[] {
  const { removed, disabled } = parsePackState(rawState);
  const byId = new Map<string, PackIndexEntry>(index.packs.map((p) => [p.id, p]));
  const isInactive = (entry: PackIndexEntry) => (entry.removable && removed.has(entry.id)) || disabled.has(entry.id);

  const hasActiveDeps = (entry: PackIndexEntry, seen = new Set<string>()): boolean => {
    if (isInactive(entry)) return false;
    if (seen.has(entry.id)) return true;
    seen.add(entry.id);
    for (const dep of entry.requires ?? []) {
      if (dep.optional) continue;
      const target = byId.get(dep.id);
      if (!target || !hasActiveDeps(target, seen)) return false;
    }
    return true;
  };

  const styles = new Map<string, InputStyle>();
  for (const entry of index.packs) {
    const style = indexEntryInputStyle(index, entry);
    if (style && hasActiveDeps(entry)) {
      styles.set(entry.id, style);
    }
  }
  const order = (entry: PackIndexEntry) => {
    const style = styles.get(entry.id);
    if (style === "phonetic") return 0;
    if (entry.language === "en") return 2;
    return 1;
  };
  return index.packs
    .filter((entry) => styles.has(entry.id))
    .sort((a, b) => order(a) - order(b) || a.id.localeCompare(b.id));
}

export function getLearnedPairs(all: LearnedMap, methodId: string, previous: string): [string, number][] {
  const key = previous.trim().toLowerCase();
  if (!key) return [];
  const next = all[methodId]?.[key];
  if (!next) return [];
  return Object.entries(next).filter(([, count]) => typeof count === "number" && count > 0);
}

export function countLearnedPairs(all: LearnedMap, methodId?: string): number {
  const methods = methodId ? [all[methodId] ?? {}] : Object.values(all);
  let total = 0;
  for (const prevMap of methods) {
    for (const nextMap of Object.values(prevMap)) {
      total += Object.keys(nextMap).length;
    }
  }
  return total;
}

export function addLearnedPair(
  all: LearnedMap,
  methodId: string,
  previous: string,
  word: string
): boolean {
  const prev = previous.trim().toLowerCase();
  const next = word.trim();
  if (!prev || !next || next.length > MAX_LEARNED_WORD_LEN) return false;
  const byMethod = (all[methodId] ??= {});
  const keys = Object.keys(byMethod);
  if (!byMethod[prev] && keys.length >= MAX_LEARNED_PREV) {
    delete byMethod[keys[0]];
  }
  const followers = (byMethod[prev] ??= {});
  followers[next] = Math.min(MAX_LEARNED_COUNT, (followers[next] ?? 0) + 1);
  const followerEntries = Object.entries(followers);
  if (followerEntries.length > MAX_LEARNED_NEXT) {
    followerEntries.sort((a, b) => b[1] - a[1]);
    byMethod[prev] = Object.fromEntries(followerEntries.slice(0, MAX_LEARNED_NEXT));
  }
  return true;
}

/** The language's own name and its English name (with style suffix), from CLDR via Intl. */
export function languageNames(
  entry: Pick<PackIndexEntry, "id" | "name" | "language">
): { name: string; nativeName: string } {
  const suffix = entry.id.endsWith(".phonetic")
    ? " (Phonetic)"
    : entry.id.endsWith(".latin")
      ? " (Latin)"
      : "";
  if (!entry.language) return { name: `${entry.name}${suffix}`, nativeName: entry.name };
  try {
    const baseName = new Intl.DisplayNames(["en"], { type: "language" }).of(entry.language) ?? entry.name;
    const native = new Intl.DisplayNames([entry.language], { type: "language" }).of(entry.language);
    return {
      name: `${baseName}${suffix}`,
      nativeName: native && native !== baseName ? native : entry.name,
    };
  } catch {
    return { name: `${entry.name}${suffix}`, nativeName: entry.name };
  }
}

/** "অসমীয়া · Assamese (Phonetic)" / "অসমীয়া · Assamese (Latin)" / "English". */
export function languageLabel(entry: Pick<PackIndexEntry, "id" | "name" | "language">): string {
  if (!entry.language) return entry.name;
  const suffix = entry.id.endsWith(".phonetic")
    ? " (Phonetic)"
    : entry.id.endsWith(".latin")
      ? " (Latin)"
      : "";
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
