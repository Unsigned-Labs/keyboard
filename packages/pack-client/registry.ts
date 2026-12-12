// Registry installs for the web app and the browser extension. Every decision (signature, newest
// version, what a language offers, what to download, what removing takes along, whether a download
// matches the catalog) is made by the Rust core through the wasm `Registry` and `PackStore`.

import type { PackIndex, PackIndexEntry } from "./index";

export const REGISTRY_ORIGIN = "https://registry.keyboard.unsigned.in";

export interface RegistrySource {
  origin: string;
  /** False only for a local test registry in a development build: no signature is read. */
  verified: boolean;
}

/** The registry to use. A test registry URL counts only in development builds. */
export function registrySource(testUrl: string | undefined, production: boolean): RegistrySource {
  if (production || !testUrl) return { origin: REGISTRY_ORIGIN, verified: true };
  return { origin: testUrl.replace(/\/+$/, ""), verified: false };
}

/** A language people can add, from tools/data/indian/languages.json. */
export interface Language {
  code: string;
  name: string;
  native_name: string;
  /** Its code and other ISO 639 codes. */
  codes: string[];
  search: string[];
}

export interface TypingExample {
  input?: string;
  output: string;
}

export type SetupRole = "way_to_type" | "more_words" | "emoji_search" | "translation" | "voice" | "part";
export type InstallStatus = "not_installed" | "update_available" | "installed";
export type MoreWords = "none" | "inactive" | "installed" | "available";

export interface SetupOption {
  id: string;
  version: string;
  name: string;
  description?: string;
  script?: string;
  role: SetupRole;
  example?: TypingExample;
  word_suggestions: boolean;
  word_list?: string;
  status: InstallStatus;
  installed_version?: string;
  download_bytes: number;
}

export interface LanguageSetup {
  ways_to_type: SetupOption[];
  add_ons: SetupOption[];
  extras: SetupOption[];
}

export interface PackRef {
  id: string;
  version: string;
}

export interface PlanEntry extends PackRef {
  name: string;
  size: number;
  sha256: string;
  dependencies: { id: string }[];
}

export interface ListedPack {
  id: string;
  kind: string;
  version: string;
  name: string;
  language?: string;
  script?: string;
  dependencies: string[];
  origin: "bundled" | "imported";
  removable: boolean;
  disabled: boolean;
  removed: boolean;
  active: boolean;
  problem?: string;
}

/** The wasm `Registry` methods used here. */
export interface WasmRegistry {
  readonly createdAt: number;
  languageSetup(codesJson: string, installedJson: string): string;
  moreWords(codesJson: string, installedJson: string, chosenJson: string): string;
  installIds(codesJson: string, installedJson: string, chosenJson: string, moreWords: boolean): string;
  installPlan(idsJson: string, installedJson: string): string;
  accept(id: string, version: string, bytes: Uint8Array): void;
  importInto(store: never): string;
  free(): void;
}

export interface WasmRegistryFactory {
  openSigned(catalog: Uint8Array, signature: string, minCreatedAt: number): WasmRegistry;
  openUnverified(catalog: Uint8Array): WasmRegistry;
}

/** The wasm `PackStore` methods used here. */
export interface WasmPackStore {
  list(): string;
  addImported(bytes: Uint8Array): string;
  importedBytes(id: string): Uint8Array | undefined;
  removalPlan(idsJson: string): string;
  remove(id: string): string;
  packJson(id: string): string | undefined;
}

/** Where added pack ZIPs are kept between visits. */
export interface PackStorage {
  all(): Promise<[string, Uint8Array][]>;
  put(id: string, bytes: Uint8Array): Promise<void>;
  delete(id: string): Promise<void>;
}

