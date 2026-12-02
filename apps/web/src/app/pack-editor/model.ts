import { parseEditorJson } from "./strict-json";

export const keyActions = ["shift", "delete", "enter", "space", "page", "symbols", "next_input_method"] as const;
export type KeyAction = (typeof keyActions)[number];
export type Key = {
  label?: string;
  output?: string;
  shift?: { label: string; output: string };
  width?: number;
  action?: KeyAction;
  target?: string;
};
export type Row = { keys: Key[]; offset?: number };
export type LayoutPage = { id: string; rows: Row[] };

type Language = { tag: string; script: string; name: string; native_name: string };
type Pack<K extends string> = {
  format_version: number;
  resource: {
    id: string;
    kind: K;
    version: string;
    engine: { abi: number; minimum_runtime_version: string };
    license: string;
    attribution: string;
  };
};
export type LayoutPack = Pack<"keyboard_layout"> & {
  layout: { name: string; input: "latin" | "direct"; pages: LayoutPage[] };
};
export type MethodPack = Pack<"input_method"> & {
  language: Language;
  input_method: { name: string; short_label?: string | null; layout: string; transliteration?: string | null; dictionary?: string | null };
};

export type SchemePack = Pack<"transliteration"> & { language: Language; schema: unknown };
export type DictionaryPack = Pack<"dictionary"> & { language: Language; dictionary: { words: Record<string, number>; bigrams?: Record<string, Record<string, number>>; flags?: Record<string, ("offensive" | "no_suggest")[]> } };
export type Draft = { layout: LayoutPack; method: MethodPack; dictionary?: DictionaryPack };
type Resource = LayoutPack | MethodPack | SchemePack | DictionaryPack;

export const maxBundleBytes = 32 * 1024 * 1024;

// Accept only the single-method shape this editor can represent without dropping resources.
// Call only after the original file bytes have passed Rust bundle validation.
export function readEditorBundle(text: string) {
  const { resources } = parseEditorJson<{ resources: Resource[] }>(text);
  const methods = resources.filter((item): item is MethodPack => item.resource.kind === "input_method");
  if (methods.length !== 1) throw new Error("Open a bundle with exactly one input method.");
  const [method] = methods;
  const layout = resources.find((item): item is LayoutPack => item.resource.kind === "keyboard_layout" && item.resource.id === method.input_method.layout);
  const scheme = resources.find((item): item is SchemePack => item.resource.kind === "transliteration" && item.resource.id === method.input_method.transliteration);
  const dictionary = resources.find((item): item is DictionaryPack => item.resource.kind === "dictionary" && item.resource.id === method.input_method.dictionary);
  if (!layout || resources.length !== 2 + Number(Boolean(scheme)) + Number(Boolean(dictionary))) {
    throw new Error("Open a single input method with only its referenced layout, rules, and dictionary.");
  }
  return { draft: { layout, method, dictionary }, scheme, words: dictionary ? formatWords(dictionary) : "" };
}

function formatWords(dictionary: DictionaryPack): string {
  return Object.entries(dictionary.dictionary.words).map(([word, count]) => `${word}\t${count}`).join("\n");
}

export function bumpPatch(version: string): string {
  const [major, minor, patch] = version.split("-", 1)[0].split(".").map((part) => BigInt(part));
  const next = patch + BigInt(1);
  if (next > BigInt("18446744073709551615")) throw new Error(`Cannot bump patch version ${version} any further.`);
  return `${major}.${minor}.${next}`;
}

export function matchingDictionary({ method, dictionary }: Draft) {
  return dictionary && dictionary.language.tag.toLowerCase() === method.language.tag.toLowerCase() &&
    dictionary.language.script.toLowerCase() === method.language.script.toLowerCase() ? dictionary : undefined;
}

