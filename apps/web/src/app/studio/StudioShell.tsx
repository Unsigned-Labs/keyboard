"use client";

import Link from "next/link";
import { useRef, type ReactNode } from "react";
import { Button, secondary } from "./editor-ui";
import { useStudio } from "./StudioContext";

export type StudioSection = "layout" | "themes" | "export";

const SECTION_META: Record<StudioSection, { label: string; href: string }> = {
  layout: { label: "Layout & keys", href: "/studio/layout" },
  themes: { label: "Themes", href: "/studio/themes" },
  export: { label: "Export", href: "/studio/export" },
};

export function StudioShell({
  section,
  leftSlot,
  center,
  right,
}: {
  section: StudioSection;
  leftSlot?: ReactNode;
  center: ReactNode;
  right: ReactNode;
}) {
  const {
    draft,
    loadError,
    engine,
    status,
    opening,
    openBundle,
    exportBundle,
    bumpVersion,
    schemeChoice,
    scheme,
    exportOptions,
    canUndo,
    canRedo,
    undo,
    redo,
    historyCount,
  } = useStudio();
  const fileInputRef = useRef<HTMLInputElement>(null);
  const packName = draft?.method.input_method.name || "Untitled pack";
  const exportDisabled =
    !draft ||
    engine !== "ready" ||
    opening ||
    Boolean(exportOptions.includeLayout && exportOptions.includeScheme && schemeChoice && !scheme);

  return (
    <div className="mx-auto max-w-[88rem] px-3 py-4 sm:px-5 sm:py-6">
      {/* Top Studio Bar */}
      <div className="flex flex-wrap items-center justify-between gap-3 border-b pb-3.5">
        <div className="min-w-0">
          <nav aria-label="Studio breadcrumb" className="flex flex-wrap items-center gap-1.5 text-xs text-muted-foreground">
            <Link href="/studio" className="site-link font-medium text-foreground">Pack Studio</Link>
            <span aria-hidden="true">/</span>
            <span className="max-w-[16rem] truncate font-medium text-foreground">{packName}</span>
            <span aria-hidden="true">/</span>
            <span>{SECTION_META[section].label}</span>
          </nav>
          <div className="mt-1 flex flex-wrap items-baseline gap-2.5">
            <h1 className="text-xl font-semibold tracking-tight sm:text-2xl">Pack Studio</h1>
            {draft && (
              <span className="site-mono rounded-sm border px-1.5 py-0.5 text-xs text-muted-foreground">
                v{draft.method.version}
              </span>
            )}
            <span className={secondary}>
              {historyCount > 0 ? `${historyCount} edit${historyCount === 1 ? "" : "s"} in tab` : "Local draft · nothing uploaded"}
            </span>
          </div>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <Button variant="outline" size="sm" onClick={undo} disabled={!canUndo} title="Undo (Ctrl+Z)">
            Undo
          </Button>
          <Button variant="outline" size="sm" onClick={redo} disabled={!canRedo} title="Redo (Ctrl+Shift+Z)">
            Redo
          </Button>
          <Button variant="outline" size="sm" onClick={bumpVersion} disabled={!draft || opening}>
            Bump version
          </Button>
          <input
            ref={fileInputRef}
            aria-label="Open packs"
            type="file"
            accept=".zip,application/zip"
            disabled={engine !== "ready" || opening}
            className="sr-only"
            onChange={(event) => {
              const file = event.target.files?.[0];
              event.target.value = "";
              if (file) void openBundle(file);
            }}
          />
          <Button
            variant="outline"
            size="sm"
            disabled={engine !== "ready" || opening}
            onClick={() => fileInputRef.current?.click()}
          >
            Open ZIP
          </Button>
          <Button size="sm" disabled={exportDisabled} onClick={exportBundle}>
            Download packs
          </Button>
        </div>
      </div>

      {/* Banners */}
      <div className="mt-3 space-y-2">
        {engine === "loading" && (
          <p role="status" className={secondary}>Loading Rust WASM validator…</p>
        )}
        {loadError && (
          <p role="alert" className="rounded-sm border border-foreground p-3 text-sm">
            {loadError} Reload the page to retry.
          </p>
        )}
        {engine === "error" && (
          <p role="alert" className="rounded-sm border border-foreground p-3 text-sm">
            The validator could not load. You can still edit your draft; reload to retry export.
          </p>
        )}
        {status && (
          <p
            className={`break-words rounded-sm border p-2.5 text-sm ${
              status.error ? "border-foreground font-medium" : "border-border"
            }`}
            role={status.error ? "alert" : "status"}
          >
            {status.text}
          </p>
        )}
      </div>

      {!draft && !loadError && (
        <p role="status" className="py-8 text-sm text-muted-foreground">Loading QWERTY starter…</p>
      )}

      {/* Three-Pane Studio Workspace */}
      {draft && (
        <div className="mt-4 grid items-start gap-4 lg:grid-cols-[230px_minmax(0,1fr)_320px]">
          {/* Left Navigation & Context Pane */}
          <aside className="min-w-0 space-y-4 rounded-sm border bg-card p-3.5" aria-label="Studio navigation">
            <div>
              <p className="text-[11px] font-semibold uppercase tracking-wider text-muted-foreground">Sections</p>
              <nav aria-label="Studio sections" className="mt-2 flex flex-col gap-1">
                {(Object.keys(SECTION_META) as StudioSection[]).map((key) => {
                  const active = key === section;
                  return (
                    <Link
                      key={key}
                      href={SECTION_META[key].href}
                      aria-current={active ? "page" : undefined}
                      className={`flex min-h-9 items-center justify-between rounded-sm border px-2.5 text-sm font-medium ${
                        active
                          ? "border-foreground bg-foreground text-background"
                          : "border-transparent hover:border-border hover:bg-muted"
                      }`}
                    >
                      <span>{SECTION_META[key].label}</span>
                      {active && <span aria-hidden="true">→</span>}
                    </Link>
                  );
                })}
              </nav>
            </div>
            {leftSlot && <div className="border-t pt-3.5">{leftSlot}</div>}
          </aside>

          {/* Centre Canvas / Preview Pane */}
          <main className="min-w-0 space-y-4">{center}</main>

          {/* Right Inspector Pane */}
          <aside className="min-w-0 space-y-4 rounded-sm border bg-card p-3.5" aria-label="Inspector">
            {right}
          </aside>
        </div>
      )}

      <p className={`${secondary} mt-6 border-t pt-3`}>
        Drafts stay in this browser tab until you reload or leave. Export a standard pack ZIP (CLDR XML, DTCG themes, AOSP word list) to keep your work and reopen it anytime.
      </p>
    </div>
  );
}
