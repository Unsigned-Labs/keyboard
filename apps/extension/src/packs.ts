/** packs/index.json, written by packtool (`packtool build … --platform extension`). */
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
  removable: boolean;
}

export interface Candidate {
  text: string;
  kind: "word" | "transliteration" | "completion" | "latin";
}

export const DEFAULT_INPUT_METHOD = "in.unsigned.input.as.phonetic";
/** chrome.storage.local key of the core's state.json (removed and switched-off packs). */
export const STATE_KEY = "packState";

let indexPromise: Promise<PackIndex> | null = null;

export function packIndex(): Promise<PackIndex> {
  indexPromise ??= fetch(chrome.runtime.getURL("packs/index.json")).then((r) => r.json());
  return indexPromise;
}

export function savedState(): Promise<string> {
  return new Promise((resolve) => chrome.storage.local.get(STATE_KEY, (data) => resolve(data[STATE_KEY] ?? "")));
}

function usable(index: PackIndex, id: string, state: { removed?: string[]; disabled?: string[] } | null, depth = 0): boolean {
  const entry = index.packs.find((p) => p.id === id);
  if (!entry || depth > 16) return false;
  if (state?.removed?.includes(id)) return false;
  if (state?.disabled?.includes(id) && entry.removable) return false;
  return (entry.requires ?? []).every((r) => r.optional || usable(index, r.id, state, depth + 1));
}

/** Input methods that turn typed Latin text into a script, without switched-off parts. */
export async function typingInputMethods(): Promise<PackIndexEntry[]> {
  const index = await packIndex();
  let state = null;
  try {
    state = JSON.parse((await savedState()) || "null");
  } catch {
    state = null;
  }
  const kind = (id: string) => index.packs.find((p) => p.id === id)?.kind;
  return index.packs.filter((p) =>
    p.kind === "input_method" &&
    (p.requires ?? []).some((r) => kind(r.id) === "transliteration") &&
    usable(index, p.id, state));
}

/** The language's own name and its English name, from CLDR via Intl. */
export function languageNames(entry: PackIndexEntry): { name: string; nativeName: string } {
  if (!entry.language) return { name: entry.name, nativeName: entry.name };
  try {
    const name = new Intl.DisplayNames(["en"], { type: "language" }).of(entry.language) ?? entry.name;
    const native = new Intl.DisplayNames([entry.language], { type: "language" }).of(entry.language);
    // Without the language's own CLDR names the browser returns the English one; the pack's name
    // is in the language itself.
    return { name, nativeName: native && native !== name ? native : entry.name };
  } catch {
    return { name: entry.name, nativeName: entry.name };
  }
}
