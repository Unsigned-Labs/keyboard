"use client";

import { useState } from "react";
import { Button, Field, field, panel, secondary } from "./editor-ui";
import { argbToCss, argbToHex, hexToArgb, type Appearance } from "./model";
import { useStudio } from "./StudioContext";
import { StudioShell } from "./StudioShell";

const COLOR_FIELDS: { token: string; label: string; alsoSync?: string }[] = [
  { token: "md.sys.color.surface-container", label: "Keyboard background" },
  { token: "keyboard.key.normal", label: "Normal key" },
  { token: "keyboard.key.functional", label: "Functional key" },
  { token: "keyboard.key.action", label: "Action / Enter key", alsoSync: "md.sys.color.primary" },
  { token: "md.sys.color.on-surface", label: "Key label text" },
  { token: "md.sys.color.on-primary", label: "Action key text" },
  { token: "keyboard.text.hint", label: "Hint / secondary text" },
  { token: "md.sys.color.outline", label: "Key border / outline" },
  { token: "keyboard.key.normal-pressed", label: "Normal key (pressed)" },
  { token: "keyboard.key.action-pressed", label: "Action key (pressed)" },
];

const PREVIEW_ROWS = [
  ["q", "w", "e", "r", "t", "y", "u", "i", "o", "p"],
  ["a", "s", "d", "f", "g", "h", "j", "k", "l"],
  ["⇧", "z", "x", "c", "v", "b", "n", "m", "⌫"],
];