/** Added packs in IndexedDB (the page's origin, or the extension's own origin). */
export function indexedDbPackStorage(name = "unsigned-keyboard"): PackStorage {
  const STORE = "packs";
  let db: Promise<IDBDatabase> | null = null;
  const open = () => {
    db ??= new Promise((resolve, reject) => {
      const request = indexedDB.open(name, 1);
      request.onupgradeneeded = () => request.result.createObjectStore(STORE);
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(request.error);
    });
    return db;
  };
  const run = <T>(mode: IDBTransactionMode, work: (store: IDBObjectStore) => IDBRequest<T> | void) =>
    open().then(
      (database) =>
        new Promise<T | undefined>((resolve, reject) => {
          const tx = database.transaction(STORE, mode);
          const request = work(tx.objectStore(STORE));
          tx.oncomplete = () => resolve(request ? request.result : undefined);
          tx.onerror = () => reject(tx.error);
        })
    );
  return {
    async all() {
      const out: [string, Uint8Array][] = [];
      await open().then(
        (database) =>
          new Promise<void>((resolve, reject) => {
            const tx = database.transaction(STORE, "readonly");
            const cursor = tx.objectStore(STORE).openCursor();
            cursor.onsuccess = () => {
              const c = cursor.result;
              if (!c) return;
              out.push([String(c.key), new Uint8Array(c.value as ArrayBuffer)]);
              c.continue();
            };
            tx.oncomplete = () => resolve();
            tx.onerror = () => reject(tx.error);
          })
      );
      return out;
    },
    async put(id, bytes) {
      await run("readwrite", (s) => s.put(bytes.slice().buffer, id));
    },
    async delete(id) {
      await run("readwrite", (s) => s.delete(id));
    },
  };
}

/** Fetch the catalog; a verified source also needs its signature, no older than `minCreatedAt`. */
export async function openRegistry(
  factory: WasmRegistryFactory,
  source: RegistrySource,
  minCreatedAt: number,
  fetchFn: typeof fetch = fetch
): Promise<WasmRegistry> {
  const get = async (path: string) => {
    const response = await fetchFn(`${source.origin}/${path}`, { cache: "no-cache" });
    if (!response.ok) throw new Error(`${path}: ${response.status}`);
    return response;
  };
  const catalog = new Uint8Array(await (await get("catalog.json")).arrayBuffer());
  if (!source.verified) return factory.openUnverified(catalog);
  const signature = await (await get("catalog.json.sig")).text();
  return factory.openSigned(catalog, signature, minCreatedAt);
}

export function listPacks(store: WasmPackStore): ListedPack[] {
  return JSON.parse(store.list()) as ListedPack[];
}

/** Every pack the device has: the bundled ones in the index and the added ones. */
export function installedRefs(store: WasmPackStore, index: PackIndex): PackRef[] {
  const refs = new Map<string, string>(index.packs.map((p) => [p.id, p.version]));
  for (const p of listPacks(store)) if (!p.removed) refs.set(p.id, p.version);
  return [...refs].map(([id, version]) => ({ id, version }));
}

export function languageSetup(registry: WasmRegistry, language: Language, installed: PackRef[]): LanguageSetup {
  return JSON.parse(registry.languageSetup(JSON.stringify(language.codes), JSON.stringify(installed)));
}

export function moreWords(registry: WasmRegistry, language: Language, installed: PackRef[], chosen: string[]): MoreWords {
  return JSON.parse(registry.moreWords(JSON.stringify(language.codes), JSON.stringify(installed), JSON.stringify(chosen)));
}

export function installIds(
  registry: WasmRegistry,
  language: Language,
  installed: PackRef[],
  chosen: string[],
  withMoreWords: boolean
): string[] {
  return JSON.parse(
    registry.installIds(JSON.stringify(language.codes), JSON.stringify(installed), JSON.stringify(chosen), withMoreWords)
  );
}

export function installPlan(registry: WasmRegistry, ids: string[], installed: PackRef[]): PlanEntry[] {
  return JSON.parse(registry.installPlan(JSON.stringify(ids), JSON.stringify(installed)));
}

/**
 * Download the newest versions of `ids` with the packs they bring, check each against the catalog,
 * import them into `store` together and keep them in `storage`. `loadBundled` loads the bundled
 * packs they use first. Returns the imported ids.
 */
export async function installPacks(
  store: WasmPackStore,
  registry: WasmRegistry,
  source: RegistrySource,
  ids: string[],
  installed: PackRef[],
  storage: PackStorage,
  loadBundled: (ids: string[]) => Promise<void>,
  onProgress: (done: number, total: number) => void = () => {},
  fetchFn: typeof fetch = fetch
): Promise<string[]> {
  const plan = installPlan(registry, ids, installed);
  const planned = new Set(plan.map((p) => p.id));
  await loadBundled([...new Set(plan.flatMap((p) => p.dependencies.map((d) => d.id)))].filter((id) => !planned.has(id)));
  const total = plan.reduce((sum, p) => sum + p.size, 0);
  let done = 0;
  onProgress(done, total);
  for (const entry of plan) {
    const response = await fetchFn(`${source.origin}/objects/${entry.sha256}.zip`);
    if (!response.ok) throw new Error(`${entry.name}: ${response.status}`);
    registry.accept(entry.id, entry.version, new Uint8Array(await response.arrayBuffer()));
    done += entry.size;
    onProgress(done, total);
  }
  const imported = JSON.parse(registry.importInto(store as never)) as string[];
  for (const id of imported) {
    const bytes = store.importedBytes(id);
    if (bytes) await storage.put(id, bytes);
  }
  return imported;
}

