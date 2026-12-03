"use client";

import { useEffect, useMemo, useState, type KeyboardEvent } from "react";
import Link from "next/link";
import { usePacks } from "@/hooks/usePacks";
import {
  autocorrect,
  candidates,
  clearLearnedPairs,
  convertText,
  inputMethodStyle,
  languageLabel,
  learnedCount,
  learnedPairs,
  nextWords,
  recordLearnedPair,
} from "@/lib/packs";

const examples: Record<string, string> = {
  "in.unsigned.input.as.phonetic": "bhaxa",
  "in.unsigned.input.bn.phonetic": "bangla",
  "in.unsigned.input.hi.phonetic": "hindi",
  "in.unsigned.input.as.latin": "bhaxa",
  "in.unsigned.input.bn.latin": "bangla",
  "in.unsigned.input.hi.latin": "namaste",
  "in.unsigned.input.en": "hello",
};

function lastCommittedWord(text: string): string {
  const trimmed = text.trimEnd();
  if (!trimmed) return "";
  const match = /\S+$/.exec(trimmed);
  return match ? match[0].replace(/^[^\p{L}\p{N}]+|[^\p{L}\p{N}]+$/gu, "") : "";
}

function previousTwoWords(text: string): [string, string] | null {
  const parts = text.trim().split(/\s+/u).filter(Boolean);
  if (parts.length < 2) return null;
  const clean = (w: string) => w.replace(/^[^\p{L}\p{N}]+|[^\p{L}\p{N}]+$/gu, "");
  const a = clean(parts[parts.length - 2]);
  const b = clean(parts[parts.length - 1]);
  return a && b ? [a, b] : null;
}

