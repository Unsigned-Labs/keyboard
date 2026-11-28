"use client";

import { useEffect, useMemo, useState } from "react";
import init, { buildBundle, PackStore, validateBundle } from "@unsigned/transliterator-wasm";
import { LayoutEditor, PreviewKeys, type Selection } from "./LayoutEditor";
import { LanguageEditor, type SchemeChoice } from "./LanguageEditor";
import { Button, Field, field, panel, secondary } from "./editor-ui";
import { bumpPatch, createLayout, createMethod, errorMessage, fetchPack, makeResources, matchingDictionary, maxBundleBytes, readEditorBundle, type Draft, type Key, type LayoutPage, type LayoutPack, type MethodPack, type SchemePack } from "./model";

type Templates = { layout: LayoutPack; method: MethodPack };

let wasmReady: Promise<unknown> | undefined;
function initializeEngine() {
  wasmReady ??= init({ module_or_path: "/transliterator_wasm_bg.wasm" }).catch((error) => {
    wasmReady = undefined;
    throw error;
  });
  return wasmReady;
}

function downloadBundle(json: string) {
  const url = URL.createObjectURL(new Blob([json + "\n"], { type: "application/json" }));
  const anchor = document.createElement("a");
  anchor.download = "keyboard-pack.bundle.json";
  anchor.href = url;
  document.body.appendChild(anchor);
  anchor.click();
  anchor.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

export default function PackEditor() {
  const [templates, setTemplates] = useState<Templates>();
  const [draft, setDraft] = useState<Draft>();
  const [loadError, setLoadError] = useState("");
  const [engine, setEngine] = useState<"loading" | "ready" | "error">("loading");
  const [pageId, setPageId] = useState("main");
  const [selection, setSelection] = useState<Selection>({ row: 0, key: 0 });
  const [previewPageId, setPreviewPageId] = useState("main");
  const [preview, setPreview] = useState("");
  const [shift, setShift] = useState(false);
  const [status, setStatus] = useState<{ text: string; error?: boolean }>();
  const [opening, setOpening] = useState(false);
  const [template, setTemplate] = useState("qwerty");
  const [schemeChoice, setSchemeChoice] = useState<SchemeChoice>("");
  const [scheme, setScheme] = useState<SchemePack>();
  const [rules, setRules] = useState("");
  const [words, setWords] = useState("");
  const [schemeError, setSchemeError] = useState("");
  const [languageEditorRevision, setLanguageEditorRevision] = useState(0);
  const [previewStore, setPreviewStore] = useState<{ key: object; store?: PackStore; error?: string }>();

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    void Promise.all([
      fetchPack<LayoutPack>("in.unsigned.layout.qwerty", signal),
      fetchPack<MethodPack>("in.unsigned.input.en", signal),
    ]).then(([layout, method]) => {
      if (signal.aborted) return;
      const first = createLayout(layout, false);
      setTemplates({ layout, method });
      const starter = { layout: first, method: createMethod(method, first) };
      setDraft((current) => current ?? starter);
    }).catch((error) => { if (!signal.aborted) setLoadError(errorMessage(error)); });
    void initializeEngine().then(() => {
      if (!signal.aborted) setEngine("ready");
    }).catch(() => {
      if (!signal.aborted) setEngine("error");
    });
    return () => controller.abort();
  }, []);

  useEffect(() => {
    if (!schemeChoice || schemeChoice === "opened") return;
    const controller = new AbortController();
    const { signal } = controller;
    void fetchPack<SchemePack>(`in.unsigned.transliteration.${schemeChoice}`, signal).then((pack) => {
      if (signal.aborted) return;
      setRules(JSON.stringify(pack.schema, null, 2));
      setScheme(pack);
      setDraft((current) => current && {
        ...current,
        method: {
          ...current.method,
          language: pack.language,
          input_method: { ...current.method.input_method, short_label: Array.from(pack.language.native_name)[0] },
        },
      });
    }).catch((error) => { if (!signal.aborted) setSchemeError(errorMessage(error)); });
    return () => controller.abort();
  }, [schemeChoice]);

  const languagePreview = useMemo(() => {
    if (!draft || (!scheme && !words.trim())) return;
    try {
      // Layout edits are previewed separately; invalid keys should not hide the rules preview.
      return { resources: makeResources(draft, scheme, rules, words).slice(1) };
    } catch (error) {
      return { error: errorMessage(error) };
    }
  }, [draft, scheme, rules, words]);

  useEffect(() => {
    if (engine !== "ready" || !languagePreview?.resources) return;
    const store = new PackStore();
    try {
      for (const resource of languagePreview.resources) store.loadPack(JSON.stringify(resource));
      setPreviewStore({ key: languagePreview, store });
      return () => store.free();
    } catch (error) {
      store.free();
      setPreviewStore({ key: languagePreview, error: errorMessage(error) });
    }
  }, [engine, languagePreview]);

  const activePreview = previewStore?.key === languagePreview ? previewStore : undefined;
  const converted = draft && activePreview?.store?.convert(draft.method.resource.id, preview);
  const conversionError = languagePreview?.error ?? activePreview?.error;

  function chooseScheme(choice: SchemeChoice) {
    if (choice === schemeChoice) return;
    if (!choice && scheme && templates) {
      setDraft((current) => current && {
        ...current,
        method: {
          ...current.method,
          language: templates.method.language,
          input_method: { ...current.method.input_method, short_label: templates.method.input_method.short_label },
        },
      });
    }

    setSchemeChoice(choice);
    setScheme(undefined);
    setSchemeError("");
    setRules("");
    setStatus(undefined);
  }

  function selectPage(id: string) {
    setPageId(id);
    setPreviewPageId(id);
    setSelection({ row: 0, key: 0 });
    setShift(false);
  }

  function edit(change: (pages: LayoutPage[], page: LayoutPage) => void) {
    setStatus(undefined);
    setDraft((current) => {
      if (!current) return current;
      const layout = structuredClone(current.layout);
      const pages = layout.layout.pages;
      change(pages, pages.find((item) => item.id === pageId) ?? pages[0]);
      return { ...current, layout };
    });
  }

  function applyTemplate() {
    if (!templates || !window.confirm("Replace the current draft with the selected starter?")) return;
    const layout = createLayout(templates.layout, template === "programming");
    chooseScheme("");
    setDraft({ layout, method: createMethod(templates.method, layout) });
    setWords("");
    setLanguageEditorRevision((revision) => revision + 1);
    selectPage(layout.layout.pages[0].id);
    setPreview("");
    setStatus(undefined);
  }

  async function openBundle(file: File) {
    if (draft && !window.confirm("Replace the current draft with this bundle?")) return;
    setOpening(true);
    setStatus(undefined);
    try {
      if (file.size > maxBundleBytes) throw new Error("Use a bundle at most 32 MiB.");
      const bytes = new Uint8Array(await file.arrayBuffer());
      validateBundle(bytes);
      const imported = readEditorBundle(new TextDecoder("utf-8", { fatal: true }).decode(bytes));
      setDraft(imported.draft);
      setScheme(imported.scheme);
      setSchemeChoice(imported.scheme ? "opened" : "");
      setSchemeError("");
      setRules(imported.scheme ? JSON.stringify(imported.scheme.schema, null, 2) : "");
      setWords(imported.words);
      setLanguageEditorRevision((revision) => revision + 1);
      selectPage(imported.draft.layout.layout.pages[0].id);
      setPreview("");
      setStatus({ text: `Opened ${file.name}. IDs preserved.` });
    } catch (error) {
      setStatus({ text: `Bundle not opened: ${errorMessage(error)}`, error: true });
    } finally {
      setOpening(false);
    }
  }

  function bumpVersion() {
    if (!draft) return;
    try {
      const { method } = draft;
      const dictionary = matchingDictionary(draft);
      const version = bumpPatch(method.resource.version);
      setDraft({
        ...draft,
        method: { ...method, resource: { ...method.resource, version } },
        dictionary: dictionary ? { ...dictionary, resource: { ...dictionary.resource, version: bumpPatch(dictionary.resource.version) } } : draft.dictionary,
      });
      setStatus({ text: `Method version bumped to ${version}. Download the bundle to save the update.` });
    } catch (error) {
      setStatus({ text: errorMessage(error), error: true });
    }
  }

  function press(key: Key, output: string) {
    switch (key.action) {
      case "shift": setShift((active) => !active); return;
      case "page": if (key.target) setPreviewPageId(key.target); setShift(false); return;
      case "delete": setPreview((text) => Array.from(text).slice(0, -1).join("")); return;
      case "enter": output = "\n"; break;
      case "space": output = " "; break;
      case "symbols": case "next_input_method": return;
    }
    setPreview((text) => text + output);
    setShift(false);
  }

  function exportDraft() {
    if (!draft || engine !== "ready" || (schemeChoice && !scheme)) return;
    try {
      const resources = makeResources(draft, scheme, rules, words);
      const json = buildBundle(JSON.stringify({ bundle_version: 1, resources }));
      if (new Blob([json, "\n"]).size > maxBundleBytes) throw new Error("Bundle exceeds 32 MiB.");
      downloadBundle(json);
      setStatus({ text: "Bundle validated and downloaded." });
    } catch (error) {
      setStatus({ text: `Bundle not downloaded: ${errorMessage(error)}`, error: true });
    }
  }

  const layout = draft?.layout.layout;
  const page = layout?.pages.find((item) => item.id === pageId) ?? layout?.pages[0];
  const previewPage = layout?.pages.find((item) => item.id === previewPageId) ?? page;

  return <div className="mx-auto max-w-6xl space-y-5 px-4 py-8 sm:px-6 sm:py-10">
    <div className="flex flex-wrap items-end justify-between gap-4 border-b pb-5">
      <div>
        <h1 className="text-3xl font-semibold tracking-tight">Pack editor</h1>
        <p className={`${secondary} mt-1`}>Edit and test a keyboard on this device. Nothing is uploaded.</p>
      </div>
      <div className="flex w-full flex-wrap items-end gap-3 sm:w-auto">
        <Field label="Open bundle"><input className={`${field} max-w-full file:mr-2 file:rounded file:border file:border-current file:bg-transparent file:px-2 file:text-current`} type="file" accept=".json,application/json" disabled={engine !== "ready" || opening} onChange={(event) => {
          const file = event.target.files?.[0];
          event.target.value = "";
          if (file) void openBundle(file);
        }} /></Field>
        <Button disabled={!draft || engine !== "ready" || opening || Boolean(schemeChoice && !scheme)} onClick={exportDraft}>Download bundle</Button>
        {engine === "loading" && <p className={`${secondary} mt-1`}>Loading validator…</p>}
      </div>
    </div>
    {loadError && <p role="alert">{loadError} Reload the page to retry.</p>}
    {engine === "error" && <p role="alert">The validator could not load. You can still edit your draft; reload to retry export.</p>}
    {status && <p className="break-words rounded-md border p-3 text-sm" role={status.error ? "alert" : "status"}>{status.text}</p>}
    {!draft && !loadError && <p role="status">Loading QWERTY starter…</p>}
    {draft && layout && page && previewPage && <>
      <section className={`${panel} grid items-end gap-3 sm:grid-cols-2 lg:grid-cols-[1fr_1fr_1fr_auto]`} aria-label="Pack settings">
        <Field label="Method name"><input className={field} value={draft.method.input_method.name} onChange={(event) => {
          const name = event.target.value;
          setStatus(undefined);
          setDraft({ ...draft, method: { ...draft.method, input_method: { ...draft.method.input_method, name } } });
        }} /></Field>
        <Field label="Layout name"><input className={field} value={layout.name} onChange={(event) => {
          const name = event.target.value;
          setStatus(undefined);
          setDraft({ ...draft, layout: { ...draft.layout, layout: { ...layout, name } } });
        }} /></Field>
        <Field label="Starter"><select className={field} value={template} onChange={(event) => setTemplate(event.target.value)}><option value="qwerty">QWERTY</option><option value="programming">Programming QWERTY</option></select></Field>
        <Button className="min-h-11" variant="outline" disabled={!templates || opening} onClick={applyTemplate}>Replace draft</Button>
        <div className="flex flex-wrap items-center gap-3 sm:col-span-2 lg:col-span-4">
          <Button variant="outline" disabled={opening} onClick={bumpVersion}>Bump version</Button>
          <p className={secondary}>Method version {draft.method.resource.version}{words.trim() && ` · Dictionary version ${matchingDictionary(draft)?.resource.version ?? draft.method.resource.version}`}. Bump the version before downloading an update to an installed pack.</p>
        </div>
      </section>
      <div className="grid items-start gap-5 lg:grid-cols-[minmax(0,1.4fr)_minmax(0,1fr)]">
        <LayoutEditor pages={layout.pages} page={page} selection={selection} setSelection={setSelection} setPage={selectPage} edit={edit} replaceKey={(key) => edit((_, item) => { item.rows[selection.row].keys[selection.key] = key; })} />
        <section className={`${panel} lg:col-span-2`} aria-labelledby="preview-heading">
          <div className="mb-3 flex flex-wrap items-baseline justify-between gap-2">
            <h2 id="preview-heading" className="text-lg font-semibold">Typing preview</h2>
            <span className={`${secondary} font-mono`}>{previewPage.id}</span>
          </div>
          <div className="grid gap-4 lg:grid-cols-[minmax(0,1.4fr)_minmax(0,1fr)] lg:gap-8">
            <div className="min-w-0 space-y-3 lg:col-start-2 lg:row-start-1">
              <Field label="Preview input"><textarea className={`${field} min-h-20 font-mono`} value={preview} onChange={(event) => setPreview(event.target.value)} placeholder="Type here or use the preview keys" /></Field>
              {languagePreview && <div aria-label="Preview output" role="region" className="rounded-md border p-3">
                <p className={secondary}>Converted output</p>
                {conversionError ? <p role="alert" className="break-words text-sm">{conversionError}</p> :
                  <p className="min-h-6 whitespace-pre-wrap break-words" aria-live="polite"><span>{converted}</span></p>}
              </div>}
              <Button variant="outline" onClick={() => setPreview("")}>Clear preview</Button>
            </div>
            <div className="min-w-0 space-y-3 lg:col-start-1 lg:row-start-1">
              <PreviewKeys page={previewPage} layout={layout} shift={shift} press={press} />
              <p className={secondary}>System symbols and input switching are app-only.</p>
            </div>
          </div>
        </section>
      </div>
      <LanguageEditor key={languageEditorRevision} choice={schemeChoice} choose={chooseScheme} scheme={scheme} languageName={draft.method.language.name} rules={rules} words={words}
        setRules={(text) => { setRules(text); setStatus(undefined); }} setWords={(text) => { setWords(text); setStatus(undefined); }}
        loading={Boolean(schemeChoice && !scheme && !schemeError)} error={schemeError} />
    </>}
    <p className={secondary}>Drafts are kept in this tab until you reload or leave. Download a bundle to keep your work, then open it here to continue editing.</p>
  </div>;
}
