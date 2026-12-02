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

/** Ask the background core rather than duplicating its dependency and enabled-state resolver. */
export function typingInputMethods(): Promise<PackIndexEntry[]> {
  return new Promise((resolve, reject) => chrome.runtime.sendMessage({ action: "inputMethods" }, (response) => {
    if (chrome.runtime.lastError) reject(new Error(chrome.runtime.lastError.message));
    else if (response?.error) reject(new Error(response.error));
    else resolve(response.inputMethods);
  }));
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
