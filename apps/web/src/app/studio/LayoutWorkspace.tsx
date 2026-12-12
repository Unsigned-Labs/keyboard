"use client";

import { useEffect, useMemo, useRef, useState } from "react";
import { Button, Field, field, panel, secondary } from "./editor-ui";
import {
  actionLabels,
  errorMessage,
  findRuleOverlaps,
  keyActions,
  keyLabel,
  type Key,
  type KeyAction,
} from "./model";
import { parseEditorJson } from "./strict-json";
import { schemeOptions, useStudio, type SchemeChoice } from "./StudioContext";
import { StudioShell } from "./StudioShell";

const WIDTH_PRESETS = [1, 1.5, 2, 5];

function parseLongPress(text: string): string[] {
  return text
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);
}

function formatLongPress(list?: string[]): string {
  return (list ?? []).join(", ");
}

type RuleRow = { section: "consonants" | "vowels" | "vowel_marks"; output: string; typed: string };

function extractQuickRules(rulesText: string): RuleRow[] {
  if (!rulesText.trim()) return [];
  try {
    const parsed = parseEditorJson<Record<string, unknown>>(rulesText);
    const out: RuleRow[] = [];
    for (const section of ["consonants", "vowels", "vowel_marks"] as const) {
      const table = parsed[section];
      if (!table || typeof table !== "object" || Array.isArray(table)) continue;
      for (const [output, inputs] of Object.entries(table as Record<string, unknown>)) {
        if (Array.isArray(inputs)) {
          out.push({ section, output, typed: inputs.filter((x): x is string => typeof x === "string").join(", ") });
        }
      }
    }
    return out;
  } catch {
    return [];
  }
}

