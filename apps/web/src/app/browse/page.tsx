"use client";

import { useEffect, useMemo, useState } from "react";
import Link from "next/link";
import { packIndex, type PackIndexEntry } from "@/lib/packs";

const KIND_LABELS: Record<string, string> = {
  input_method: "Input method",
  keyboard_layout: "Layout",
  transliteration: "Transliteration",
  dictionary: "Dictionary",
  theme: "Theme",
  cldr_data: "CLDR data",
  emoji: "Emoji",
  emoji_annotations: "Emoji annotations",
  kaomoji: "Kaomoji",
};

function formatSize(bytes: number): string {
  if (bytes >= 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MiB`;
  if (bytes >= 1024) return `${(bytes / 1024).toFixed(1)} KiB`;
  return `${bytes} B`;
}

function languageName(tag?: string): string {
  if (!tag) return "All languages";
  try {
    return new Intl.DisplayNames(["en"], { type: "language" }).of(tag) ?? tag;
  } catch {
    return tag;
  }
}

export default function BrowsePacksPage() {
  const [packs, setPacks] = useState<PackIndexEntry[]>([]);
  const [error, setError] = useState("");
  const [query, setQuery] = useState("");
  const [kindFilter, setKindFilter] = useState("all");
  const [langFilter, setLangFilter] = useState("all");

  useEffect(() => {
    let cancelled = false;
    packIndex()
      .then((index) => {
        if (!cancelled) setPacks(index.packs);
      })
      .catch((err) => {
        if (!cancelled) setError(err instanceof Error ? err.message : String(err));
      });
    return () => {
      cancelled = true;
    };
  }, []);

  const kinds = useMemo(() => {
    const unique = Array.from(new Set(packs.map((p) => p.kind))).sort();
    return ["all", ...unique];
  }, [packs]);

  const languages = useMemo(() => {
    const unique = Array.from(new Set(packs.map((p) => p.language).filter((l): l is string => Boolean(l)))).sort();
    return ["all", ...unique];
  }, [packs]);

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    return packs.filter((p) => {
      if (kindFilter !== "all" && p.kind !== kindFilter) return false;
      if (langFilter !== "all" && (p.language ?? "") !== langFilter) return false;
      if (!q) return true;
      return (
        p.id.toLowerCase().includes(q) ||
        p.name.toLowerCase().includes(q) ||
        p.kind.toLowerCase().includes(q) ||
        (p.language ?? "").toLowerCase().includes(q)
      );
    });
  }, [packs, query, kindFilter, langFilter]);

  return (
    <div className="site-width site-page">
      <Link href="/" className="site-link mb-3 inline-flex min-h-11 items-center text-sm text-muted-foreground">
        ← Overview
      </Link>
      <h1 className="site-title">Browse packs</h1>
      <p className="mt-3 text-muted-foreground">
        Keyboard by Unsigned ships standard ZIP packs (CLDR XML layouts, DTCG themes, AOSP word lists, and transliteration rules).
        Download any pack below to inspect it or import it on Android or Linux.
      </p>

      <div className="mt-5 rounded-sm border p-4 text-sm">
        <p className="font-semibold">Offline by default</p>
        <p className="mt-1 text-muted-foreground">
          The packs listed here are bundled locally with the site for browser testing. On Android, English is included
          out of the box, and Indian language packs, extra layouts, Wikipedia dictionaries, voice models, and translation
          models are installed from the signed pack registry during onboarding or in Settings, or imported from a pack ZIP.
        </p>
      </div>

      <div className="mt-6 grid gap-3 sm:grid-cols-[1fr_auto]">
        <div>
          <label htmlFor="browse-search" className="mb-1 block text-sm font-medium">Search packs</label>
          <input
            id="browse-search"
            type="search"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder="Filter by name, pack ID, or language…"
            className="min-h-11 w-full rounded-sm border border-input bg-background px-3 py-2 text-sm"
          />
        </div>
        <div>
          <label htmlFor="browse-language" className="mb-1 block text-sm font-medium">Language</label>
          <select
            id="browse-language"
            value={langFilter}
            onChange={(e) => setLangFilter(e.target.value)}
            className="site-control bg-background pr-8"
          >
            <option value="all">All languages</option>
            {languages.filter((l) => l !== "all").map((tag) => (
              <option key={tag} value={tag}>{languageName(tag)} ({tag})</option>
            ))}
          </select>
        </div>
      </div>

      <div className="mt-3 flex flex-wrap gap-2" role="group" aria-label="Filter by pack kind">
        {kinds.map((kind) => {
          const active = kindFilter === kind;
          return (
            <button
              key={kind}
              type="button"
              aria-pressed={active}
              onClick={() => setKindFilter(kind)}
              className={`min-h-9 rounded-sm border px-3 text-xs font-medium ${
                active ? "border-foreground bg-foreground text-background" : "border-input bg-background hover:bg-muted"
              }`}
            >
              {kind === "all" ? `All (${packs.length})` : KIND_LABELS[kind] ?? kind}
            </button>
          );
        })}
      </div>

      {error && (
        <p role="alert" className="mt-6 rounded-sm border p-3 text-sm">
          Could not load pack index: {error}
        </p>
      )}

      {!error && !packs.length && (
        <p role="status" className="mt-6 text-sm text-muted-foreground">Loading pack catalog…</p>
      )}

      {!error && packs.length > 0 && (
        <div className="mt-6">
          <p className="mb-2 text-xs text-muted-foreground">
            Showing {filtered.length} of {packs.length} bundled packs
          </p>
          <ul className="divide-y border-y">
            {filtered.map((pack) => (
              <li key={pack.id} className="flex flex-col gap-2 py-4 sm:flex-row sm:items-start sm:justify-between">
                <div className="min-w-0">
                  <div className="flex flex-wrap items-baseline gap-x-2 gap-y-1">
                    <span className="native-text font-semibold">{pack.name}</span>
                    <span className="rounded-sm border px-1.5 py-0.5 text-xs">
                      {KIND_LABELS[pack.kind] ?? pack.kind}
                    </span>
                    <span className="site-mono text-xs text-muted-foreground">v{pack.version}</span>
                    {!pack.removable && (
                      <span className="text-xs text-muted-foreground">· Core</span>
                    )}
                  </div>
                  <p className="site-mono mt-1 break-all text-xs text-muted-foreground">{pack.id}</p>
                  <p className="mt-1 text-xs text-muted-foreground">
                    {pack.language ? `${languageName(pack.language)}${pack.script ? ` (${pack.script})` : ""}` : "Language-independent"}
                    {pack.size != null && (
                      <>
                        {" · "}
                        {formatSize(pack.size)}
                      </>
                    )}
                    {pack.sha256 && (
                      <>
                        {" · "}
                        <span className="site-mono">sha256:{pack.sha256.slice(0, 12)}</span>
                      </>
                    )}
                  </p>
                  {pack.requires && pack.requires.length > 0 && (
                    <p className="mt-1 text-xs text-muted-foreground">
                      Requires:{" "}
                      <span className="site-mono">
                        {pack.requires.map((r) => `${r.id}${r.optional ? " (optional)" : ""}`).join(", ")}
                      </span>
                    </p>
                  )}
                </div>
                <div className="flex shrink-0 items-center gap-2">
                  <a
                    href={`/packs/${pack.file}`}
                    download={pack.file}
                    className="site-control text-xs"
                  >
                    Download ZIP
                  </a>
                </div>
              </li>
            ))}
          </ul>
          {filtered.length === 0 && (
            <p className="py-6 text-sm text-muted-foreground">No packs match your filter.</p>
          )}
        </div>
      )}

      <section className="mt-8 border-t pt-5 text-sm">
        <h2 className="site-heading">Create your own pack</h2>
        <p className="mt-2 text-muted-foreground">
          Build custom keyboard layouts, themes, transliteration rules, and dictionaries locally in your browser.
        </p>
        <p className="mt-3">
          <Link href="/studio" className="site-control site-primary">Open Pack Studio</Link>
        </p>
      </section>
    </div>
  );
}