export function ThemesWorkspace() {
  const {
    themes,
    selectedThemeIndex,
    setSelectedThemeIndex,
    addTheme,
    duplicateTheme,
    removeTheme,
    updateTheme,
  } = useStudio();

  const [previewPressed, setPreviewPressed] = useState(false);
  const current = themes[selectedThemeIndex] ?? themes[0];
  const idx = themes[selectedThemeIndex] ? selectedThemeIndex : 0;

  function setColor(token: string, hex: string, alsoSync?: string) {
    if (!current) return;
    const argb = hexToArgb(hex, current.theme.colors[token]);
    if (argb === null) return;
    updateTheme(idx, (t) => ({
      ...t,
      theme: {
        ...t.theme,
        colors: {
          ...t.theme.colors,
          [token]: argb,
          ...(alsoSync ? { [alsoSync]: argb } : {}),
        },
      },
    }));
  }

  function setDimension(token: string, value: number) {
    if (!Number.isFinite(value) || value < 0) return;
    updateTheme(idx, (t) => ({
      ...t,
      theme: {
        ...t.theme,
        dimensions: {
          ...t.theme.dimensions,
          [token]: value,
        },
      },
    }));
  }

  const leftSlot = (
    <div className="space-y-3">
      <div className="flex items-center justify-between">
        <p className="text-[11px] font-semibold uppercase tracking-wider text-muted-foreground">Themes</p>
        <span className="site-mono text-xs text-muted-foreground">{themes.length}</span>
      </div>
      <div className="flex flex-col gap-1">
        {themes.map((item, i) => {
          const active = i === idx;
          const swatch = argbToCss(item.theme.colors["md.sys.color.surface-container"], "#121212");
          return (
            <button
              key={item.manifest.id}
              type="button"
              aria-pressed={active}
              onClick={() => setSelectedThemeIndex(i)}
              className={`flex min-h-9 items-center justify-between gap-2 rounded-sm border px-2.5 text-left text-xs font-medium ${
                active ? "border-foreground bg-foreground text-background" : "border-border hover:bg-muted"
              }`}
            >
              <span className="flex min-w-0 items-center gap-2">
                <span
                  className="inline-block h-3.5 w-3.5 shrink-0 rounded-sm border border-current"
                  style={{ background: swatch }}
                  aria-hidden="true"
                />
                <span className="truncate">{item.manifest.name}</span>
              </span>
              <span className={`text-[10px] uppercase ${active ? "text-background/75" : "text-muted-foreground"}`}>
                {item.manifest.theme?.appearance ?? "light"}
              </span>
            </button>
          );
        })}
      </div>
      <div className="grid grid-cols-2 gap-1.5 pt-1">
        <Button size="sm" variant="outline" onClick={() => addTheme("light")}>+ Light</Button>
        <Button size="sm" variant="outline" onClick={() => addTheme("dark")}>+ Dark</Button>
      </div>
      {current && (
        <div className="grid grid-cols-2 gap-1.5">
          <Button size="sm" variant="outline" onClick={() => duplicateTheme(idx)}>Duplicate</Button>
          <Button size="sm" variant="outline" disabled={themes.length <= 1} onClick={() => removeTheme(idx)}>
            Remove
          </Button>
        </div>
      )}
    </div>
  );

  const colors = current?.theme.colors ?? {};
  const dims = current?.theme.dimensions ?? {};
  const surface = argbToCss(colors["md.sys.color.surface-container"], "#f0f0f0");
  const keyNormal = argbToCss(
    previewPressed ? colors["keyboard.key.normal-pressed"] : colors["keyboard.key.normal"],
    "#ffffff"
  );
  const keyFunc = argbToCss(
    previewPressed ? colors["keyboard.key.functional-pressed"] : colors["keyboard.key.functional"],
    "#e0e0e0"
  );
  const keyAction = argbToCss(
    previewPressed ? colors["keyboard.key.action-pressed"] : colors["keyboard.key.action"],
    "#000000"
  );
  const onSurface = argbToCss(
    previewPressed ? colors["keyboard.text.on-pressed"] : colors["md.sys.color.on-surface"],
    "#111111"
  );
  const onPrimary = argbToCss(colors["md.sys.color.on-primary"], "#ffffff");
  const hintColor = argbToCss(colors["keyboard.text.hint"], "#666666");
  const outlineColor = argbToCss(colors["md.sys.color.outline"], "transparent");
  const separatorColor = argbToCss(colors["keyboard.separator"], "transparent");

  const keyRadius = dims["keyboard.key.radius"] ?? 6;
  const keyGap = dims["keyboard.key.gap"] ?? 4;
  const borderWidth = Math.min(8, Math.max(0, dims["keyboard.border.width"] ?? 1));
  const labelSize = dims["keyboard.text.size"] ?? 16;

  const center = current && (
    <section className={panel} aria-labelledby="theme-preview-heading">
      <div className="mb-4 flex flex-wrap items-center justify-between gap-2">
        <div>
          <h2 id="theme-preview-heading" className="text-base font-semibold">Live theme preview</h2>
          <p className={secondary}>Rendered directly from W3C DTCG tokens exported in tokens.json.</p>
        </div>
        <Button
          size="sm"
          variant={previewPressed ? "default" : "outline"}
          aria-pressed={previewPressed}
          onClick={() => setPreviewPressed((v) => !v)}
        >
          {previewPressed ? "Showing pressed state" : "Preview pressed state"}
        </Button>
      </div>

      {/* Monochrome Phone Frame */}
      <div className="mx-auto max-w-[390px] overflow-hidden rounded-xl border-2 border-foreground bg-background shadow-sm">
        <div className="flex items-center justify-between border-b px-4 py-2 text-[11px] text-muted-foreground">
          <span className="font-medium text-foreground">9:41</span>
          <span className="site-mono">{current.manifest.name}</span>
          <span>Offline</span>
        </div>

        <div className="min-h-24 bg-background p-4 text-sm">
          <p className="text-muted-foreground">Message</p>
          <p className="native-text mt-1 text-base">
            নমস্কাৰ · namaste <span className="inline-block h-4 w-0.5 bg-foreground align-middle" />
          </p>
        </div>

        {/* Themed Keyboard Surface */}
        <div style={{ background: surface, padding: `${Math.max(4, keyGap)}px` }}>
          {/* Suggestion Strip */}
          <div
            className="mb-2 flex items-center justify-around py-1.5 text-xs font-medium"
            style={{
              color: onSurface,
              borderBottom: `1px solid ${separatorColor}`,
            }}
          >
            <span>নমস্কাৰ</span>
            <span style={{ color: hintColor }}>|</span>
            <span>নমস্তে</span>
            <span style={{ color: hintColor }}>|</span>
            <span>namaste</span>
          </div>

          {/* Key Rows */}
          <div className="flex flex-col" style={{ gap: `${keyGap}px` }}>
            {PREVIEW_ROWS.map((rowKeys, r) => (
              <div key={r} className="flex justify-center" style={{ gap: `${keyGap}px` }}>
                {rowKeys.map((label) => {
                  const isFunc = label === "⇧" || label === "⌫";
                  return (
                    <div
                      key={label}
                      className="flex h-10 items-center justify-center font-medium select-none"
                      style={{
                        flexGrow: isFunc ? 1.4 : 1,
                        flexBasis: 0,
                        background: isFunc ? keyFunc : keyNormal,
                        color: onSurface,
                        borderRadius: `${keyRadius}px`,
                        border: borderWidth > 0 ? `${borderWidth}px solid ${outlineColor}` : "none",
                        fontSize: `${labelSize}px`,
                      }}
                    >
                      {label}
                    </div>
                  );
                })}
              </div>
            ))}

            {/* Bottom Row */}
            <div className="flex" style={{ gap: `${keyGap}px` }}>
              <div
                className="flex h-10 items-center justify-center text-xs font-medium"
                style={{
                  flexGrow: 1.5,
                  flexBasis: 0,
                  background: keyFunc,
                  color: onSurface,
                  borderRadius: `${keyRadius}px`,
                  border: borderWidth > 0 ? `${borderWidth}px solid ${outlineColor}` : "none",
                }}
              >
                ?123
              </div>
              <div
                className="flex h-10 items-center justify-center text-xs font-medium"
                style={{
                  flexGrow: 1.1,
                  flexBasis: 0,
                  background: keyFunc,
                  color: hintColor,
                  borderRadius: `${keyRadius}px`,
                  border: borderWidth > 0 ? `${borderWidth}px solid ${outlineColor}` : "none",
                }}
              >
                অ
              </div>
              <div
                className="flex h-10 items-center justify-center text-xs"
                style={{
                  flexGrow: 4.5,
                  flexBasis: 0,
                  background: keyNormal,
                  color: hintColor,
                  borderRadius: `${keyRadius}px`,
                  border: borderWidth > 0 ? `${borderWidth}px solid ${outlineColor}` : "none",
                }}
              >
                Unsigned
              </div>
              <div
                className="flex h-10 items-center justify-center text-xs font-semibold"
                style={{
                  flexGrow: 1.6,
                  flexBasis: 0,
                  background: keyAction,
                  color: onPrimary,
                  borderRadius: `${keyRadius}px`,
                  border: borderWidth > 0 ? `${borderWidth}px solid ${outlineColor}` : "none",
                }}
              >
                ↵
              </div>
            </div>
          </div>
        </div>
      </div>
    </section>
  );

  const right = current && (
    <div className="space-y-4">
      <div>
        <h2 className="text-sm font-semibold">Theme inspector</h2>
        <p className={secondary}>Edits update standard DTCG tokens and automatically enable Themes in Export.</p>
      </div>

      <Field label="Theme name">
        <input
          className={field}
          value={current.manifest.name}
          onChange={(e) => {
            const name = e.target.value;
            updateTheme(idx, (t) => ({ ...t, manifest: { ...t.manifest, name } }));
          }}
        />
      </Field>

      <Field label="Appearance">
        <select
          className={field}
          value={current.manifest.theme?.appearance ?? "light"}
          onChange={(e) => {
            const appearance = e.target.value as Appearance;
            updateTheme(idx, (t) => ({ ...t, manifest: { ...t.manifest, theme: { appearance } } }));
          }}
        >
          <option value="light">Light</option>
          <option value="dark">Dark</option>
        </select>
      </Field>

      <div className="space-y-2.5 border-t pt-3">
        <p className="text-[11px] font-semibold uppercase tracking-wider text-muted-foreground">Colours</p>
        {COLOR_FIELDS.map(({ token, label, alsoSync }) => {
          const hex = argbToHex(current.theme.colors[token] ?? 0xff000000);
          return (
            <div key={token} className="flex items-center justify-between gap-2">
              <label htmlFor={`color-${token}`} className="min-w-0 truncate text-xs font-medium">
                {label}
              </label>
              <div className="flex shrink-0 items-center gap-1.5">
                <input
                  id={`color-${token}`}
                  type="color"
                  value={hex}
                  onChange={(e) => setColor(token, e.target.value, alsoSync)}
                  className="h-8 w-8 cursor-pointer rounded-sm border border-foreground/40 bg-background p-0.5"
                />
                <input
                  aria-label={`${label} hex`}
                  value={hex}
                  onChange={(e) => setColor(token, e.target.value, alsoSync)}
                  className="site-mono h-8 w-20 rounded-sm border border-foreground/40 bg-background px-1.5 text-xs"
                />
              </div>
            </div>
          );
        })}
      </div>

      <div className="space-y-2.5 border-t pt-3">
        <p className="text-[11px] font-semibold uppercase tracking-wider text-muted-foreground">Dimensions</p>
        <Field label={`Key corner radius (${keyRadius}px)`}>
          <input
            type="range"
            min={0}
            max={16}
            step={1}
            value={keyRadius}
            onChange={(e) => setDimension("keyboard.key.radius", Number(e.target.value))}
            className="w-full accent-black"
          />
        </Field>
        <Field label={`Key gap (${keyGap}px)`}>
          <input
            type="range"
            min={0}
            max={12}
            step={1}
            value={keyGap}
            onChange={(e) => setDimension("keyboard.key.gap", Number(e.target.value))}
            className="w-full accent-black"
          />
        </Field>
        <Field label={`Border width (${borderWidth}px)`} hint="0–8 px per DTCG keyboard theme spec">
          <input
            type="range"
            min={0}
            max={8}
            step={1}
            value={borderWidth}
            onChange={(e) => setDimension("keyboard.border.width", Number(e.target.value))}
            className="w-full accent-black"
          />
        </Field>
        <Field label={`Label font size (${labelSize}px)`}>
          <input
            type="range"
            min={12}
            max={24}
            step={1}
            value={labelSize}
            onChange={(e) => setDimension("keyboard.text.size", Number(e.target.value))}
            className="w-full accent-black"
          />
        </Field>
      </div>
    </div>
  );

  return <StudioShell section="themes" leftSlot={leftSlot} center={center} right={right} />;
}
