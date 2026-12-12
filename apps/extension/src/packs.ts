import {
  nativeLanguageName,
  type Candidate,
  type InputStyle,
  type PackIndex,
  type PackIndexEntry,
} from "@unsigned/pack-client";

export { nativeLanguageName, type Candidate, type InputStyle, type PackIndex, type PackIndexEntry };

export interface ExtensionSettings {
  isEnabled: boolean;
  autocorrect: boolean;
  nextWord: boolean;
  incognito: boolean;
}

export const DEFAULT_SETTINGS: ExtensionSettings = {
  isEnabled: true,
  autocorrect: true,
  nextWord: true,
  incognito: false,
};

/** chrome.storage.local key of the core's state.json (removed and switched-off packs). */
export const STATE_KEY = "packState";
export const LEARNED_KEY = "learnedPairs";

let indexPromise: Promise<PackIndex> | null = null;

export function packIndex(): Promise<PackIndex> {
  if (!indexPromise) {
    indexPromise = fetch(chrome.runtime.getURL("packs/index.json")).then((r) => {
      if (!r.ok) throw new Error(`Pack index fetch failed: ${r.status}`);
      return r.json() as Promise<PackIndex>;
    });
    indexPromise.catch(() => {
      indexPromise = null;
    });
  }
  return indexPromise;
}

export function savedState(): Promise<string> {
  return new Promise((resolve) => chrome.storage.local.get(STATE_KEY, (data) => resolve(data[STATE_KEY] ?? "")));
}

/** Ask the background core rather than duplicating its dependency and enabled-state resolver. */
export function typingInputMethods(): Promise<PackIndexEntry[]> {
  return new Promise((resolve, reject) =>
    chrome.runtime.sendMessage({ action: "inputMethods" }, (response) => {
      if (chrome.runtime.lastError) reject(new Error(chrome.runtime.lastError.message));
      else if (response?.error) reject(new Error(response.error));
      else resolve(response.inputMethods);
    })
  );
}
