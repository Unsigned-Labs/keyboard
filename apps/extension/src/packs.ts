import {
  indexedDbPackStorage,
  nativeLanguageName,
  registrySource,
  type PackStorage,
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
/** chrome.storage.local key of `{allowed, minCreatedAt}` for the registry. */
export const REGISTRY_KEY = "registry";

/** Packs added from the registry, kept in the extension's IndexedDB. */
export const packStorage: PackStorage = indexedDbPackStorage();

declare const __REGISTRY_TEST_URL__: string;
declare const __PRODUCTION__: boolean;

/** Development builds (`NODE_ENV=development REGISTRY_TEST_URL=…`) may read a local test registry. */
export const REGISTRY_SOURCE = registrySource(__REGISTRY_TEST_URL__ || undefined, __PRODUCTION__);

export interface RegistrySettings {
  /** Downloads from the registry are allowed. Off until the person allows them. */
  allowed: boolean;
  /** Signing time of the newest verified catalog, so an older one is refused. */
  minCreatedAt: number;
}

export function registrySettings(): Promise<RegistrySettings> {
  return new Promise((resolve) =>
    chrome.storage.local.get(REGISTRY_KEY, (data) => {
      const saved = (data[REGISTRY_KEY] ?? {}) as Partial<RegistrySettings>;
      resolve({ allowed: saved.allowed === true, minCreatedAt: Number(saved.minCreatedAt) || 0 });
    })
  );
}

export function saveRegistrySettings(settings: RegistrySettings): Promise<void> {
  return new Promise((resolve) => chrome.storage.local.set({ [REGISTRY_KEY]: settings }, () => resolve()));
}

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