export function makeResources(draft: Draft, source: SchemePack | undefined, rules: string, words: string) {
  const { layout, method } = draft;
  const previous = matchingDictionary(draft);
  const dictionary: DictionaryPack | undefined = words.trim() ? {
    format_version: 1,
    language: method.language,
    resource: {
      id: `${method.resource.id}.dictionary.${method.language.tag}`,
      kind: "dictionary",
      version: method.resource.version,
      engine: method.resource.engine,
      license: "LicenseRef-Unspecified",
      attribution: "User-provided word list",
    },
    ...previous,
    dictionary: { ...previous?.dictionary, words: previous && words === formatWords(previous) ? previous.dictionary.words : parseWords(words) },
  } : undefined;
  // Reopened layout and scheme hashes describe the old content, not the mutable draft.
  // Use local references for preview; buildBundle computes fresh hashes for export.
  function draftId(kind: string) {
    let id = `custom.${kind}.draft`;
    while (id === method.resource.id || id === dictionary?.resource.id) id += ".draft";
    return id;
  }
  const draftLayout = { ...layout, resource: { ...layout.resource, id: draftId("layout") } };
  const scheme = source && { ...source, resource: { ...source.resource, id: draftId("transliteration") }, schema: parseEditorJson(rules) };
  const input: MethodPack = {
    ...method,
    input_method: {
      ...method.input_method,
      layout: draftLayout.resource.id,
      transliteration: scheme?.resource.id ?? (method.input_method.transliteration === null ? null : undefined),
      dictionary: dictionary?.resource.id ?? (method.input_method.dictionary === null ? null : undefined),
    },
  };
  return [draftLayout, ...(scheme ? [scheme] : []), ...(dictionary ? [dictionary] : []), input];
}

function parseWords(text: string): Record<string, number> {
  const words = new Map<string, number>();
  text.split(/\r?\n/).forEach((line, index) => {
    if (!line.trim()) return;
    const [raw, count = "1", ...rest] = line.trim().split(/\s+/u);
    const word = raw.normalize("NFC");
    const value = Number(count);
    if (rest.length || !/^\d+$/.test(count) || !Number.isSafeInteger(value) || value < 1) {
      throw new Error(`Word list, line ${index + 1}: enter one word and an optional positive whole count.`);
    }
    if (words.has(word)) throw new Error(`Word list, line ${index + 1}: ${word} is listed twice.`);
    words.set(word, value);
  });
  return Object.fromEntries(words);
}

export async function fetchPack<T>(id: string, signal: AbortSignal): Promise<T> {
  const response = await fetch(`/packs/${id}.json`, { signal });
  if (!response.ok) throw new Error(`Could not load ${id} (${response.status}).`);
  return response.json();
}

export function createLayout(source: LayoutPack, programming: boolean): LayoutPack {
  const pack = structuredClone(source);
  pack.resource.id = "custom.layout.draft";
  pack.layout.name = programming ? "Programming QWERTY" : "Custom QWERTY";
  if (programming) {
    const bottom = pack.layout.pages[0].rows.at(-1)!;
    const symbols = bottom.keys.find((key) => key.action === "symbols");
    if (symbols) Object.assign(symbols, { label: "Code", action: "page", target: "code" });
    pack.layout.pages.push({ id: "code", rows: [
      { keys: ["=>", "->", "==", "!=", "<=", ">="].map((output) => ({ output })) },
      { keys: ["()", "[]", "{}", "/*", "*/", "//"].map((output) => ({ output })) },
      { keys: [{ label: "ABC", action: "page", target: "main", width: 2 }, { action: "space", width: 4 }, { label: "⌫", action: "delete", width: 2 }] },
    ] });
  }
  return pack;
}

export function createMethod(source: MethodPack, layout: LayoutPack): MethodPack {
  return {
    ...source,
    resource: { ...source.resource, id: `custom.method.${crypto.randomUUID()}` },
    input_method: { name: layout.layout.name, short_label: source.input_method.short_label, layout: layout.resource.id },
  };
}

export const actionLabels: Record<KeyAction, string> = {
  shift: "Shift", delete: "Delete", enter: "Enter", space: "Space", page: "Go to page",
  symbols: "System symbols", next_input_method: "Next input method",
};

export function keyLabel(key: Key): string {
  return key.label || key.output || (key.action ? actionLabels[key.action] : "Empty");
}

export function errorMessage(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}
