"use client";

import { useEffect, useMemo, useState } from "react";
import Link from "next/link";
import { usePacks } from "@/hooks/usePacks";
import { candidates, convertText } from "@/lib/packs";

const defaultId = "in.unsigned.input.as.phonetic";
const examples: Record<string, string> = { as: "bhaxa", bn: "bangla", hi: "hindi" };

export default function TryPage() {
  const [id, setId] = useState(defaultId);
  const { store, inputMethods, ready, error } = usePacks(id);
  const [input, setInput] = useState(examples.as);
  const [copyStatus, setCopyStatus] = useState("");
  const selected = inputMethods.find((method) => method.id === id);
  const tag = selected?.language?.tag ?? "as";
  const example = examples[tag];
  const word = /\S+$/.exec(input)?.[0];

  useEffect(() => {
    if (inputMethods.length && !selected) setId(inputMethods[0].id);
  }, [inputMethods, selected]);

  const result = useMemo(() => {
    if (!ready || !store || !selected) return { output: "", suggestions: [], failed: false };
    try {
      return {
        output: convertText(store, selected, input),
        suggestions: word && !word.includes("`") ? candidates(store, id, word, 6) : [],
        failed: false,
      };
    } catch (err) {
      console.error("Transliteration error:", err);
      return { output: "", suggestions: [], failed: true };
    }
  }, [ready, store, selected, input, id, word]);

  function edit(value: string) {
    setInput(value);
    setCopyStatus("");
  }

  async function copy() {
    try {
      await navigator.clipboard.writeText(result.output);
      setCopyStatus("Copied");
    } catch {
      setCopyStatus("Copy failed. Select the result and copy it manually.");
    }
  }

  return (
    <div className="site-width site-page">
      <Link href="/" className="site-link mb-3 inline-flex min-h-11 items-center text-sm text-muted-foreground">← Overview</Link>
      <h1 className="site-title">Try in browser</h1>
      <p className="mt-3 text-muted-foreground">Type in Latin letters to see the result in your chosen script.</p>

      <div className="mt-6 flex flex-wrap items-center gap-x-3 gap-y-1">
        <label htmlFor="try-language" className="text-sm font-medium">Language</label>
        <select id="try-language" className="site-control native-text max-w-full bg-background pr-8" value={id} disabled={!inputMethods.length} onChange={(event) => {
          const next = inputMethods.find((method) => method.id === event.target.value);
          if (!next) return;
          setId(next.id);
          if (!input || input === example) edit(examples[next.language?.tag ?? ""] ?? "");
          else setCopyStatus("");
        }}>
          {!inputMethods.length && <option value={defaultId}>অসমীয়া · Assamese</option>}
          {inputMethods.map((method) => (
            <option key={method.id} value={method.id} lang={method.language?.tag}>
              {method.language ? `${method.language.native_name} · ${method.language.name}` : method.name}
            </option>
          ))}
        </select>
        {example && <button type="button" onClick={() => edit(example)} className="site-link min-h-11 text-sm">Use example: <span className="site-mono">{example}</span></button>}
      </div>

      <div className="mt-4 grid gap-4 sm:grid-cols-2">
        <div className="min-w-0">
          <label htmlFor="latin-text" className="mb-1 block text-sm font-medium">Latin input</label>
          <textarea id="latin-text" rows={3} value={input} onChange={(event) => edit(event.target.value)}
            placeholder="Type here" spellCheck={false} autoCapitalize="off" autoCorrect="off"
            className="site-mono block w-full resize-y rounded-sm border border-input p-3 text-base leading-relaxed placeholder:text-muted-foreground" />
        </div>
        <div className="min-w-0">
          <label htmlFor="native-result" className="mb-1 block text-sm font-medium">Result</label>
          <textarea id="native-result" rows={3} lang={tag} value={result.output} readOnly
            className="native-text block h-[6.5rem] w-full resize-y rounded-sm border border-input p-3 text-xl leading-snug" />
        </div>
      </div>
      <div className="mt-2 flex min-h-11 flex-wrap items-center gap-x-3 gap-y-1">
        <button type="button" className="site-control" disabled={!result.output} onClick={copy}>Copy</button>
        <span role="status" className="text-sm text-muted-foreground">{error || result.failed ? "Transliteration is unavailable. Reload to try again." : !ready ? "Loading transliteration…" : copyStatus}</span>
      </div>
      {result.suggestions.length > 0 && (
        <div className="mt-3 flex flex-wrap items-center gap-2" aria-label="Suggestions" role="group">
          <span className="mr-1 text-sm text-muted-foreground">Suggestions</span>
          {result.suggestions.map((suggestion) => (
            <button type="button" key={suggestion.text} lang={suggestion.kind === "latin" ? "en" : tag}
              className="site-control native-text" onClick={() => edit(input.replace(/\S+$/, suggestion.kind === "latin" ? `\`${suggestion.text}\`` : suggestion.text) + " ")}>
              {suggestion.text}
            </button>
          ))}
        </div>
      )}
      <section aria-labelledby="learn-heading" className="mt-8 border-t pt-5">
        <h2 id="learn-heading" className="site-heading">Learn</h2>
        <div className="flex flex-wrap gap-x-6 text-sm">
          <Link className="site-link inline-flex min-h-11 items-center" href="/typing-info">Typing Guide</Link>
        </div>
      </section>
    </div>
  );
}
