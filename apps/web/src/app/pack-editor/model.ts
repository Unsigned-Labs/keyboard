import { parseEditorJson } from "./strict-json";

export const keyActions = ["shift", "delete", "enter", "space", "page", "symbols", "next_input_method"] as const;
export type KeyAction = (typeof keyActions)[number];
/** A key of the layout projection (core: unsigned_resource_format::layout::LayoutKey). */
export type Key = {
  label?: string | null;
  output?: string | null;
  shift?: { label: string; output: string } | null;
  width?: number;
  action?: KeyAction | null;
  target?: string | null;
  long_press?: string[];
  after_consonant?: string | null;
};
export type Row = { keys: Key[]; offset?: number };
export type LayoutPage = { id: string; rows: Row[] };

type Requirement = { id: string; version: string; optional?: boolean };
/** pack.json (core: unsigned_resource_format::Manifest). */
export type Manifest = {
  format_version: number;
  id: string;
  kind: string;
  version: string;
  name: string;
  language?: string;
  script?: string;
  license: string;
  attribution?: string;
  engine: { abi: number };
  requires?: Requirement[];
  files?: unknown[];
  layout?: unknown;
  input_method?: { name: string; short_label?: string | null; layout: string; transliteration?: string | null; dictionary?: string | null; [key: string]: unknown };
  dictionary?: unknown;
};
export type LayoutPack = {
  manifest: Manifest;
  layout: { name: string; input: "latin" | "direct"; role?: string; pages: LayoutPage[]; composition?: { consonants?: string[]; transforms?: { from: string; to: string }[][] }; [key: string]: unknown };
};
export type SchemePack = { manifest: Manifest; schema: unknown };
export type DictionaryPack = { manifest: Manifest; words: Record<string, number> };
export type MethodPack = Manifest & { input_method: NonNullable<Manifest["input_method"]> };
/** The editor's draft: the method and its layout; rules and words are edited as text. */
export type Draft = { layout: LayoutPack; method: MethodPack; dictionary?: DictionaryPack };

export const maxBundleBytes = 32 * 1024 * 1024;
const unspecified = { license: "LicenseRef-Unspecified", attribution: "User-provided", engine: { abi: 1 }, format_version: 2 };

/** Draft from the JSON the core returns for a file of packs (see core/src/authoring.rs). */
export function readEditorDraft(json: string) {
  const opened = JSON.parse(json) as { method: MethodPack; layout: LayoutPack; scheme?: SchemePack; dictionary?: DictionaryPack };
  return {
    draft: { method: opened.method, layout: opened.layout, dictionary: opened.dictionary },
    scheme: opened.scheme,
    words: opened.dictionary ? formatWords(opened.dictionary) : "",
  };
}

function formatWords(dictionary: DictionaryPack): string {
  return Object.entries(dictionary.words).sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]))
    .map(([word, count]) => `${word}\t${count}`).join("\n");
}

export function bumpPatch(version: string): string {
  const [major, minor, patch] = version.split("-", 1)[0].split(".").map((part) => BigInt(part));
  const next = patch + BigInt(1);
  if (next > BigInt("18446744073709551615")) throw new Error(`Cannot bump patch version ${version} any further.`);
  return `${major}.${minor}.${next}`;
}

export function matchingDictionary({ method, dictionary }: Draft) {
  return dictionary && dictionary.manifest.language?.toLowerCase() === method.language?.toLowerCase() &&
    dictionary.manifest.script?.toLowerCase() === method.script?.toLowerCase() ? dictionary : undefined;
}

/**
 * The draft JSON the core turns into packs (CLDR layout XML, scheme JSON, AOSP combined words,
 * manifests with hashes): ids of new parts derive from the method id, references and
 * requirements follow what the draft has.
 */
export function makeDraft(draft: Draft, source: SchemePack | undefined, rules: string, words: string) {
  const { layout, method } = draft;
  const previous = matchingDictionary(draft);
  const dictionary: DictionaryPack | undefined = words.trim() ? {
    manifest: previous?.manifest ?? {
      ...unspecified,
      id: `${method.id}.dictionary`,
      kind: "dictionary",
      version: method.version,
      name: `${method.input_method.name} words`,
      language: method.language,
      script: method.script,
      attribution: "User-provided word list",
    },
    words: parseWords(words),
  } : undefined;
  const scheme = source && { manifest: { ...source.manifest, language: method.language, script: method.script }, schema: parseEditorJson(rules) };
  const requires: Requirement[] = [{ id: layout.manifest.id, version: `^${layout.manifest.version}` }];
  if (scheme) requires.push({ id: scheme.manifest.id, version: `^${scheme.manifest.version}` });
  if (dictionary) requires.push({ id: dictionary.manifest.id, version: `^${dictionary.manifest.version}`, optional: true });
  const input: MethodPack = {
    ...method,
    requires,
    input_method: {
      ...method.input_method,
      layout: layout.manifest.id,
      transliteration: scheme?.manifest.id,
      dictionary: dictionary?.manifest.id,
    },
  };
  return { method: input, layout: { ...layout, manifest: { ...layout.manifest, name: layout.layout.name } }, ...(scheme ? { scheme } : {}), ...(dictionary ? { dictionary } : {}) };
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

/** A new scheme part from a bundled scheme (its rules, the language's tag and script). */
export function schemeFrom(methodId: string, language: string, script: string, schema: unknown): SchemePack {
  return {
    manifest: { ...unspecified, id: `${methodId}.transliteration`, kind: "transliteration", version: "1.0.0", name: `${language} transliteration`, language, script },
    schema,
  };
}

export function createLayout(methodId: string, source: LayoutPack["layout"], programming: boolean): LayoutPack {
  const layout = structuredClone(source);
  delete layout.digits;
  layout.name = programming ? "Programming QWERTY" : "Custom QWERTY";
  if (programming) {
    const bottom = layout.pages[0].rows.at(-1)!;
    const symbols = bottom.keys.find((key) => key.action === "symbols");
    if (symbols) Object.assign(symbols, { label: "Code", action: "page", target: "code" });
    layout.pages.push({ id: "code", rows: [
      { keys: ["=>", "->", "==", "!=", "<=", ">="].map((output) => ({ output })) },
      { keys: ["()", "[]", "{}", "/*", "*/", "//"].map((output) => ({ output })) },
      { keys: [{ label: "ABC", action: "page", target: layout.pages[0].id, width: 2 }, { action: "space", width: 4 }, { label: "⌫", action: "delete", width: 2 }] },
    ] });
  }
  return {
    manifest: { ...unspecified, id: `${methodId}.layout`, kind: "keyboard_layout", version: "1.0.0", name: layout.name },
    layout,
  };
}

export function createMethod(source: MethodPack, layout: LayoutPack): MethodPack {
  const id = `custom.${crypto.randomUUID()}.input`;
  return {
    ...unspecified,
    id,
    kind: "input_method",
    version: "1.0.0",
    name: layout.layout.name,
    language: source.language,
    script: source.script,
    input_method: { name: layout.layout.name, short_label: source.input_method.short_label, layout: layout.manifest.id },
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