/** Remove packs with what they take along (see the core's removal plan). Returns the removed ids. */
export async function removePacks(store: WasmPackStore, ids: string[], storage: PackStorage): Promise<string[]> {
  const plan = JSON.parse(store.removalPlan(JSON.stringify(ids))) as { order: string[]; blocked_by: string[] };
  if (plan.blocked_by.length) throw new Error(`${plan.blocked_by.join(", ")} is part of the keyboard`);
  const added = new Set(listPacks(store).filter((p) => p.origin === "imported").map((p) => p.id));
  for (const id of plan.order) {
    store.remove(id);
    if (added.has(id)) await storage.delete(id);
  }
  return plan.order;
}

/** Add the kept packs to `store`. Returns the bundled packs they need, to load next. */
export async function loadStoredPacks(store: WasmPackStore, storage: PackStorage): Promise<string[]> {
  const needs = new Set<string>();
  for (const [id, bytes] of await storage.all()) {
    try {
      const info = JSON.parse(store.addImported(bytes)) as { dependencies?: string[] };
      for (const dep of info.dependencies ?? []) needs.add(dep);
    } catch (err) {
      console.error(`Kept pack ${id} can't be read:`, err);
    }
  }
  return [...needs];
}

/** Added ways to type that are usable, shaped like index entries. */
export function addedInputMethods(store: WasmPackStore): PackIndexEntry[] {
  return listPacks(store)
    .filter((p) => p.origin === "imported" && p.kind === "input_method" && p.active)
    .map((p) => ({
      id: p.id,
      kind: p.kind,
      version: p.version,
      name: p.name,
      language: p.language,
      script: p.script,
      file: "",
      removable: true,
    }));
}

export interface InstalledWay {
  id: string;
  name: string;
  example?: TypingExample;
  wordSuggestions: boolean;
}

export interface InstalledLanguage {
  code: string;
  ways: InstalledWay[];
  /** Every added pack of the language. */
  packs: ListedPack[];
}

function primary(tag?: string): string {
  return (tag ?? "").trim().split("-")[0].toLowerCase();
}

/** Added packs by language, with the ways to type each brings. */
export function installedLanguages(store: WasmPackStore): InstalledLanguage[] {
  const added = listPacks(store).filter((p) => p.origin === "imported" && primary(p.language));
  const active = new Set(listPacks(store).filter((p) => p.active).map((p) => p.id));
  const byCode = new Map<string, ListedPack[]>();
  for (const p of added) byCode.set(primary(p.language), [...(byCode.get(primary(p.language)) ?? []), p]);
  return [...byCode].map(([code, packs]) => ({
    code,
    packs,
    ways: packs
      .filter((p) => p.kind === "input_method")
      .map((p) => {
        const facts = JSON.parse(store.packJson(p.id) ?? "{}") as {
          input_method?: { dictionary?: string | null; example?: TypingExample };
        };
        const dictionary = facts.input_method?.dictionary;
        return {
          id: p.id,
          name: p.name,
          example: facts.input_method?.example,
          wordSuggestions: !!dictionary && active.has(dictionary),
        };
      })
      .sort((a, b) => a.name.localeCompare(b.name)),
  }));
}

/** Installed ways to type with a newer version of themselves or a pack they bring. */
export function waysWithUpdates(registry: WasmRegistry, ways: string[], installed: PackRef[]): string[] {
  return ways.filter((id) => {
    try {
      return installPlan(registry, [id], installed).length > 0;
    } catch {
      return false;
    }
  });
}

export function formatBytes(bytes: number): string {
  if (bytes >= 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  if (bytes >= 1024) return `${Math.round(bytes / 1024)} KB`;
  return `${bytes} B`;
}

/** `namaste → नमस्ते`, or the output alone for a style that types it directly. */
export function exampleText(example?: TypingExample): string {
  if (!example) return "";
  return example.input ? `${example.input} → ${example.output}` : example.output;
}
