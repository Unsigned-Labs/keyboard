import React, { useEffect, useMemo, useState } from "react";
import { createRoot } from "react-dom/client";
import init, { PackStore, Registry } from "@unsigned/transliterator-wasm";
import {
  exampleText,
  formatBytes,
  installedLanguages,
  installedRefs,
  installIds,
  installPacks,
  languageSetup,
  loadStoredPacks,
  moreWords,
  openRegistry,
  removePacks,
  resolvePackClosure,
  waysWithUpdates,
  type Language,
  type LanguageSetup,
  type PackRef,
  type SetupOption,
  type WasmRegistry,
} from "@unsigned/pack-client";
import { ThemeProvider } from "@/components/app/ThemeProvider";
import "@/styles/globals.css";
import {
  REGISTRY_SOURCE,
  packIndex,
  packStorage,
  registrySettings,
  saveRegistrySettings,
  savedState,
} from "./packs";

type Step = "closed" | "allow" | "languages" | "ways" | "extras" | "installing";

const control =
  "inline-flex min-h-9 items-center justify-center rounded-md border border-neutral-300 px-3 text-sm font-medium hover:border-neutral-950 hover:bg-neutral-100 disabled:cursor-not-allowed disabled:text-neutral-400 dark:border-neutral-700 dark:hover:border-white dark:hover:bg-neutral-900";
const panel = "mt-3 rounded-md border border-neutral-200 p-4 dark:border-neutral-800";
const muted = "text-sm text-neutral-500 dark:text-neutral-400";
const tag = "ml-2 rounded-sm border border-neutral-400 px-1.5 text-xs";

const loadedBy = new WeakMap<PackStore, Set<string>>();

/** Load bundled packs `ids` with the bundled packs they need. */
async function loadBundled(store: PackStore, ids: string[]) {
  const loaded = loadedBy.get(store) ?? new Set<string>();
  loadedBy.set(store, loaded);
  for (const entry of resolvePackClosure(await packIndex(), ids)) {
    if (loaded.has(entry.id)) continue;
    const response = await fetch(chrome.runtime.getURL(`packs/${entry.file}`));
    if (!response.ok) throw new Error(`Pack fetch failed: ${entry.id}`);
    store.addBundled(JSON.stringify(entry), new Uint8Array(await response.arrayBuffer()));
    loaded.add(entry.id);
  }
}

let storePromise: Promise<PackStore> | null = null;

/** The page's one engine instance and store, with the bundled and added packs it needs. */
function openStore(): Promise<PackStore> {
  storePromise ??= init({ module_or_path: chrome.runtime.getURL("transliterator_wasm_bg.wasm") }).then(async () => {
    const store = new PackStore();
    await loadBundled(store, await loadStoredPacks(store, packStorage));
    store.setState(await savedState());
    store.rebuild();
    return store;
  });
  return storePromise;
}

async function languageList(): Promise<Language[]> {
  const response = await fetch(chrome.runtime.getURL("languages.json"));
  if (!response.ok) throw new Error(`Language list fetch failed: ${response.status}`);
  return response.json();
}

/** Ask for access to the registry's host, which the extension doesn't have until allowed. */
function requestRegistryAccess(): Promise<boolean> {
  const origins = [`${REGISTRY_SOURCE.origin}/*`];
  return new Promise((resolve) => chrome.permissions.request({ origins }, (granted) => resolve(!!granted)));
}

