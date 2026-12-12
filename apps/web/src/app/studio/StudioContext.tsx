"use client";

import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import init, { buildDraft, buildThemes, openDraft, PackStore } from "@unsigned/transliterator-wasm";
import { loadStoredPacks } from "@unsigned/pack-client";
import { packIndex, packStorage } from "@/lib/packs";
import {
  bumpPatch,
  createLayout,
  createMethod,
  createThemeDraft,
  errorMessage,
  makeDraft,
  matchingDictionary,
  maxBundleBytes,
  readEditorDraft,
  schemeFrom,
  type Appearance,
  type Draft,
  type ExportOptions,
  type Key,
  type LayoutPack,
  type LayoutPage,
  type MethodPack,
  type SchemePack,
  type ThemeDraft,
  type ThemeTokens,
} from "./model";

/** A transliteration pack id, "" for none, or "opened" for rules from an opened ZIP. */
export type SchemeChoice = string;

/** A transliteration pack on this site to start from: bundled, or added under Languages. */
export interface SchemeOption {
  id: string;
  name: string;
}

export type Selection = { row: number; key: number };

type Templates = {
  layout: LayoutPack["layout"];
  method: MethodPack;
  lightTheme?: ThemeTokens;
  darkTheme?: ThemeTokens;
};

type Snapshot = {
  draft: Draft;
  schemeChoice: SchemeChoice;
  scheme?: SchemePack;
  rules: string;
  words: string;
  themes: ThemeDraft[];
};

let wasmReady: Promise<unknown> | undefined;
function initializeEngine() {
  wasmReady ??= init({ module_or_path: "/transliterator_wasm_bg.wasm" }).catch((error) => {
    wasmReady = undefined;
    throw error;
  });
  return wasmReady;
}

/** The transliteration packs added under Languages, kept in this site's storage. */
async function addedSchemes(): Promise<SchemeOption[]> {
  await initializeEngine();
  const store = new PackStore();
  try {
    await loadStoredPacks(store, packStorage);
    store.rebuild();
    return (JSON.parse(store.list()) as { id: string; kind: string; name: string }[])
      .filter((p) => p.kind === "transliteration")
      .map((p) => ({ id: p.id, name: p.name }));
  } finally {
    store.free();
  }
}

/** An added pack as JSON. */
async function addedPack<T>(id: string): Promise<T> {
  await initializeEngine();
  const store = new PackStore();
  try {
    await loadStoredPacks(store, packStorage);
    store.rebuild();
    const json = store.packJson(id);
    if (!json) throw new Error(`Could not load ${id}.`);
    return JSON.parse(json);
  } finally {
    store.free();
  }
}

async function bundledPack<T>(id: string, signal: AbortSignal): Promise<T> {
  const index = await packIndex();
  const needed: string[] = [];
  const visit = (packId: string) => {
    const entry = index.packs.find((p) => p.id === packId);
    if (!entry || needed.includes(packId)) return;
    needed.push(packId);
    (entry.requires ?? []).filter((r) => !r.optional).forEach((r) => visit(r.id));
  };
  visit(id);
  if (!needed.length) throw new Error(`Could not load ${id}.`);
  await initializeEngine();
  const store = new PackStore();
  try {
    for (const packId of needed) {
      const entry = index.packs.find((p) => p.id === packId)!;
      const response = await fetch(`/packs/${entry.file}`, { signal });
      if (!response.ok) throw new Error(`Could not load ${packId} (${response.status}).`);
      store.addBundled(JSON.stringify(entry), new Uint8Array(await response.arrayBuffer()));
    }
    store.rebuild();
    return JSON.parse(store.packJson(id) ?? "null");
  } finally {
    store.free();
  }
}