export default function TryPage() {
  const [id, setId] = useState("");
  const { store, inputMethods, defaultInputMethod, ready, error } = usePacks(id);
  const [input, setInput] = useState("bhaxa");
  const [copyStatus, setCopyStatus] = useState("");
  const [enableAutocorrect, setEnableAutocorrect] = useState(true);
  const [enableNextWord, setEnableNextWord] = useState(true);
  const [incognito, setIncognito] = useState(false);
  const [learnedRevision, setLearnedRevision] = useState(0);
  const [undoFix, setUndoFix] = useState<{ before: string; from: string; to: string } | null>(null);

  const selected = inputMethods.find((method) => method.id === id);
  const tag = selected?.language ?? "as";
  const style = ready && store && selected ? inputMethodStyle(store, selected.id) : "phonetic";
  const example = examples[id] ?? examples[`in.unsigned.input.${tag}.phonetic`] ?? "";
  const endsWithSpace = /\s$/.test(input);
  const word = !endsWithSpace ? /\S+$/.exec(input)?.[0] : undefined;

  useEffect(() => {
    if (inputMethods.length && !selected) {
      setId(inputMethods.find((method) => method.id === defaultInputMethod)?.id ?? inputMethods[0].id);
    }
  }, [inputMethods, selected, defaultInputMethod]);

  const savedLearnedTotal = useMemo(() => {
    void learnedRevision;
    return typeof window === "undefined" ? 0 : learnedCount(id || undefined);
  }, [id, learnedRevision]);

  const result = useMemo(() => {
    void learnedRevision;
    if (!ready || !store || !selected) {
      return { output: "", suggestions: [], predictions: [] as string[], correction: undefined as string | undefined, failed: false };
    }
    try {
      const output = style === "phonetic" ? convertText(store, selected, input) : input;
      const suggestions = word && !word.includes("`") ? candidates(store, id, word, 6) : [];
      const correction = enableAutocorrect && word && !word.includes("`") ? autocorrect(store, id, word) : undefined;
      const prevSource = style === "phonetic" ? output : input;
      const prev = endsWithSpace ? lastCommittedWord(prevSource) : "";
      const predictions = enableNextWord && prev
        ? nextWords(store, id, prev, incognito ? [] : learnedPairs(id, prev), 6)
        : [];
      return { output, suggestions, predictions, correction, failed: false };
    } catch (err) {
      console.error("Transliteration error:", err);
      return { output: "", suggestions: [], predictions: [] as string[], correction: undefined as string | undefined, failed: true };
    }
  }, [ready, store, selected, input, id, word, style, enableAutocorrect, enableNextWord, endsWithSpace, incognito, learnedRevision]);

  function edit(value: string) {
    setInput(value);
    setCopyStatus("");
    setUndoFix(null);
  }

  function learnFromText(text: string) {
    if (incognito || !store || !selected) return;
    const source = style === "phonetic" ? convertText(store, selected, text) : text;
    const pair = previousTwoWords(source);
    if (pair) {
      recordLearnedPair(id, pair[0], pair[1]);
      setLearnedRevision((r) => r + 1);
    }
  }

  function handleKeyDown(event: KeyboardEvent<HTMLTextAreaElement>) {
    if (event.key !== " " || event.ctrlKey || event.altKey || event.metaKey || !store || !selected) return;
    const target = event.currentTarget;
    if (target.selectionStart !== input.length || target.selectionEnd !== input.length) return;
    if (!word) return;
    if (enableAutocorrect && result.correction && result.correction !== word) {
      event.preventDefault();
      const replaced = input.slice(0, input.length - word.length) + result.correction + " ";
      setUndoFix({ before: input + " ", from: word, to: result.correction });
      setInput(replaced);
      setCopyStatus("");
      learnFromText(replaced);
      return;
    }
    learnFromText(input + " ");
  }

  function applySuggestion(text: string, isLatinEscape: boolean) {
    const replacement = style === "phonetic" && isLatinEscape ? `\`${text}\`` : text;
    const next = input.replace(/\S+$/, replacement) + " ";
    edit(next);
    learnFromText(next);
  }

  function applyNextWord(wordToInsert: string) {
    const next = (input.endsWith(" ") ? input : `${input} `) + wordToInsert + " ";
    edit(next);
    learnFromText(next);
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
      <p className="mt-3 text-muted-foreground">
        Test phonetic transliteration, Romanized Latin, and English with autocorrect, next-word predictions, and optional on-device learning.
      </p>

      <div className="mt-6 flex flex-wrap items-center gap-x-3 gap-y-2">
        <label htmlFor="try-language" className="text-sm font-medium">Language</label>
        <select
          id="try-language"
          className="site-control native-text max-w-full bg-background pr-8"
          value={id}
          disabled={!inputMethods.length}
          onChange={(event) => {
            const next = inputMethods.find((method) => method.id === event.target.value);
            if (!next) return;
            setId(next.id);
            const nextExample = examples[next.id] ?? "";
            if (!input || input === example) edit(nextExample);
            else setCopyStatus("");
          }}
        >
          {!inputMethods.length && <option value="">Loading languages…</option>}
          {inputMethods.map((method) => (
            <option key={method.id} value={method.id} lang={method.language}>
              {languageLabel(method)}
            </option>
          ))}
        </select>
        {example && (
          <button type="button" onClick={() => edit(example)} className="site-link min-h-11 text-sm">
            Use example: <span className="site-mono">{example}</span>
          </button>
        )}
      </div>

      <div className="mt-3 flex flex-wrap items-center gap-x-5 gap-y-2 border-y py-2.5 text-sm">
        <label className="inline-flex min-h-9 cursor-pointer items-center gap-2">
          <input
            type="checkbox"
            checked={enableAutocorrect}
            onChange={(e) => setEnableAutocorrect(e.target.checked)}
            className="h-4 w-4 accent-black"
          />
          <span>Autocorrect on Space</span>
        </label>
        <label className="inline-flex min-h-9 cursor-pointer items-center gap-2">
          <input
            type="checkbox"
            checked={enableNextWord}
            onChange={(e) => setEnableNextWord(e.target.checked)}
            className="h-4 w-4 accent-black"
          />
          <span>Next-word predictions</span>
        </label>
        <label className="inline-flex min-h-9 cursor-pointer items-center gap-2">
          <input
            type="checkbox"
            checked={incognito}
            onChange={(e) => setIncognito(e.target.checked)}
            className="h-4 w-4 accent-black"
          />
          <span>Private mode (don’t learn)</span>
        </label>
        {savedLearnedTotal > 0 && (
          <button
            type="button"
            className="site-link min-h-9 text-xs text-muted-foreground"
            onClick={() => {
              clearLearnedPairs(id || undefined);
              setLearnedRevision((r) => r + 1);
            }}
          >
            Clear learned ({savedLearnedTotal})
          </button>
        )}
      </div>

      <div className="mt-4 grid gap-4 sm:grid-cols-2">
        <div className="min-w-0">
          <label htmlFor="latin-text" className="mb-1 block text-sm font-medium">
            {style === "phonetic" ? "Latin input" : "Input"}
          </label>
          <textarea
            id="latin-text"
            rows={3}
            value={input}
            onChange={(event) => edit(event.target.value)}
            onKeyDown={handleKeyDown}
            placeholder="Type here"
            spellCheck={false}
            autoCapitalize="off"
            autoCorrect="off"
            className="site-mono block w-full resize-y rounded-sm border border-input p-3 text-base leading-relaxed placeholder:text-muted-foreground"
          />
        </div>
        <div className="min-w-0">
          <label htmlFor="native-result" className="mb-1 block text-sm font-medium">Result</label>
          <textarea
            id="native-result"
            rows={3}
            lang={tag}
            value={result.output}
            readOnly
            className="native-text block h-[6.5rem] w-full resize-y rounded-sm border border-input p-3 text-xl leading-snug"
          />
        </div>
      </div>

      <div className="mt-2 flex min-h-11 flex-wrap items-center gap-x-3 gap-y-1">
        <button type="button" className="site-control" disabled={!result.output} onClick={copy}>Copy</button>
        {undoFix && (
          <button
            type="button"
            className="site-control text-xs"
            onClick={() => {
              setInput(undoFix.before);
              setUndoFix(null);
            }}
          >
            Undo “{undoFix.from} → {undoFix.to}”
          </button>
        )}
        <span role="status" className="text-sm text-muted-foreground">
          {error || result.failed
            ? "Transliteration is unavailable. Reload to try again."
            : !ready
              ? "Loading transliteration…"
              : copyStatus || (result.correction && result.correction !== word ? `Space will correct to “${result.correction}”` : "")}
        </span>
      </div>

      {result.suggestions.length > 0 && (
        <div className="mt-3 flex flex-wrap items-center gap-2" aria-label="Suggestions" role="group">
          <span className="mr-1 text-sm text-muted-foreground">Suggestions</span>
          {result.suggestions.map((suggestion) => (
            <button
              type="button"
              key={suggestion.text}
              lang={suggestion.kind === "latin" ? "en" : tag}
              className="site-control native-text"
              onClick={() => applySuggestion(suggestion.text, suggestion.kind === "latin")}
            >
              {suggestion.text}
            </button>
          ))}
        </div>
      )}

      {result.predictions.length > 0 && (
        <div className="mt-3 flex flex-wrap items-center gap-2" aria-label="Next-word predictions" role="group">
          <span className="mr-1 text-sm text-muted-foreground">Next word</span>
          {result.predictions.map((prediction) => (
            <button
              type="button"
              key={prediction}
              lang={tag}
              className="site-control native-text"
              onClick={() => applyNextWord(prediction)}
            >
              {prediction}
            </button>
          ))}
        </div>
      )}

      <section aria-labelledby="learn-heading" className="mt-8 border-t pt-5">
        <h2 id="learn-heading" className="site-heading">Learn</h2>
        <div className="flex flex-wrap gap-x-6 text-sm">
          <Link className="site-link inline-flex min-h-11 items-center" href="/guide">Typing Guide</Link>
          <Link className="site-link inline-flex min-h-11 items-center" href="/studio">Pack Studio</Link>
          <Link className="site-link inline-flex min-h-11 items-center" href="/browse">Browse Packs</Link>
        </div>
      </section>
    </div>
  );
}