function Options() {
  const [store, setStore] = useState<PackStore | null>(null);
  const [step, setStep] = useState<Step>("closed");
  const [allLanguages, setAllLanguages] = useState<Language[]>([]);
  const [registry, setRegistry] = useState<WasmRegistry | null>(null);
  const [installed, setInstalled] = useState<PackRef[]>([]);
  const [revision, setRevision] = useState(0);
  const [query, setQuery] = useState("");
  const [picked, setPicked] = useState<string[]>([]);
  const [chosen, setChosen] = useState<string[]>([]);
  const [withMoreWords, setWithMoreWords] = useState<Record<string, boolean>>({});
  const [progress, setProgress] = useState<[number, number]>([0, 0]);
  const [status, setStatus] = useState("");
  const [updates, setUpdates] = useState<string[] | null>(null);

  useEffect(() => {
    openStore().then(setStore).catch((err) => setStatus(`The keyboard can't load: ${err}`));
    languageList().then(setAllLanguages).catch(() => setStatus("The language list is unavailable."));
  }, []);

  useEffect(() => {
    if (store) packIndex().then((index) => setInstalled(installedRefs(store, index)));
  }, [store, revision]);

  const yours = useMemo(() => {
    void revision;
    return store ? installedLanguages(store) : [];
  }, [store, revision]);
  const nameOf = (code: string) => allLanguages.find((l) => l.codes.includes(code))?.name ?? code;

  async function connect(): Promise<WasmRegistry | null> {
    if (registry) return registry;
    const settings = await registrySettings();
    try {
      const opened = await openRegistry(Registry, REGISTRY_SOURCE, settings.minCreatedAt);
      await saveRegistrySettings({ allowed: true, minCreatedAt: Math.max(settings.minCreatedAt, opened.createdAt) });
      setRegistry(opened);
      return opened;
    } catch (err) {
      console.error("Registry:", err);
      setStatus("The language registry can't be reached or isn't signed. Try again later.");
      return null;
    }
  }

  async function start() {
    setStatus("");
    setPicked([]);
    setChosen([]);
    setWithMoreWords({});
    if (!(await registrySettings()).allowed) {
      setStep("allow");
      return;
    }
    if (await connect()) setStep("languages");
  }

  async function allow() {
    if (!(await requestRegistryAccess())) {
      setStatus("Downloads stay off.");
      setStep("closed");
      return;
    }
    await saveRegistrySettings({ ...(await registrySettings()), allowed: true });
    if (await connect()) setStep("languages");
  }

  function finish(message: string) {
    setRevision((r) => r + 1);
    setStep("closed");
    setStatus(message);
    setUpdates(null);
    chrome.runtime.sendMessage({ action: "packsChanged" }, () => void chrome.runtime.lastError);
  }

  const pickedLanguages = useMemo(() => allLanguages.filter((l) => picked.includes(l.code)), [allLanguages, picked]);
  const setups: [Language, LanguageSetup][] = useMemo(
    () => (registry ? pickedLanguages.map((l) => [l, languageSetup(registry, l, installed)]) : []),
    [registry, pickedLanguages, installed]
  );
  const toInstall = useMemo(
    () =>
      registry
        ? setups.flatMap(([language]) => installIds(registry, language, installed, chosen, withMoreWords[language.code] ?? false))
        : [],
    [registry, setups, installed, chosen, withMoreWords]
  );
  const downloadSize = useMemo(() => {
    if (!registry || !toInstall.length) return 0;
    try {
      return JSON.parse(registry.installPlan(JSON.stringify(toInstall), JSON.stringify(installed))).reduce(
        (sum: number, p: { size: number }) => sum + p.size,
        0
      );
    } catch {
      return 0;
    }
  }, [registry, toInstall, installed]);

  async function install(ids: string[], message: string) {
    if (!registry || !store || !ids.length) return;
    setStep("installing");
    setStatus("");
    try {
      const imported = await installPacks(
        store,
        registry,
        REGISTRY_SOURCE,
        ids,
        installed,
        packStorage,
        (ids) => loadBundled(store, ids),
        (done, total) => setProgress([done, total])
      );
      const way = ids.find((id) => imported.includes(id) && chosen.includes(id));
      if (way) chrome.storage.sync.set({ inputMethod: way });
      finish(message);
    } catch (err) {
      console.error("Install:", err);
      setStep("closed");
      setStatus(`Nothing was added: ${err instanceof Error ? err.message : String(err)}`);
    }
  }

  async function remove(ids: string[], what: string) {
    if (!store) return;
    try {
      await removePacks(store, ids, packStorage);
      await new Promise<void>((resolve) => chrome.storage.local.set({ packState: store.state() }, () => resolve()));
      finish(`Removed ${what}.`);
    } catch (err) {
      setStatus(`${what} can't be removed: ${err instanceof Error ? err.message : String(err)}`);
    }
  }

  async function checkUpdates() {
    setStatus("");
    if (!(await registrySettings()).allowed) {
      setStep("allow");
      return;
    }
    const opened = await connect();
    if (!opened) return;
    const found = waysWithUpdates(opened, yours.flatMap((l) => l.ways.map((w) => w.id)), installed);
    setUpdates(found);
    if (!found.length) setStatus("Everything is up to date.");
  }

  const shown = allLanguages.filter((l) => {
    const q = query.trim().toLowerCase();
    return !q || [l.name, l.native_name, ...l.codes, ...l.search].some((s) => s.toLowerCase().includes(q));
  });

  return (
    <div className="min-h-screen bg-white text-neutral-950 dark:bg-neutral-950 dark:text-white">
      <div className="mx-auto max-w-2xl px-5 py-8">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <h1 className="text-2xl font-semibold tracking-tight">Languages</h1>
          {step === "closed" && store && (
            <div className="flex gap-2">
              {yours.length > 0 && <button type="button" className={control} onClick={checkUpdates}>Check for updates</button>}
              <button type="button" className={control} onClick={start}>Add languages</button>
            </div>
          )}
        </div>
        <p className={`mt-1 ${muted}`}>English is built in. Add Indian languages from the Unsigned registry.</p>
        {!REGISTRY_SOURCE.verified && (
          <p className={`mt-1 ${muted}`}>Local test registry {REGISTRY_SOURCE.origin}: not verified (development build).</p>
        )}
        <p role="status" className={`mt-2 min-h-5 ${muted}`}>{status}</p>

        {step === "allow" && (
          <div className={panel}>
            <p className="font-medium">Download languages from the Unsigned registry?</p>
            <p className={`mt-1 ${muted}`}>
              The extension then fetches the language list and the packs you pick from {new URL(REGISTRY_SOURCE.origin).host}.
              It sends nothing about you or what you type. Typing stays offline.
            </p>
            <div className="mt-3 flex gap-2">
              <button type="button" className={control} onClick={allow}>Allow</button>
              <button type="button" className={control} onClick={() => setStep("closed")}>Not now</button>
            </div>
          </div>
        )}

        {step === "languages" && (
          <div className={panel}>
            <p className="font-medium">Choose languages</p>
            <input
              type="search"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder="Search languages"
              aria-label="Search languages"
              className={`${control} mt-3 w-full justify-start font-normal`}
            />
            <ul className="mt-3 grid max-h-80 gap-x-4 overflow-y-auto sm:grid-cols-2">
              {shown.map((l) => (
                <li key={l.code}>
                  <label className="flex min-h-10 cursor-pointer items-center gap-2">
                    <input
                      type="checkbox"
                      className="h-4 w-4 accent-black"
                      checked={picked.includes(l.code)}
                      onChange={(e) => setPicked((p) => (e.target.checked ? [...p, l.code] : p.filter((c) => c !== l.code)))}
                    />
                    <span>{l.name}</span>
                    {l.native_name !== l.name && <span lang={l.code} className={muted}>{l.native_name}</span>}
                  </label>
                </li>
              ))}
            </ul>
            <div className="mt-3 flex gap-2">
              <button type="button" className={control} disabled={!picked.length} onClick={() => setStep("ways")}>Next</button>
              <button type="button" className={control} onClick={() => setStep("closed")}>Cancel</button>
            </div>
          </div>
        )}

        {step === "ways" && (
          <div className={panel}>
            <p className="font-medium">Ways to type</p>
            {setups.map(([language, setup]) => (
              <div key={language.code} className="mt-4">
                <h2 className="font-medium">{language.name}</h2>
                {setup.ways_to_type.length === 0 && <p className={muted}>No way to type {language.name} yet.</p>}
                <ul>
                  {setup.ways_to_type.map((way) => (
                    <WayRow
                      key={way.id}
                      way={way}
                      lang={language.code}
                      checked={way.status === "installed" || chosen.includes(way.id)}
                      onToggle={(on) => setChosen((c) => (on ? [...c, way.id] : c.filter((id) => id !== way.id)))}
                    />
                  ))}
                </ul>
              </div>
            ))}
            <div className="mt-4 flex gap-2">
              <button type="button" className={control} onClick={() => setStep("languages")}>Back</button>
              <button type="button" className={control} disabled={!chosen.length} onClick={() => setStep("extras")}>Next</button>
            </div>
          </div>
        )}

        {step === "extras" && registry && (
          <div className={panel}>
            <p className="font-medium">Extras</p>
            {setups.map(([language, setup]) => {
              const state = moreWords(registry, language, installed, chosen);
              return (
                <div key={language.code} className="mt-4">
                  <h2 className="font-medium">{language.name}</h2>
                  {state === "available" || state === "installed" ? (
                    <label className="flex min-h-10 cursor-pointer items-center gap-2">
                      <input
                        type="checkbox"
                        className="h-4 w-4 accent-black"
                        disabled={state === "installed"}
                        checked={state === "installed" || (withMoreWords[language.code] ?? false)}
                        onChange={(e) => setWithMoreWords((m) => ({ ...m, [language.code]: e.target.checked }))}
                      />
                      <span>More word suggestions</span>
                      <span className={muted}>
                        {state === "installed"
                          ? "Installed"
                          : formatBytes(setup.add_ons.filter((a) => a.status !== "installed").reduce((s, a) => s + a.download_bytes, 0))}
                      </span>
                    </label>
                  ) : (
                    <p className={muted}>No extras for the ways to type you chose.</p>
                  )}
                </div>
              );
            })}
            <div className="mt-4 flex gap-2">
              <button type="button" className={control} onClick={() => setStep("ways")}>Back</button>
              <button
                type="button"
                className={control}
                disabled={!toInstall.length}
                onClick={() => install(toInstall, `Added ${pickedLanguages.map((l) => l.name).join(", ")}.`)}
              >
                Install{downloadSize ? ` (${formatBytes(downloadSize)})` : ""}
              </button>
            </div>
          </div>
        )}

        {step === "installing" && (
          <div className={panel}>
            <p className="font-medium">Adding languages…</p>
            <progress className="mt-3 w-full accent-black" value={progress[0]} max={progress[1] || 1} />
            <p className={`mt-1 ${muted}`}>{formatBytes(progress[0])} of {formatBytes(progress[1])}</p>
          </div>
        )}

        {updates && updates.length > 0 && step === "closed" && (
          <div className={panel}>
            <p className="font-medium">Updates</p>
            <ul className="mt-2">
              {yours.flatMap((l) => l.ways).filter((w) => updates.includes(w.id)).map((w) => (
                <li key={w.id} className="min-h-8">{w.name}</li>
              ))}
            </ul>
            <button type="button" className={`${control} mt-3`} onClick={() => install(updates, "Updated.")}>Update</button>
          </div>
        )}

        <ul className="mt-4 grid gap-4">
          {yours.map((language) => (
            <li key={language.code} className="rounded-md border border-neutral-200 p-4 dark:border-neutral-800">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <h2 className="font-medium">{nameOf(language.code)}</h2>
                <button
                  type="button"
                  className={`${control} text-xs`}
                  onClick={() => remove(language.packs.map((p) => p.id), nameOf(language.code))}
                >
                  Remove {nameOf(language.code)}
                </button>
              </div>
              <ul className="mt-2">
                {language.ways.map((way) => (
                  <li
                    key={way.id}
                    className="flex min-h-10 flex-wrap items-center justify-between gap-2 border-t border-neutral-200 dark:border-neutral-800"
                  >
                    <span>
                      {way.name}
                      {way.example && <span lang={language.code} className={`ml-3 ${muted}`}>{exampleText(way.example)}</span>}
                      {way.wordSuggestions && <span className={tag}>Word suggestions</span>}
                    </span>
                    <button type="button" className="text-sm underline underline-offset-4" onClick={() => remove([way.id], way.name)}>
                      Remove
                    </button>
                  </li>
                ))}
              </ul>
            </li>
          ))}
        </ul>
      </div>
    </div>
  );
}

function WayRow({ way, lang, checked, onToggle }: { way: SetupOption; lang: string; checked: boolean; onToggle: (on: boolean) => void }) {
  const installed = way.status === "installed";
  return (
    <li className="border-t border-neutral-200 py-2 dark:border-neutral-800">
      <label className="flex cursor-pointer items-start gap-2">
        <input
          type="checkbox"
          className="mt-1 h-4 w-4 accent-black"
          checked={checked}
          disabled={installed}
          onChange={(e) => onToggle(e.target.checked)}
        />
        <span className="min-w-0">
          <span className="font-medium">{way.name}</span>
          {way.word_suggestions && <span className={tag}>Word suggestions</span>}
          <span className={`ml-2 ${muted}`}>{installed ? "Installed" : formatBytes(way.download_bytes)}</span>
          {way.description && <span className={`block ${muted}`}>{way.description}</span>}
          {way.example && <span lang={lang} className="block font-mono text-sm">{exampleText(way.example)}</span>}
        </span>
      </label>
    </li>
  );
}

createRoot(document.getElementById("root")!).render(
  <React.StrictMode>
    <ThemeProvider>
      <Options />
    </ThemeProvider>
  </React.StrictMode>
);
