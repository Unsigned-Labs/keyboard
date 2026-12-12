"use client";

import { useEffect, useMemo, useState } from "react";
import { Registry, type PackStore } from "@unsigned/transliterator-wasm";
import {
  exampleText,
  formatBytes,
  installedLanguages,
  installedRefs,
  installIds,
  installPacks,
  languageSetup,
  moreWords,
  openRegistry,
  removePacks,
  waysWithUpdates,
  type Language,
  type LanguageSetup,
  type SetupOption,
  type WasmRegistry,
} from "@unsigned/pack-client";
import {
  languages as loadLanguages,
  loadPackClosure,
  packIndex,
  packStorage,
  REGISTRY_SOURCE,
  registrySettings,
  saveRegistrySettings,
  saveState,
} from "@/lib/packs";

type Step = "closed" | "allow" | "languages" | "ways" | "extras" | "installing";

interface Props {
  store: PackStore;
  /** Packs were added or removed; `added` is a way to type to switch to. */
  onChange: (added?: string) => void;
}

export function LanguagePacks({ store, onChange }: Props) {
  const [step, setStep] = useState<Step>("closed");
  const [allLanguages, setAllLanguages] = useState<Language[]>([]);
  const [registry, setRegistry] = useState<WasmRegistry | null>(null);
  const [installed, setInstalled] = useState<{ id: string; version: string }[]>([]);
  const [revision, setRevision] = useState(0);
  const [query, setQuery] = useState("");
  const [picked, setPicked] = useState<string[]>([]);
  const [chosen, setChosen] = useState<string[]>([]);
  const [withMoreWords, setWithMoreWords] = useState<Record<string, boolean>>({});
  const [progress, setProgress] = useState<[number, number]>([0, 0]);
  const [status, setStatus] = useState("");
  const [updates, setUpdates] = useState<string[] | null>(null);

  useEffect(() => {
    loadLanguages().then(setAllLanguages).catch(() => setStatus("The language list is unavailable. Reload to try again."));
  }, []);

  useEffect(() => {
    packIndex().then((index) => setInstalled(installedRefs(store, index)));
  }, [store, revision]);

  const yours = useMemo(() => {
    void revision;
    return installedLanguages(store);
  }, [store, revision]);
  const nameOf = (code: string) => allLanguages.find((l) => l.codes.includes(code))?.name ?? code;

  async function connect(): Promise<WasmRegistry | null> {
    if (registry) return registry;
    const settings = registrySettings();
    try {
      const opened = await openRegistry(Registry, REGISTRY_SOURCE, settings.minCreatedAt);
      saveRegistrySettings({ allowed: true, minCreatedAt: Math.max(settings.minCreatedAt, opened.createdAt) });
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
    if (!registrySettings().allowed) {
      setStep("allow");
      return;
    }
    if (await connect()) setStep("languages");
  }

  async function allow() {
    saveRegistrySettings({ ...registrySettings(), allowed: true });
    if (await connect()) setStep("languages");
  }

  function finish(message: string, added?: string) {
    setRevision((r) => r + 1);
    setStep("closed");
    setStatus(message);
    setUpdates(null);
    saveState(store);
    onChange(added);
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
    if (!registry || !ids.length) return;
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
        (ids) => loadPackClosure(store, ids),
        (done, total) => setProgress([done, total])
      );
      const way = ids.find((id) => imported.includes(id) && chosen.includes(id));
      finish(message, way);
    } catch (err) {
      console.error("Install:", err);
      setStep("closed");
      setStatus(`Nothing was added: ${err instanceof Error ? err.message : String(err)}`);
    }
  }

  async function remove(ids: string[], what: string) {
    try {
      await removePacks(store, ids, packStorage);
      finish(`Removed ${what}.`);
    } catch (err) {
      setStatus(`${what} can't be removed: ${err instanceof Error ? err.message : String(err)}`);
    }
  }

  async function checkUpdates() {
    setStatus("");
    if (!registrySettings().allowed) {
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
    <section aria-labelledby="languages-heading" className="mt-8 border-t pt-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h2 id="languages-heading" className="site-heading">Languages</h2>
        <div className="flex flex-wrap gap-2">
          {yours.length > 0 && step === "closed" && (
            <button type="button" className="site-control" onClick={checkUpdates}>Check for updates</button>
          )}
          {step === "closed" && (
            <button type="button" className="site-control" onClick={start}>Add languages</button>
          )}
        </div>
      </div>
      {!REGISTRY_SOURCE.verified && (
        <p className="mt-2 text-sm text-muted-foreground">
          Local test registry {REGISTRY_SOURCE.origin}: not verified (development build).
        </p>
      )}
      <p role="status" className="mt-2 min-h-5 text-sm text-muted-foreground">{status}</p>

      {step === "allow" && (
        <div className="mt-3 border p-4">
          <p className="font-medium">Download languages from the Unsigned registry?</p>
          <p className="mt-1 text-sm text-muted-foreground">
            This site then fetches the language list and the packs you pick from {new URL(REGISTRY_SOURCE.origin).host}.
            It sends nothing about you or what you type. Typing stays offline.
          </p>
          <div className="mt-3 flex gap-2">
            <button type="button" className="site-control" onClick={allow}>Allow</button>
            <button type="button" className="site-control" onClick={() => setStep("closed")}>Not now</button>
          </div>
        </div>
      )}

      {step === "languages" && (
        <div className="mt-3 border p-4">
          <p className="font-medium">Choose languages</p>
          <input
            type="search"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder="Search languages"
            aria-label="Search languages"
            className="site-control mt-3 w-full justify-start"
          />
          <ul className="mt-3 grid max-h-80 gap-x-4 overflow-y-auto sm:grid-cols-2">
            {shown.map((l) => (
              <li key={l.code}>
                <label className="flex min-h-11 cursor-pointer items-center gap-2">
                  <input
                    type="checkbox"
                    className="h-4 w-4 accent-black"
                    checked={picked.includes(l.code)}
                    onChange={(e) => setPicked((p) => (e.target.checked ? [...p, l.code] : p.filter((c) => c !== l.code)))}
                  />
                  <span>{l.name}</span>
                  {l.native_name !== l.name && <span lang={l.code} className="native-text text-muted-foreground">{l.native_name}</span>}
                </label>
              </li>
            ))}
          </ul>
          <div className="mt-3 flex gap-2">
            <button type="button" className="site-control" disabled={!picked.length} onClick={() => setStep("ways")}>Next</button>
            <button type="button" className="site-control" onClick={() => setStep("closed")}>Cancel</button>
          </div>
        </div>
      )}

      {step === "ways" && (
        <div className="mt-3 border p-4">
          <p className="font-medium">Ways to type</p>
          {setups.map(([language, setup]) => (
            <div key={language.code} className="mt-4">
              <h3 className="font-medium">{language.name}</h3>
              {setup.ways_to_type.length === 0 && (
                <p className="text-sm text-muted-foreground">No way to type {language.name} yet.</p>
              )}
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
            <button type="button" className="site-control" onClick={() => setStep("languages")}>Back</button>
            <button type="button" className="site-control" disabled={!chosen.length} onClick={() => setStep("extras")}>Next</button>
          </div>
        </div>
      )}

      {step === "extras" && registry && (
        <div className="mt-3 border p-4">
          <p className="font-medium">Extras</p>
          {setups.map(([language, setup]) => {
            const state = moreWords(registry, language, installed, chosen);
            return (
              <div key={language.code} className="mt-4">
                <h3 className="font-medium">{language.name}</h3>
                {state === "available" || state === "installed" ? (
                  <label className="flex min-h-11 cursor-pointer items-center gap-2">
                    <input
                      type="checkbox"
                      className="h-4 w-4 accent-black"
                      disabled={state === "installed"}
                      checked={state === "installed" || (withMoreWords[language.code] ?? false)}
                      onChange={(e) => setWithMoreWords((m) => ({ ...m, [language.code]: e.target.checked }))}
                    />
                    <span>More word suggestions</span>
                    {state === "installed" && <span className="text-sm text-muted-foreground">Installed</span>}
                    {state === "available" && (
                      <span className="text-sm text-muted-foreground">
                        {formatBytes(setup.add_ons.filter((a) => a.status !== "installed").reduce((s, a) => s + a.download_bytes, 0))}
                      </span>
                    )}
                  </label>
                ) : (
                  <p className="text-sm text-muted-foreground">No extras for the ways to type you chose.</p>
                )}
              </div>
            );
          })}
          <div className="mt-4 flex gap-2">
            <button type="button" className="site-control" onClick={() => setStep("ways")}>Back</button>
            <button
              type="button"
              className="site-control"
              disabled={!toInstall.length}
              onClick={() => install(toInstall, `Added ${pickedLanguages.map((l) => l.name).join(", ")}.`)}
            >
              Install{downloadSize ? ` (${formatBytes(downloadSize)})` : ""}
            </button>
          </div>
        </div>
      )}

      {step === "installing" && (
        <div className="mt-3 border p-4">
          <p className="font-medium">Adding languages…</p>
          <progress className="mt-3 w-full accent-black" value={progress[0]} max={progress[1] || 1} />
          <p className="mt-1 text-sm text-muted-foreground">
            {formatBytes(progress[0])} of {formatBytes(progress[1])}
          </p>
        </div>
      )}

      {updates && updates.length > 0 && step === "closed" && (
        <div className="mt-3 border p-4">
          <p className="font-medium">Updates</p>
          <ul className="mt-2">
            {yours.flatMap((l) => l.ways).filter((w) => updates.includes(w.id)).map((w) => (
              <li key={w.id} className="min-h-9">{w.name}</li>
            ))}
          </ul>
          <button type="button" className="site-control mt-3" onClick={() => install(updates, "Updated.")}>Update</button>
        </div>
      )}

      {yours.length > 0 && (
        <ul className="mt-4 grid gap-4">
          {yours.map((language) => (
            <li key={language.code} className="border p-4">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <h3 className="font-medium">{nameOf(language.code)}</h3>
                <button
                  type="button"
                  className="site-control text-xs"
                  onClick={() => remove(language.packs.map((p) => p.id), nameOf(language.code))}
                >
                  Remove {nameOf(language.code)}
                </button>
              </div>
              <ul className="mt-2">
                {language.ways.map((way) => (
                  <li key={way.id} className="flex min-h-11 flex-wrap items-center justify-between gap-2 border-t">
                    <span>
                      {way.name}
                      {way.example && (
                        <span lang={language.code} className="native-text ml-3 text-sm text-muted-foreground">{exampleText(way.example)}</span>
                      )}
                      {way.wordSuggestions && <span className="ml-3 border px-1.5 text-xs">Word suggestions</span>}
                    </span>
                    <button type="button" className="site-link min-h-9 text-sm" onClick={() => remove([way.id], way.name)}>
                      Remove
                    </button>
                  </li>
                ))}
              </ul>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

function WayRow({ way, lang, checked, onToggle }: { way: SetupOption; lang: string; checked: boolean; onToggle: (on: boolean) => void }) {
  const installed = way.status === "installed";
  return (
    <li className="border-t py-2">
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
          {way.word_suggestions && <span className="ml-2 border px-1.5 text-xs">Word suggestions</span>}
          <span className="ml-2 text-sm text-muted-foreground">
            {installed ? "Installed" : formatBytes(way.download_bytes)}
          </span>
          {way.description && <span className="block text-sm text-muted-foreground">{way.description}</span>}
          {way.example && <span lang={lang} className="native-text site-mono block text-sm">{exampleText(way.example)}</span>}
        </span>
      </label>
    </li>
  );
}