export function LayoutWorkspace() {
  const {
    templates,
    draft,
    opening,
    template,
    setTemplate,
    applyTemplate,
    pageId,
    selectPage,
    selection,
    setSelection,
    previewPageId,
    preview,
    setPreview,
    resetPreviewContext,
    shift,
    pressPreviewKey,
    converted,
    previewCandidates,
    conversionError,
    hasLanguagePreview,
    schemeChoice,
    chooseScheme,
    scheme,
    rules,
    setRules,
    words,
    setWords,
    schemeError,
    editLayout,
    updateDraft,
  } = useStudio();

  const [zoom, setZoom] = useState(100);
  const [inspectorTab, setInspectorTab] = useState<"key" | "rules">("key");
  const [newRuleSection, setNewRuleSection] = useState<"consonants" | "vowels" | "vowel_marks">("consonants");
  const [newRuleTyped, setNewRuleTyped] = useState("");
  const [newRuleOutput, setNewRuleOutput] = useState("");
  const [importStatus, setImportStatus] = useState<{ text: string; error?: boolean }>();
  const importRev = useRef(0);
  useEffect(() => () => { importRev.current += 1; }, []);

  const layout = draft?.layout.layout;
  const pages = layout?.pages ?? [];
  const page = pages.find((item) => item.id === pageId) ?? pages[0];
  const previewPage = pages.find((item) => item.id === previewPageId) ?? page;

  const rowIndex = page ? Math.min(selection.row, Math.max(0, page.rows.length - 1)) : 0;
  const row = page?.rows[rowIndex];
  const keyIndex = row ? Math.min(selection.key, Math.max(0, row.keys.length - 1)) : 0;
  const key = row?.keys[keyIndex];

  const ruleOverlaps = useMemo(() => findRuleOverlaps(rules), [rules]);
  const quickRules = useMemo(() => extractQuickRules(rules), [rules]);

  function replaceKey(next: Key) {
    editLayout((_, item) => {
      item.rows[rowIndex].keys[keyIndex] = next;
    });
  }

  function updateKey(patch: Partial<Key>) {
    if (!key) return;
    const next: Key = { ...key, ...patch };
    if (!next.label) delete next.label;
    if (next.output === "" || next.output === null) delete next.output;
    if (!next.action) delete next.action;
    if (!next.target) delete next.target;
    if (!next.shift?.label && !next.shift?.output) delete next.shift;
    if (!next.long_press?.length) delete next.long_press;
    if (!next.width || next.width === 1) delete next.width;
    replaceKey(next);
  }

  function changeAction(value: string) {
    if (!key) return;
    const action = (value || undefined) as KeyAction | undefined;
    const next: Key = { ...key, action };
    if (action) delete next.output;
    else next.output = next.output ?? next.label ?? "?";
    if (action === "page") next.target = pages.find((item) => item.id !== page?.id)?.id ?? pages[0]?.id;
    else delete next.target;
    if (!action) delete next.action;
    replaceKey(next);
  }

  function moveRow(delta: number) {
    if (!page) return;
    const target = rowIndex + delta;
    if (target < 0 || target >= page.rows.length) return;
    editLayout((_, item) => {
      const [moved] = item.rows.splice(rowIndex, 1);
      item.rows.splice(target, 0, moved);
    });
    setSelection({ row: target, key: keyIndex });
  }

  function addPage() {
    let n = pages.length + 1;
    while (pages.some((item) => item.id === `page-${n}`)) n += 1;
    const id = `page-${n}`;
    editLayout((all) => {
      all.push({
        id,
        rows: [
          { keys: [{ output: "?" }] },
          { keys: [{ label: "ABC", action: "page", target: all[0].id, width: 2 }, { action: "space", width: 4 }] },
        ],
      });
    });
    selectPage(id);
  }

  function removePage() {
    if (!page || pages.length <= 1) return;
    const fallback = pages.find((item) => item.id !== page.id)!.id;
    editLayout((all) => {
      all.splice(all.findIndex((item) => item.id === page.id), 1);
    });
    selectPage(fallback);
  }

  function addQuickRule() {
    const typedList = newRuleTyped
      .split(",")
      .map((s) => s.trim())
      .filter(Boolean);
    const out = newRuleOutput.trim();
    if (!typedList.length || !out || !rules.trim()) return;
    try {
      const parsed = parseEditorJson<Record<string, Record<string, string[]>>>(rules);
      const table = (parsed[newRuleSection] ??= {});
      const existing = Array.isArray(table[out]) ? table[out] : [];
      table[out] = Array.from(new Set([...existing, ...typedList]));
      setRules(JSON.stringify(parsed, null, 2));
      setNewRuleTyped("");
      setNewRuleOutput("");
    } catch {
      // Raw JSON has an error; keep user's text intact so they see the error banner.
    }
  }

  async function importWords(file: File) {
    const req = ++importRev.current;
    try {
      if (file.size > 1024 * 1024) throw new Error("Use a word list under 1 MiB.");
      const text = new TextDecoder("utf-8", { fatal: true }).decode(await file.arrayBuffer());
      if (req !== importRev.current) return;
      setWords(text);
      setImportStatus({ text: `Loaded ${file.name}.` });
    } catch (error) {
      if (req !== importRev.current) return;
      setImportStatus({ error: true, text: `Word list not imported: ${errorMessage(error)}` });
    }
  }

  const languageName = draft?.method.language
    ? new Intl.DisplayNames(["en"], { type: "language" }).of(draft.method.language) ?? draft.method.language
    : "the language";

  const leftSlot = draft && layout && page && (
    <div className="space-y-4">
      <div className="space-y-2.5">
        <p className="text-[11px] font-semibold uppercase tracking-wider text-muted-foreground">Pack details</p>
        <Field label="Method name">
          <input
            className={field}
            value={draft.method.input_method.name}
            onChange={(event) => {
              const name = event.target.value;
              updateDraft((cur) => ({
                ...cur,
                method: { ...cur.method, name, input_method: { ...cur.method.input_method, name } },
              }));
            }}
          />
        </Field>
        <Field label="Layout name">
          <input
            className={field}
            value={layout.name}
            onChange={(event) => {
              const name = event.target.value;
              updateDraft((cur) => ({
                ...cur,
                layout: { ...cur.layout, layout: { ...cur.layout.layout, name } },
              }));
            }}
          />
        </Field>
      </div>

      <div className="space-y-2 border-t pt-3">
        <div className="flex items-center justify-between">
          <p className="text-[11px] font-semibold uppercase tracking-wider text-muted-foreground">Layers / Pages</p>
          <Button variant="outline" size="sm" onClick={addPage}>Add page</Button>
        </div>
        <div className="flex flex-col gap-1">
          {pages.map((item) => {
            const active = item.id === page.id;
            return (
              <button
                key={item.id}
                type="button"
                aria-pressed={active}
                onClick={() => selectPage(item.id)}
                className={`flex min-h-9 items-center justify-between rounded-sm border px-2.5 text-left text-xs font-medium ${
                  active ? "border-foreground bg-foreground text-background" : "border-border hover:bg-muted"
                }`}
              >
                <span className="site-mono">{item.id}</span>
                <span className={active ? "text-background/80" : "text-muted-foreground"}>
                  {item.rows.length}r
                </span>
              </button>
            );
          })}
        </div>
        {pages.length > 1 && (
          <Button variant="outline" size="sm" className="w-full" onClick={removePage}>
            Remove page
          </Button>
        )}
      </div>

      <div className="space-y-2 border-t pt-3">
        <p className="text-[11px] font-semibold uppercase tracking-wider text-muted-foreground">Starter</p>
        <Field label="Starter">
          <select className={field} value={template} onChange={(event) => setTemplate(event.target.value)}>
            <option value="qwerty">QWERTY</option>
            <option value="programming">Programming QWERTY</option>
          </select>
        </Field>
        <Button variant="outline" size="sm" className="w-full" disabled={!templates || opening} onClick={applyTemplate}>
          Replace draft
        </Button>
      </div>
    </div>
  );

  const center = draft && layout && page && previewPage && (
    <>
      {/* Keyboard Canvas */}
      <section className={panel} aria-labelledby="canvas-heading">
        <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 id="canvas-heading" className="text-base font-semibold">Keyboard canvas</h2>
            <p className={secondary}>
              Page <span className="site-mono">{page.id}</span> · Select any key to edit it in the inspector.
            </p>
          </div>
          <div className="flex flex-wrap items-center gap-1.5" role="group" aria-label="Canvas zoom">
            {[85, 100, 115].map((z) => (
              <Button
                key={z}
                size="sm"
                variant={zoom === z ? "default" : "outline"}
                aria-pressed={zoom === z}
                onClick={() => setZoom(z)}
              >
                {z}%
              </Button>
            ))}
          </div>
        </div>

        {/* Canvas Editing Actions */}
        <div className="mb-3 flex flex-wrap gap-1.5 border-y py-2">
          <Button
            size="sm"
            variant="outline"
            onClick={() => {
              if (!row) return;
              editLayout((_, item) => {
                item.rows[rowIndex].keys.splice(keyIndex + 1, 0, { output: "?" });
              });
              setSelection({ row: rowIndex, key: keyIndex + 1 });
            }}
          >
            Add key
          </Button>
          <Button
            size="sm"
            variant="outline"
            disabled={!key}
            onClick={() => {
              if (!key) return;
              editLayout((_, item) => {
                item.rows[rowIndex].keys.splice(keyIndex + 1, 0, structuredClone(key));
              });
              setSelection({ row: rowIndex, key: keyIndex + 1 });
            }}
          >
            Duplicate key
          </Button>
          <Button
            size="sm"
            variant="outline"
            disabled={!row || row.keys.length <= 1}
            onClick={() => {
              if (!row || row.keys.length <= 1) return;
              editLayout((_, item) => {
                item.rows[rowIndex].keys.splice(keyIndex, 1);
              });
              setSelection({ row: rowIndex, key: Math.max(0, keyIndex - 1) });
            }}
          >
            Remove key
          </Button>
          <span className="mx-1 hidden border-l sm:inline-block" aria-hidden="true" />
          <Button
            size="sm"
            variant="outline"
            onClick={() => {
              editLayout((_, item) => {
                item.rows.push({ keys: [{ output: "?" }] });
              });
              setSelection({ row: page.rows.length, key: 0 });
            }}
          >
            Add row
          </Button>
          <Button
            size="sm"
            variant="outline"
            disabled={!row}
            onClick={() => {
              if (!row) return;
              editLayout((_, item) => {
                item.rows.splice(rowIndex + 1, 0, structuredClone(row));
              });
              setSelection({ row: rowIndex + 1, key: 0 });
            }}
          >
            Duplicate row
          </Button>
          <Button size="sm" variant="outline" disabled={rowIndex === 0} onClick={() => moveRow(-1)}>
            Move row up
          </Button>
          <Button size="sm" variant="outline" disabled={rowIndex >= page.rows.length - 1} onClick={() => moveRow(1)}>
            Move row down
          </Button>
          <Button
            size="sm"
            variant="outline"
            disabled={page.rows.length <= 1}
            onClick={() => {
              editLayout((_, item) => {
                item.rows.splice(rowIndex, 1);
              });
              setSelection({ row: Math.max(0, rowIndex - 1), key: 0 });
            }}
          >
            Remove row
          </Button>
        </div>

        {/* Interactive Monochrome Keyboard Grid */}
        <div className="overflow-x-auto rounded-sm border bg-muted/50 p-2.5">
          <div
            className="mx-auto space-y-1.5"
            style={{ width: zoom === 100 ? "100%" : `${zoom}%`, minWidth: "280px" }}
          >
            {page.rows.map((item, r) => (
              <div key={r} className="flex gap-1">
                {item.keys.map((cell, k) => {
                  const selected = r === rowIndex && k === keyIndex;
                  const label = keyLabel(cell);
                  const hint = cell.shift?.label || cell.shift?.output || cell.long_press?.[0];
                  return (
                    <button
                      key={k}
                      type="button"
                      aria-label={`Edit row ${r + 1} key ${k + 1}: ${label}`}
                      aria-pressed={selected}
                      style={{ flexGrow: cell.width ?? 1, flexBasis: 0 }}
                      onClick={() => {
                        setSelection({ row: r, key: k });
                        setInspectorTab("key");
                      }}
                      className={`relative flex min-h-11 min-w-0 flex-col items-center justify-center overflow-hidden rounded-sm border px-1 text-center text-sm transition-colors ${
                        selected
                          ? "border-2 border-foreground bg-foreground text-background font-semibold"
                          : cell.action
                            ? "border-foreground/30 bg-muted hover:border-foreground"
                            : "border-foreground/30 bg-background hover:border-foreground"
                      }`}
                    >
                      {hint && (
                        <span
                          className={`absolute right-1 top-0.5 text-[10px] leading-none ${
                            selected ? "text-background/70" : "text-muted-foreground"
                          }`}
                        >
                          {hint}
                        </span>
                      )}
                      <span className="native-text truncate">{label}</span>
                      {cell.width && cell.width !== 1 && (
                        <span
                          className={`site-mono text-[9px] leading-none ${
                            selected ? "text-background/70" : "text-muted-foreground"
                          }`}
                        >
                          {cell.width}u
                        </span>
                      )}
                    </button>
                  );
                })}
              </div>
            ))}
          </div>
        </div>
      </section>

      {/* Live WASM Test Strip & Interactive Preview Keys */}
      <section className={panel} aria-labelledby="preview-heading">
        <div className="mb-3 flex flex-wrap items-baseline justify-between gap-2">
          <div>
            <h2 id="preview-heading" className="text-base font-semibold">Live test</h2>
            <p className={secondary}>Type or tap preview keys to verify layout and Rust transliteration live.</p>
          </div>
          <span className="site-mono text-xs text-muted-foreground">{previewPage.id}</span>
        </div>

        <div className="grid gap-3 md:grid-cols-2">
          <div className="space-y-2">
            <Field label="Preview input">
              <textarea
                className={`${field} min-h-20 site-mono`}
                value={preview}
                onChange={(event) => setPreview(event.target.value)}
                onFocus={resetPreviewContext}
                onClick={resetPreviewContext}
                onKeyUp={resetPreviewContext}
                placeholder="Type here or tap preview keys below"
              />
            </Field>
            <Button variant="outline" size="sm" onClick={() => setPreview("")}>
              Clear preview
            </Button>
          </div>

          <div aria-label="Preview output" role="region" className="flex flex-col justify-between rounded-sm border p-3">
            <div>
              <p className={secondary}>Converted output</p>
              {conversionError ? (
                <p role="alert" className="mt-1 break-words text-xs font-medium">{conversionError}</p>
              ) : (
                <p className="native-text mt-1 min-h-8 whitespace-pre-wrap break-words text-lg" aria-live="polite">
                  <span>{hasLanguagePreview ? converted : preview}</span>
                </p>
              )}
            </div>
            {previewCandidates.length > 0 && (
              <div className="mt-2 flex flex-wrap gap-1 border-t pt-2">
                {previewCandidates.map((c) => (
                  <span key={c.text} className="native-text rounded-sm border bg-muted px-2 py-0.5 text-xs">
                    {c.text}
                  </span>
                ))}
              </div>
            )}
          </div>
        </div>

        {/* Clickable Preview Keyboard */}
        <div className="mt-3 space-y-1.5 border-t pt-3">
          {previewPage.rows.map((item, r) => (
            <div key={r} className="flex gap-1">
              {item.keys.map((cell, k) => {
                const text = shift ? cell.shift?.output ?? cell.output?.toUpperCase() ?? "" : cell.output ?? "";
                const label = shift ? cell.shift?.label ?? cell.shift?.output ?? cell.label?.toUpperCase() ?? text : keyLabel(cell);
                const disabled = cell.action === "symbols" || cell.action === "next_input_method";
                return (
                  <button
                    key={k}
                    type="button"
                    disabled={disabled}
                    aria-label={`Type ${label}`}
                    style={{ flexGrow: cell.width ?? 1, flexBasis: 0 }}
                    onClick={() => pressPreviewKey(cell, text)}
                    className="native-text min-h-9 min-w-0 truncate rounded-sm border border-foreground/30 bg-background px-1 text-xs hover:border-foreground hover:bg-muted disabled:opacity-40"
                  >
                    {label}
                  </button>
                );
              })}
            </div>
          ))}
          <p className={secondary}>System symbols and input switching are app-only.</p>
        </div>
      </section>
    </>
  );

  const right = draft && layout && page && (
    <div className="space-y-4">
      <div className="grid grid-cols-2 gap-1 rounded-sm border p-1" role="tablist" aria-label="Inspector tabs">
        <button
          type="button"
          role="tab"
          aria-selected={inspectorTab === "key"}
          onClick={() => setInspectorTab("key")}
          className={`min-h-8 rounded-sm text-xs font-semibold ${
            inspectorTab === "key" ? "bg-foreground text-background" : "hover:bg-muted"
          }`}
        >
          Key inspector
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={inspectorTab === "rules"}
          onClick={() => setInspectorTab("rules")}
          className={`min-h-8 rounded-sm text-xs font-semibold ${
            inspectorTab === "rules" ? "bg-foreground text-background" : "hover:bg-muted"
          }`}
        >
          Rules & words
        </button>
      </div>

      {inspectorTab === "key" && key && (
        <div className="space-y-3">
          <div className="flex items-baseline justify-between">
            <h2 className="text-sm font-semibold">Selected key</h2>
            <span className="site-mono text-xs text-muted-foreground">
              Row {rowIndex + 1} · Key {keyIndex + 1}
            </span>
          </div>

          <Field label="Key label">
            <input
              className={field}
              value={key.label ?? ""}
              placeholder={key.output ?? (key.action ? actionLabels[key.action] : "")}
              onChange={(event) => updateKey({ label: event.target.value })}
            />
          </Field>

          <Field label="Key action">
            <select className={field} value={key.action ?? ""} onChange={(event) => changeAction(event.target.value)}>
              <option value="">Type text</option>
              {keyActions.map((action) => (
                <option key={action} value={action}>{actionLabels[action]}</option>
              ))}
            </select>
          </Field>

          {!key.action && (
            <Field label="Key output">
              <input
                className={field}
                value={key.output ?? ""}
                onChange={(event) => updateKey({ output: event.target.value })}
              />
            </Field>
          )}

          {key.action === "page" && (
            <Field label="Target page">
              <select
                className={field}
                value={key.target ?? ""}
                onChange={(event) => updateKey({ target: event.target.value })}
              >
                {pages.map((item) => (
                  <option key={item.id} value={item.id}>{item.id}</option>
                ))}
              </select>
            </Field>
          )}

          {!key.action && (
            <div className="grid grid-cols-2 gap-2">
              <Field label="Shift label">
                <input
                  className={field}
                  value={key.shift?.label ?? ""}
                  onChange={(event) =>
                    updateKey({ shift: { label: event.target.value, output: key.shift?.output ?? event.target.value } })
                  }
                />
              </Field>
              <Field label="Shift output">
                <input
                  className={field}
                  value={key.shift?.output ?? ""}
                  onChange={(event) =>
                    updateKey({ shift: { label: key.shift?.label || event.target.value, output: event.target.value } })
                  }
                />
              </Field>
            </div>
          )}

          {/* Width Presets + Custom */}
          <div className="space-y-1.5">
            <p className="text-xs font-medium">Key width</p>
            <div className="flex flex-wrap gap-1">
              {WIDTH_PRESETS.map((preset) => {
                const active = (key.width ?? 1) === preset;
                return (
                  <Button
                    key={preset}
                    size="sm"
                    variant={active ? "default" : "outline"}
                    onClick={() => updateKey({ width: preset })}
                  >
                    {preset}u
                  </Button>
                );
              })}
            </div>
            <Field label="Custom width (units)">
              <input
                className={field}
                type="number"
                min={0.5}
                max={10}
                step={0.25}
                value={key.width ?? 1}
                onChange={(event) => {
                  const val = Number(event.target.value);
                  if (Number.isFinite(val) && val >= 0.5 && val <= 10) updateKey({ width: val });
                }}
              />
            </Field>
          </div>

          {!key.action && (
            <Field label="Long-press alternatives" hint="Comma-separated popup characters (e.g. á, à, â)">
              <input
                className={field}
                value={formatLongPress(key.long_press)}
                onChange={(event) => updateKey({ long_press: parseLongPress(event.target.value) })}
              />
            </Field>
          )}
        </div>
      )}

      {inspectorTab === "rules" && (
        <div className="space-y-3.5">
          <div>
            <h2 className="text-sm font-semibold">Transliteration & word list</h2>
            <p className={secondary}>Configure phonetic rules and optional AOSP dictionary.</p>
          </div>

          <Field label="Transliteration starter" hint="Start from a sample scheme or open any pack ZIP to edit rules for any Indian language.">
            <select
              className={field}
              value={schemeChoice}
              onChange={(event) => {
                const next = event.target.value as SchemeChoice;
                if (
                  (words.trim() || (scheme && rules !== JSON.stringify(scheme.schema, null, 2))) &&
                  !window.confirm("Changing the language replaces the current rules and word list. Continue?")
                ) {
                  return;
                }
                importRev.current += 1;
                setImportStatus(undefined);
                setWords("");
                chooseScheme(next);
              }}
            >
              <option value="">None · no transliteration</option>
              {schemeChoice === "opened" && (
                <option value="opened">Opened rules · {scheme?.manifest.name}</option>
              )}
              {Object.entries(schemeOptions).map(([id, name]) => (
                <option key={id} value={id}>{name}</option>
              ))}
            </select>
          </Field>

          {schemeChoice && !scheme && !schemeError && (
            <p role="status" className={secondary}>Loading rules…</p>
          )}
          {schemeError && <p role="alert" className="text-xs font-medium">{schemeError}</p>}

          {scheme && (
            <>
              {/* Structured typed -> becomes rule builder */}
              <div className="space-y-2 rounded-sm border p-2.5">
                <p className="text-xs font-semibold">Add rule (typed → becomes)</p>
                <div className="grid grid-cols-3 gap-1.5">
                  <select
                    aria-label="Rule category"
                    className={field}
                    value={newRuleSection}
                    onChange={(e) => setNewRuleSection(e.target.value as "consonants" | "vowels" | "vowel_marks")}
                  >
                    <option value="consonants">Consonant</option>
                    <option value="vowels">Vowel</option>
                    <option value="vowel_marks">Vowel mark</option>
                  </select>
                  <input
                    aria-label="Typed input"
                    className={`${field} site-mono`}
                    placeholder="typed"
                    value={newRuleTyped}
                    onChange={(e) => setNewRuleTyped(e.target.value)}
                  />
                  <input
                    aria-label="Becomes output"
                    className={`${field} native-text`}
                    placeholder="output"
                    value={newRuleOutput}
                    onChange={(e) => setNewRuleOutput(e.target.value)}
                  />
                </div>
                <Button size="sm" variant="outline" className="w-full" onClick={addQuickRule}>
                  Add mapping
                </Button>
                {quickRules.length > 0 && (
                  <div className="max-h-28 overflow-y-auto border-t pt-1.5 text-xs">
                    {quickRules.slice(0, 12).map((r, idx) => (
                      <div key={`${r.section}-${r.output}-${idx}`} className="flex items-center justify-between py-0.5">
                        <span className="site-mono truncate text-muted-foreground">{r.typed}</span>
                        <span aria-hidden="true" className="px-1">→</span>
                        <span className="native-text font-medium">{r.output}</span>
                      </div>
                    ))}
                  </div>
                )}
              </div>

              {ruleOverlaps.length > 0 && (
                <div className="rounded-sm border p-2 text-xs">
                  <p className="font-semibold">Rule overlap notices ({ruleOverlaps.length})</p>
                  <ul className="mt-1 list-disc pl-4 text-muted-foreground">
                    {ruleOverlaps.slice(0, 3).map((w) => (
                      <li key={w}>{w}</li>
                    ))}
                  </ul>
                </div>
              )}

              <Field label="Rules JSON" hint="Strict JSON: maps script outputs to lists of Latin inputs.">
                <textarea
                  className={`${field} h-40 site-mono text-xs`}
                  value={rules}
                  onChange={(event) => setRules(event.target.value)}
                  spellCheck={false}
                />
              </Field>
            </>
          )}

          <div className="space-y-2 border-t pt-3">
            <Field
              label="Word list"
              hint={`One word per line with optional count (word\\tcount) in ${languageName}. Leave blank to omit.`}
            >
              <textarea
                className={`${field} h-32 site-mono text-xs`}
                value={words}
                onChange={(event) => {
                  importRev.current += 1;
                  setImportStatus(undefined);
                  setWords(event.target.value);
                }}
                spellCheck={false}
              />
            </Field>
            <Field label="Import word list">
              <input
                className={`${field} file:mr-2 file:rounded-sm file:border file:border-current file:bg-transparent file:px-2 file:text-xs file:text-current`}
                type="file"
                accept=".txt,.tsv,text/plain,text/tab-separated-values"
                onChange={(event) => {
                  const file = event.target.files?.[0];
                  event.target.value = "";
                  if (file) void importWords(file);
                }}
              />
            </Field>
            {importStatus && (
              <p className={secondary} role={importStatus.error ? "alert" : "status"}>
                {importStatus.text}
              </p>
            )}
          </div>
        </div>
      )}
    </div>
  );

  return <StudioShell section="layout" leftSlot={leftSlot} center={center} right={right} />;
}
