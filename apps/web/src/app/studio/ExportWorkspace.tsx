"use client";

import { useMemo } from "react";
import { buildDraft, buildThemes } from "@unsigned/transliterator-wasm";
import { Button, Field, field, panel, secondary } from "./editor-ui";
import { errorMessage, findRuleOverlaps, makeDraft, matchingDictionary } from "./model";
import { useStudio } from "./StudioContext";
import { StudioShell } from "./StudioShell";

function formatBytes(n: number): string {
  if (n >= 1024 * 1024) return `${(n / (1024 * 1024)).toFixed(2)} MiB`;
  if (n >= 1024) return `${(n / 1024).toFixed(1)} KiB`;
  return `${n} B`;
}

export function ExportWorkspace() {
  const {
    draft,
    engine,
    opening,
    schemeChoice,
    scheme,
    rules,
    words,
    themes,
    exportOptions,
    setExportOptions,
    bumpVersion,
    exportBundle,
  } = useStudio();

  const validation = useMemo(() => {
    const warnings: string[] = [];
    const errors: string[] = [];
    const files: { id: string; kind: string; format: string; version: string }[] = [];
    let zipSize: number | null = null;

    if (!draft) return { warnings, errors, files, zipSize };

    if (!exportOptions.includeLayout && !exportOptions.includeThemes) {
      errors.push("Select at least Layout & input method or Themes to export.");
      return { warnings, errors, files, zipSize };
    }

    if (exportOptions.includeLayout) {
      files.push({
        id: draft.method.id,
        kind: "input_method",
        format: "pack.json manifest",
        version: draft.method.version,
      });
      files.push({
        id: draft.layout.manifest.id,
        kind: "keyboard_layout",
        format: "CLDR keyboard XML (layout.xml)",
        version: draft.layout.manifest.version,
      });
      if (exportOptions.includeScheme && scheme) {
        files.push({
          id: scheme.manifest.id,
          kind: "transliteration",
          format: "Transliteration schema (scheme.json)",
          version: scheme.manifest.version,
        });
        warnings.push(...findRuleOverlaps(rules));
      }
      if (exportOptions.includeDictionary && words.trim()) {
        const dict = matchingDictionary(draft);
        files.push({
          id: dict?.manifest.id ?? `${draft.method.id}.dictionary`,
          kind: "dictionary",
          format: "AOSP combined word list (words.combined)",
          version: dict?.manifest.version ?? draft.method.version,
        });
      }
      // Check for empty key labels/outputs
      let emptyKeys = 0;
      for (const page of draft.layout.layout.pages) {
        for (const row of page.rows) {
          for (const key of row.keys) {
            if (!key.action && !key.output) emptyKeys += 1;
          }
        }
      }
      if (emptyKeys > 0) {
        errors.push(`${emptyKeys} text key${emptyKeys === 1 ? "" : "s"} missing output text.`);
      }
    }

    if (exportOptions.includeThemes) {
      for (const theme of themes) {
        files.push({
          id: theme.manifest.id,
          kind: "theme",
          format: "W3C DTCG 2025.10 (tokens.json)",
          version: theme.manifest.version,
        });
      }
    }

    if (engine === "ready") {
      try {
        if (exportOptions.includeLayout) {
          const payload = makeDraft(draft, scheme, rules, words, themes, {
            scheme: exportOptions.includeScheme,
            dictionary: exportOptions.includeDictionary,
            themes: exportOptions.includeThemes,
          });
          const bytes = buildDraft(JSON.stringify(payload));
          zipSize = bytes.length;
        } else if (exportOptions.includeThemes) {
          const bytes = buildThemes(JSON.stringify(themes));
          zipSize = bytes.length;
        }
      } catch (err) {
        errors.push(errorMessage(err));
      }
    }

    return { warnings, errors, files, zipSize };
  }, [draft, engine, scheme, rules, words, themes, exportOptions]);

  const leftSlot = (
    <div className="space-y-2.5 text-xs">
      <p className="text-[11px] font-semibold uppercase tracking-wider text-muted-foreground">Export status</p>
      <div className="rounded-sm border p-2.5">
        <p className="font-semibold">
          {validation.errors.length === 0 ? "Ready to export" : `${validation.errors.length} issue${validation.errors.length === 1 ? "" : "s"} to fix`}
        </p>
        <p className="mt-1 text-muted-foreground">
          {validation.files.length} standard pack{validation.files.length === 1 ? "" : "s"}
          {validation.zipSize !== null ? ` · ${formatBytes(validation.zipSize)}` : ""}
        </p>
      </div>
      {draft && (
        <p className="site-mono text-muted-foreground">Version {draft.method.version}</p>
      )}
    </div>
  );

  const center = (
    <>
      <section className={panel} aria-labelledby="validation-heading">
        <h2 id="validation-heading" className="text-base font-semibold">Validation & checks</h2>
        <p className={secondary}>Verified locally by the same Rust core engine that Android, Linux, and Web run.</p>

        <div className="mt-3 space-y-2">
          {validation.errors.length === 0 ? (
            <div className="rounded-sm border border-foreground p-3 text-sm font-medium">
              All core format checks passed (CLDR XML, DTCG tokens, AOSP combined, SHA-256 manifests).
            </div>
          ) : (
            <div role="alert" className="rounded-sm border-2 border-foreground p-3 text-sm">
              <p className="font-semibold">Validation failed</p>
              <ul className="mt-1 list-disc pl-5">
                {validation.errors.map((err) => (
                  <li key={err}>{err}</li>
                ))}
              </ul>
            </div>
          )}

          {validation.warnings.length > 0 && (
            <div className="rounded-sm border p-3 text-xs">
              <p className="font-semibold">Warnings ({validation.warnings.length})</p>
              <ul className="mt-1 list-disc pl-4 text-muted-foreground">
                {validation.warnings.map((w) => (
                  <li key={w}>{w}</li>
                ))}
              </ul>
            </div>
          )}
        </div>
      </section>

      <section className={panel} aria-labelledby="contents-heading">
        <div className="flex flex-wrap items-baseline justify-between gap-2">
          <div>
            <h2 id="contents-heading" className="text-base font-semibold">Archive contents</h2>
            <p className={secondary}>Standard pack ZIPs inside {exportOptions.fileName || "keyboard-pack.zip"}.</p>
          </div>
          {validation.zipSize !== null && (
            <span className="site-mono text-xs text-muted-foreground">{formatBytes(validation.zipSize)}</span>
          )}
        </div>
        <ul className="mt-3 divide-y border-y text-xs">
          {validation.files.map((item) => (
            <li key={item.id} className="flex flex-wrap items-baseline justify-between gap-2 py-2.5">
              <div className="min-w-0">
                <p className="site-mono break-all font-medium">{item.id}.zip</p>
                <p className="text-muted-foreground">{item.format}</p>
              </div>
              <span className="site-mono text-muted-foreground">v{item.version}</span>
            </li>
          ))}
          {validation.files.length === 0 && (
            <li className="py-3 text-muted-foreground">No packs selected.</li>
          )}
        </ul>
      </section>

      <section className={panel} aria-labelledby="install-heading">
        <h2 id="install-heading" className="text-base font-semibold">Import on your device</h2>
        <div className="mt-2 grid gap-4 text-xs sm:grid-cols-2">
          <div>
            <p className="font-semibold">Android</p>
            <ol className="mt-1 list-decimal space-y-1 pl-4 text-muted-foreground">
              <li>Transfer the downloaded <span className="site-mono">.zip</span> file to your phone.</li>
              <li>Open <strong>Keyboard by Unsigned → Packs</strong>.</li>
              <li>Tap <strong>Import pack ZIP</strong> and choose the file.</li>
              <li>Enable the new typing style in <strong>Languages</strong> (or select the theme in <strong>Look &amp; layout</strong>).</li>
            </ol>
          </div>
          <div>
            <p className="font-semibold">Linux (Fcitx5 &amp; IBus)</p>
            <ol className="mt-1 list-decimal space-y-1 pl-4 text-muted-foreground">
              <li>Run <code className="site-mono">unsigned-keyboard packs import keyboard-pack.zip</code>.</li>
              <li>Restart your input method daemon (<code className="site-mono">fcitx5 -dr</code> or <code className="site-mono">ibus restart</code>) to list the new input method.</li>
            </ol>
          </div>
        </div>
      </section>
    </>
  );

  const exportDisabled =
    !draft ||
    engine !== "ready" ||
    opening ||
    validation.errors.length > 0 ||
    Boolean(exportOptions.includeLayout && exportOptions.includeScheme && schemeChoice && !scheme);

  const right = (
    <div className="space-y-4">
      <div>
        <h2 className="text-sm font-semibold">Export options</h2>
        <p className={secondary}>Choose which standard packs to bundle into the ZIP archive.</p>
      </div>

      <Field label="File name">
        <input
          className={`${field} site-mono`}
          value={exportOptions.fileName}
          onChange={(e) => setExportOptions((prev) => ({ ...prev, fileName: e.target.value }))}
          placeholder="keyboard-pack.zip"
        />
      </Field>

      <div className="space-y-2 border-t pt-3 text-xs">
        <p className="text-[11px] font-semibold uppercase tracking-wider text-muted-foreground">Include in ZIP</p>
        <label className="flex min-h-8 cursor-pointer items-center gap-2">
          <input
            type="checkbox"
            checked={exportOptions.includeLayout}
            onChange={(e) => setExportOptions((prev) => ({ ...prev, includeLayout: e.target.checked }))}
            className="h-4 w-4 accent-black"
          />
          <span>Layout &amp; input method (CLDR XML)</span>
        </label>
        <label className="flex min-h-8 cursor-pointer items-center gap-2">
          <input
            type="checkbox"
            checked={exportOptions.includeScheme}
            disabled={!exportOptions.includeLayout || !scheme}
            onChange={(e) => setExportOptions((prev) => ({ ...prev, includeScheme: e.target.checked }))}
            className="h-4 w-4 accent-black"
          />
          <span>Transliteration rules {!scheme && "(none configured)"}</span>
        </label>
        <label className="flex min-h-8 cursor-pointer items-center gap-2">
          <input
            type="checkbox"
            checked={exportOptions.includeDictionary}
            disabled={!exportOptions.includeLayout || !words.trim()}
            onChange={(e) => setExportOptions((prev) => ({ ...prev, includeDictionary: e.target.checked }))}
            className="h-4 w-4 accent-black"
          />
          <span>Word list (AOSP .combined) {!words.trim() && "(empty)"}</span>
        </label>
        <label className="flex min-h-8 cursor-pointer items-center gap-2">
          <input
            type="checkbox"
            checked={exportOptions.includeThemes}
            disabled={!themes.length}
            onChange={(e) => setExportOptions((prev) => ({ ...prev, includeThemes: e.target.checked }))}
            className="h-4 w-4 accent-black"
          />
          <span>Themes ({themes.length} DTCG pack{themes.length === 1 ? "" : "s"})</span>
        </label>
      </div>

      <div className="space-y-2 border-t pt-3">
        <Button variant="outline" className="w-full" disabled={!draft || opening} onClick={bumpVersion}>
          Bump patch version
        </Button>
        <Button className="w-full" disabled={exportDisabled} onClick={exportBundle}>
          Download packs
        </Button>
      </div>
    </div>
  );

  return <StudioShell section="export" leftSlot={leftSlot} center={center} right={right} />;
}