function downloadZip(bytes: Uint8Array, fileName: string) {
  const clean = fileName.trim() || "keyboard-pack.zip";
  const finalName = clean.toLowerCase().endsWith(".zip") ? clean : `${clean}.zip`;
  const url = URL.createObjectURL(new Blob([bytes as BlobPart], { type: "application/zip" }));
  const anchor = document.createElement("a");
  anchor.download = finalName;
  anchor.href = url;
  document.body.appendChild(anchor);
  anchor.click();
  anchor.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

const MAX_HISTORY = 60;

type StudioContextValue = {
  templates?: Templates;
  draft?: Draft;
  loadError: string;
  engine: "loading" | "ready" | "error";
  status?: { text: string; error?: boolean };
  setStatus: (status?: { text: string; error?: boolean }) => void;
  opening: boolean;
  template: string;
  setTemplate: (t: string) => void;
  pageId: string;
  selectPage: (id: string) => void;
  selection: Selection;
  setSelection: (s: Selection) => void;
  previewPageId: string;
  setPreviewPageId: (id: string) => void;
  preview: string;
  setPreview: (next: string | ((text: string) => string)) => void;
  resetPreviewContext: () => void;
  shift: boolean;
  setShift: (s: boolean | ((v: boolean) => boolean)) => void;
  pressPreviewKey: (key: Key, output: string) => void;
  converted?: string;
  previewCandidates: { text: string; kind: string }[];
  conversionError?: string;
  hasLanguagePreview: boolean;
  schemeChoice: SchemeChoice;
  chooseScheme: (choice: SchemeChoice) => void;
  schemeOptions: SchemeOption[];
  scheme?: SchemePack;
  rules: string;
  setRules: (text: string) => void;
  words: string;
  setWords: (text: string) => void;
  schemeError: string;
  themes: ThemeDraft[];
  selectedThemeIndex: number;
  setSelectedThemeIndex: (i: number) => void;
  addTheme: (appearance: Appearance) => void;
  duplicateTheme: (index: number) => void;
  removeTheme: (index: number) => void;
  updateTheme: (index: number, updater: (t: ThemeDraft) => ThemeDraft) => void;
  exportOptions: ExportOptions;
  setExportOptions: (updater: (prev: ExportOptions) => ExportOptions) => void;
  editLayout: (change: (pages: LayoutPage[], page: LayoutPage) => void) => void;
  updateDraft: (updater: (current: Draft) => Draft) => void;
  applyTemplate: () => void;
  openBundle: (file: File) => Promise<void>;
  bumpVersion: () => void;
  exportBundle: () => void;
  canUndo: boolean;
  canRedo: boolean;
  undo: () => void;
  redo: () => void;
  historyCount: number;
};

const StudioContext = createContext<StudioContextValue | null>(null);

export function StudioProvider({ children }: { children: ReactNode }) {
  const [templates, setTemplates] = useState<Templates>();
  const [draft, setDraft] = useState<Draft>();
  const [loadError, setLoadError] = useState("");
  const [engine, setEngine] = useState<"loading" | "ready" | "error">("loading");
  const [pageId, setPageId] = useState("base");
  const [selection, setSelection] = useState<Selection>({ row: 0, key: 0 });
  const [previewPageId, setPreviewPageId] = useState("base");
  const [previewState, setPreviewState] = useState<{ text: string; context: string; store?: PackStore }>({
    text: "",
    context: "",
  });
  const [shift, setShift] = useState(false);
  const [status, setStatus] = useState<{ text: string; error?: boolean }>();
  const [opening, setOpening] = useState(false);
  const [template, setTemplate] = useState("qwerty");
  const [schemeChoice, setSchemeChoice] = useState<SchemeChoice>("");
  const [schemeOptions, setSchemeOptions] = useState<SchemeOption[]>([]);
  const [scheme, setScheme] = useState<SchemePack>();
  const [rules, setRules] = useState("");
  const [words, setWords] = useState("");
  const [schemeError, setSchemeError] = useState("");
  const [themes, setThemes] = useState<ThemeDraft[]>([]);
  const [selectedThemeIndex, setSelectedThemeIndex] = useState(0);
  const [exportOptions, setExportOptionsState] = useState<ExportOptions>({
    fileName: "keyboard-pack.zip",
    includeLayout: true,
    includeScheme: true,
    includeDictionary: true,
    includeThemes: false,
  });
  const [previewStore, setPreviewStore] = useState<{ key: object; store?: PackStore; error?: string }>();

  // Undo / Redo stacks of immutable snapshots
  const [past, setPast] = useState<Snapshot[]>([]);
  const [future, setFuture] = useState<Snapshot[]>([]);
  const stateRef = useRef<{
    draft?: Draft;
    schemeChoice: SchemeChoice;
    scheme?: SchemePack;
    rules: string;
    words: string;
    themes: ThemeDraft[];
  }>({ draft, schemeChoice, scheme, rules, words, themes });
  stateRef.current = { draft, schemeChoice, scheme, rules, words, themes };

  const recordSnapshot = useCallback(() => {
    const cur = stateRef.current;
    if (!cur.draft) return;
    const snap: Snapshot = structuredClone({
      draft: cur.draft,
      schemeChoice: cur.schemeChoice,
      scheme: cur.scheme,
      rules: cur.rules,
      words: cur.words,
      themes: cur.themes,
    });
    setPast((prev) => [...prev.slice(-(MAX_HISTORY - 1)), snap]);
    setFuture([]);
  }, []);

  const applySnapshot = useCallback((snap: Snapshot) => {
    setDraft(snap.draft);
    setSchemeChoice(snap.schemeChoice);
    setScheme(snap.scheme);
    setRules(snap.rules);
    setWords(snap.words);
    setThemes(snap.themes);
    setSelectedThemeIndex((i) => Math.min(i, Math.max(0, snap.themes.length - 1)));
    setStatus(undefined);
  }, []);

  const undo = useCallback(() => {
    setPast((prev) => {
      if (!prev.length || !stateRef.current.draft) return prev;
      const target = prev[prev.length - 1];
      const currentSnap: Snapshot = structuredClone({
        draft: stateRef.current.draft,
        schemeChoice: stateRef.current.schemeChoice,
        scheme: stateRef.current.scheme,
        rules: stateRef.current.rules,
        words: stateRef.current.words,
        themes: stateRef.current.themes,
      });
      setFuture((f) => [currentSnap, ...f.slice(0, MAX_HISTORY - 1)]);
      applySnapshot(target);
      return prev.slice(0, -1);
    });
  }, [applySnapshot]);

  const redo = useCallback(() => {
    setFuture((prev) => {
      if (!prev.length || !stateRef.current.draft) return prev;
      const target = prev[0];
      const currentSnap: Snapshot = structuredClone({
        draft: stateRef.current.draft,
        schemeChoice: stateRef.current.schemeChoice,
        scheme: stateRef.current.scheme,
        rules: stateRef.current.rules,
        words: stateRef.current.words,
        themes: stateRef.current.themes,
      });
      setPast((p) => [...p.slice(-(MAX_HISTORY - 1)), currentSnap]);
      applySnapshot(target);
      return prev.slice(1);
    });
  }, [applySnapshot]);

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      const target = e.target as HTMLElement | null;
      const inEditable = target && (target.tagName === "INPUT" || target.tagName === "TEXTAREA" || target.isContentEditable);
      if (inEditable) return;
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "z") {
        e.preventDefault();
        if (e.shiftKey) redo();
        else undo();
      } else if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "y") {
        e.preventDefault();
        redo();
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [undo, redo]);

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    void Promise.all([
      bundledPack<{ layout: LayoutPack["layout"] }>("in.unsigned.layout.qwerty", signal),
      bundledPack<{ language: string; script: string; input_method: MethodPack["input_method"] }>("in.unsigned.input.en", signal),
      bundledPack<{ theme: ThemeTokens }>("in.unsigned.theme.light", signal).catch(() => undefined),
      bundledPack<{ theme: ThemeTokens }>("in.unsigned.theme.dark", signal).catch(() => undefined),
    ])
      .then(([qwerty, english, lightPack, darkPack]) => {
        if (signal.aborted) return;
        const source = {
          language: english.language,
          script: english.script,
          input_method: english.input_method,
        } as MethodPack;
        setTemplates({
          layout: qwerty.layout,
          method: source,
          lightTheme: lightPack?.theme,
          darkTheme: darkPack?.theme,
        });
        const method = createMethod(source, { manifest: { id: "" }, layout: qwerty.layout } as LayoutPack);
        const first = createLayout(method.id, qwerty.layout, false);
        const starter = {
          layout: first,
          method: { ...method, input_method: { ...method.input_method, layout: first.manifest.id } },
        };
        setDraft((current) => current ?? starter);
        setThemes((current) =>
          current.length
            ? current
            : [
                createThemeDraft("light", "Custom Light", lightPack?.theme),
                createThemeDraft("dark", "Custom Dark", darkPack?.theme),
              ]
        );
      })
      .catch((error) => {
        if (!signal.aborted) setLoadError(errorMessage(error));
      });
    void initializeEngine()
      .then(() => {
        if (!signal.aborted) setEngine("ready");
      })
      .catch(() => {
        if (!signal.aborted) setEngine("error");
      });
    return () => controller.abort();
  }, []);

  useEffect(() => {
    packIndex()
      .then(async (index) => [
        ...index.packs.filter((p) => p.kind === "transliteration").map((p) => ({ id: p.id, name: p.name })),
        ...(await addedSchemes()),
      ])
      .then(setSchemeOptions)
      .catch(() => setSchemeOptions([]));
  }, []);

  useEffect(() => {
    if (!schemeChoice || schemeChoice === "opened") return;
    const controller = new AbortController();
    const { signal } = controller;
    void packIndex()
      .then((index) =>
        index.packs.some((p) => p.id === schemeChoice)
          ? bundledPack<{ language: string; script: string; schema: unknown }>(schemeChoice, signal)
          : addedPack<{ language: string; script: string; schema: unknown }>(schemeChoice)
      )
      .then((pack) => {
        if (signal.aborted) return;
        setRules(JSON.stringify(pack.schema, null, 2));
        const currentMethodId = draft?.method.id;
        if (currentMethodId) {
          setScheme(schemeFrom(currentMethodId, pack.language, pack.script, pack.schema));
        }
        setDraft((current) => {
          if (!current) return current;
          const native = new Intl.DisplayNames([pack.language], { type: "language" }).of(pack.language) ?? pack.language;
          return {
            ...current,
            method: {
              ...current.method,
              language: pack.language,
              script: pack.script,
              input_method: { ...current.method.input_method, short_label: Array.from(native)[0] },
            },
          };
        });
      })
      .catch((error) => {
        if (!signal.aborted) setSchemeError(errorMessage(error));
      });
    return () => controller.abort();
  }, [schemeChoice, draft?.method.id]);

  const languagePreview = useMemo(() => {
    if (!draft || (!scheme && !words.trim() && !draft.layout.layout.composition?.transforms?.length)) return;
    try {
      return { draft: makeDraft(draft, scheme, rules, words, [], { scheme: true, dictionary: true, themes: false }) };
    } catch (error) {
      return { error: errorMessage(error) };
    }
  }, [draft, scheme, rules, words]);

  useEffect(() => {
    if (engine !== "ready" || !languagePreview?.draft) return;
    let store: PackStore | null = null;
    const timer = setTimeout(() => {
      const nextStore = new PackStore();
      try {
        nextStore.import(buildDraft(JSON.stringify(languagePreview.draft)), true);
        store = nextStore;
        setPreviewStore({ key: languagePreview, store: nextStore });
      } catch (error) {
        nextStore.free();
        setPreviewStore({ key: languagePreview, error: errorMessage(error) });
      }
    }, 250);
    return () => {
      clearTimeout(timer);
      store?.free();
    };
  }, [engine, languagePreview]);

  const activePreview = previewStore?.key === languagePreview ? previewStore : undefined;
  const preview = previewState.text;
  const converted = draft && activePreview?.store?.convert(draft.method.id, preview);
  const previewWord = /\S+$/.exec(preview)?.[0];
  const previewCandidates = useMemo(() => {
    if (!draft || !activePreview?.store || !previewWord || !scheme) return [];
    try {
      return JSON.parse(activePreview.store.candidates(draft.method.id, previewWord, 5)) as {
        text: string;
        kind: string;
      }[];
    } catch {
      return [];
    }
  }, [draft, activePreview, previewWord, scheme]);
  const conversionError = languagePreview?.error ?? activePreview?.error;

  const setPreview = useCallback((next: string | ((text: string) => string)) => {
    setPreviewState((current) => ({
      text: typeof next === "function" ? next(current.text) : next,
      context: "",
    }));
  }, []);

  const resetPreviewContext = useCallback(() => {
    setPreviewState((current) => ({ text: current.text, context: "" }));
  }, []);

  const selectPage = useCallback((id: string) => {
    setPageId(id);
    setPreviewPageId(id);
    setSelection({ row: 0, key: 0 });
    setShift(false);
  }, []);

  const editLayout = useCallback(
    (change: (pages: LayoutPage[], page: LayoutPage) => void) => {
      recordSnapshot();
      setStatus(undefined);
      setDraft((current) => {
        if (!current) return current;
        const layout = structuredClone(current.layout);
        const pages = layout.layout.pages;
        change(pages, pages.find((item) => item.id === pageId) ?? pages[0]);
        return { ...current, layout };
      });
    },
    [pageId, recordSnapshot]
  );

  const updateDraft = useCallback(
    (updater: (current: Draft) => Draft) => {
      recordSnapshot();
      setStatus(undefined);
      setDraft((current) => (current ? updater(current) : current));
    },
    [recordSnapshot]
  );

  const chooseScheme = useCallback(
    (choice: SchemeChoice) => {
      if (choice === schemeChoice) return;
      recordSnapshot();
      if (!choice && scheme && templates) {
        setDraft((current) =>
          current
            ? {
                ...current,
                method: {
                  ...current.method,
                  language: templates.method.language,
                  script: templates.method.script,
                  input_method: {
                    ...current.method.input_method,
                    short_label: templates.method.input_method.short_label,
                  },
                },
              }
            : current
        );
      }
      setSchemeChoice(choice);
      setScheme(undefined);
      setSchemeError("");
      setRules("");
      setStatus(undefined);
    },
    [schemeChoice, scheme, templates, recordSnapshot]
  );

  const setRulesWithHistory = useCallback(
    (text: string) => {
      recordSnapshot();
      setRules(text);
      setStatus(undefined);
    },
    [recordSnapshot]
  );

  const setWordsWithHistory = useCallback(
    (text: string) => {
      recordSnapshot();
      setWords(text);
      setStatus(undefined);
    },
    [recordSnapshot]
  );

  const addTheme = useCallback(
    (appearance: Appearance) => {
      recordSnapshot();
      const base = appearance === "dark" ? templates?.darkTheme : templates?.lightTheme;
      const next = createThemeDraft(
        appearance,
        appearance === "dark" ? `Dark theme ${themes.length + 1}` : `Light theme ${themes.length + 1}`,
        base
      );
      setThemes((prev) => [...prev, next]);
      setSelectedThemeIndex(themes.length);
      setExportOptionsState((prev) => ({ ...prev, includeThemes: true }));
      setStatus(undefined);
    },
    [recordSnapshot, templates, themes.length]
  );

  const duplicateTheme = useCallback(
    (index: number) => {
      const source = themes[index];
      if (!source) return;
      recordSnapshot();
      const appearance = source.manifest.theme?.appearance ?? "light";
      const copy = createThemeDraft(appearance, `${source.manifest.name} copy`, structuredClone(source.theme));
      setThemes((prev) => [...prev, copy]);
      setSelectedThemeIndex(themes.length);
      setExportOptionsState((prev) => ({ ...prev, includeThemes: true }));
      setStatus(undefined);
    },
    [themes, recordSnapshot]
  );

  const removeTheme = useCallback(
    (index: number) => {
      if (themes.length <= 1) return;
      recordSnapshot();
      setThemes((prev) => prev.filter((_, i) => i !== index));
      setSelectedThemeIndex((i) => Math.max(0, Math.min(i, themes.length - 2)));
      setStatus(undefined);
    },
    [themes.length, recordSnapshot]
  );

  const updateTheme = useCallback(
    (index: number, updater: (t: ThemeDraft) => ThemeDraft) => {
      recordSnapshot();
      setThemes((prev) => prev.map((t, i) => (i === index ? updater(t) : t)));
      setExportOptionsState((prev) => ({ ...prev, includeThemes: true }));
      setStatus(undefined);
    },
    [recordSnapshot]
  );

  const applyTemplate = useCallback(() => {
    if (!templates || !window.confirm("Replace the current draft with the selected starter?")) return;
    recordSnapshot();
    const method = createMethod(templates.method, { manifest: { id: "" }, layout: templates.layout } as LayoutPack);
    const layout = createLayout(method.id, templates.layout, template === "programming");
    setSchemeChoice("");
    setScheme(undefined);
    setSchemeError("");
    setRules("");
    setWords("");
    setDraft({ layout, method: { ...method, input_method: { ...method.input_method, layout: layout.manifest.id } } });
    selectPage(layout.layout.pages[0].id);
    setPreview("");
    setStatus(undefined);
  }, [templates, template, recordSnapshot, selectPage, setPreview]);

  const openBundle = useCallback(
    async (file: File) => {
      if (draft && !window.confirm("Replace the current draft with these packs?")) return;
      setOpening(true);
      setStatus(undefined);
      try {
        if (file.size > maxBundleBytes) throw new Error("Use a file at most 32 MiB.");
        const bytes = new Uint8Array(await file.arrayBuffer());
        const imported = readEditorDraft(openDraft(bytes));
        recordSnapshot();
        setDraft(imported.draft);
        setScheme(imported.scheme);
        setSchemeChoice(imported.scheme ? "opened" : "");
        setSchemeError("");
        setRules(imported.scheme ? JSON.stringify(imported.scheme.schema, null, 2) : "");
        setWords(imported.words);
        if (imported.themes.length > 0) {
          setThemes(imported.themes);
          setSelectedThemeIndex(0);
          setExportOptionsState((prev) => ({ ...prev, includeThemes: true }));
        }
        selectPage(imported.draft.layout.layout.pages[0].id);
        setPreview("");
        setStatus({ text: `Opened ${file.name}. IDs preserved.` });
      } catch (error) {
        setStatus({ text: `Packs not opened: ${errorMessage(error)}`, error: true });
      } finally {
        setOpening(false);
      }
    },
    [draft, recordSnapshot, selectPage, setPreview]
  );

  const bumpVersion = useCallback(() => {
    if (!draft) return;
    try {
      recordSnapshot();
      const { method } = draft;
      const dictionary = matchingDictionary(draft);
      const version = bumpPatch(method.version);
      setDraft({
        ...draft,
        method: { ...method, version },
        dictionary: dictionary
          ? {
              ...dictionary,
              manifest: { ...dictionary.manifest, version: bumpPatch(dictionary.manifest.version) },
            }
          : draft.dictionary,
      });
      setThemes((prev) =>
        prev.map((t) => ({ ...t, manifest: { ...t.manifest, version: bumpPatch(t.manifest.version) } }))
      );
      setStatus({ text: `Pack version bumped to ${version}. Download the packs to save the update.` });
    } catch (error) {
      setStatus({ text: errorMessage(error), error: true });
    }
  }, [draft, recordSnapshot]);

  const pressPreviewKey = useCallback(
    (key: Key, output: string) => {
      const direct =
        draft?.layout.layout.input === "direct" && Boolean(draft.layout.layout.composition?.transforms?.length);
      if (direct && (!key.action || key.action === "delete")) {
        const store = activePreview?.store;
        if (!store || !draft) {
          setStatus({ text: "The direct-layout preview is not ready.", error: true });
          return;
        }
        try {
          const context = previewState.store === store ? previewState.context : "";
          const edit = JSON.parse(
            store.directEdit(draft.layout.manifest.id, preview, context, output, key.action === "delete")
          ) as { delete_utf16: number; text: string; context: string };
          if (edit.delete_utf16 < 0 || edit.delete_utf16 > preview.length) {
            throw new Error("Invalid direct-layout suffix edit.");
          }
          setPreviewState({
            text: preview.slice(0, preview.length - edit.delete_utf16) + edit.text,
            context: edit.context,
            store,
          });
          setShift(false);
        } catch (error) {
          resetPreviewContext();
          setStatus({ text: errorMessage(error), error: true });
        }
        return;
      }
      switch (key.action) {
        case "shift":
          setShift((active) => !active);
          return;
        case "page":
          if (key.target) setPreviewPageId(key.target);
          setShift(false);
          return;
        case "delete":
          setPreview((text) => Array.from(text).slice(0, -1).join(""));
          return;
        case "enter":
          output = "\n";
          break;
        case "space":
          output = " ";
          break;
        case "symbols":
        case "next_input_method":
          return;
      }
      setPreview((text) => text + output);
      setShift(false);
    },
    [draft, activePreview, previewState, preview, resetPreviewContext, setPreview]
  );

  const exportBundle = useCallback(() => {
    if (!draft || engine !== "ready" || (schemeChoice && !scheme && exportOptions.includeScheme)) return;
    try {
      let bytes: Uint8Array;
      if (exportOptions.includeLayout) {
        const payload = makeDraft(draft, scheme, rules, words, themes, {
          scheme: exportOptions.includeScheme,
          dictionary: exportOptions.includeDictionary,
          themes: exportOptions.includeThemes,
        });
        bytes = buildDraft(JSON.stringify(payload));
      } else if (exportOptions.includeThemes && themes.length > 0) {
        bytes = buildThemes(JSON.stringify(themes));
      } else {
        throw new Error("Select at least Layout & input method or Themes to export.");
      }
      if (bytes.length > maxBundleBytes) throw new Error("The packs exceed 32 MiB.");
      downloadZip(bytes, exportOptions.fileName);
      setStatus({ text: "Packs validated and downloaded." });
    } catch (error) {
      setStatus({ text: `Packs not downloaded: ${errorMessage(error)}`, error: true });
    }
  }, [draft, engine, schemeChoice, scheme, rules, words, themes, exportOptions]);

  const setExportOptions = useCallback((updater: (prev: ExportOptions) => ExportOptions) => {
    setExportOptionsState(updater);
  }, []);

  const value: StudioContextValue = {
    templates,
    draft,
    loadError,
    engine,
    status,
    setStatus,
    opening,
    template,
    setTemplate,
    pageId,
    selectPage,
    selection,
    setSelection,
    previewPageId,
    setPreviewPageId,
    preview,
    setPreview,
    resetPreviewContext,
    shift,
    setShift,
    pressPreviewKey,
    converted,
    previewCandidates,
    conversionError,
    hasLanguagePreview: Boolean(languagePreview),
    schemeChoice,
    chooseScheme,
    schemeOptions,
    scheme,
    rules,
    setRules: setRulesWithHistory,
    words,
    setWords: setWordsWithHistory,
    schemeError,
    themes,
    selectedThemeIndex,
    setSelectedThemeIndex,
    addTheme,
    duplicateTheme,
    removeTheme,
    updateTheme,
    exportOptions,
    setExportOptions,
    editLayout,
    updateDraft,
    applyTemplate,
    openBundle,
    bumpVersion,
    exportBundle,
    canUndo: past.length > 0,
    canRedo: future.length > 0,
    undo,
    redo,
    historyCount: past.length,
  };

  return <StudioContext.Provider value={value}>{children}</StudioContext.Provider>;
}

export function useStudio() {
  const ctx = useContext(StudioContext);
  if (!ctx) throw new Error("useStudio must be used inside StudioProvider");
  return ctx;
}
