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

export type Appearance = "light" | "dark";

export type ThemeTokens = {
  colors: Record<string, number>;
  dimensions: Record<string, number>;
  background?: { image: string; brightness: number } | null;
};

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
  input_method?: {
    name: string;
    short_label?: string | null;
    layout: string;
    transliteration?: string | null;
    dictionary?: string | null;
    [key: string]: unknown;
  };
  dictionary?: unknown;
  theme?: { appearance: Appearance };
};

export type LayoutPack = {
  manifest: Manifest;
  layout: {
    name: string;
    input: "latin" | "direct";
    role?: string;
    pages: LayoutPage[];
    composition?: { consonants?: string[]; transforms?: { from: string; to: string }[][] };
    [key: string]: unknown;
  };
};

export type SchemePack = { manifest: Manifest; schema: unknown };
export type DictionaryPack = { manifest: Manifest; words: Record<string, number> };
export type ThemeDraft = { manifest: Manifest; theme: ThemeTokens };
export type MethodPack = Manifest & { input_method: NonNullable<Manifest["input_method"]> };

/** The editor's draft: the method and its layout; rules and words are edited as text. */
export type Draft = {
  layout: LayoutPack;
  method: MethodPack;
  dictionary?: DictionaryPack;
};

export type ExportOptions = {
  fileName: string;
  includeLayout: boolean;
  includeScheme: boolean;
  includeDictionary: boolean;
  includeThemes: boolean;
};

export const maxBundleBytes = 32 * 1024 * 1024;
const unspecified = {
  license: "LicenseRef-Unspecified",
  attribution: "User-provided",
  engine: { abi: 1 },
  format_version: 2,
};

/** Draft from the JSON the core returns for a file of packs (see core/src/authoring.rs). */
export function readEditorDraft(json: string) {
  const opened = JSON.parse(json) as {
    method: MethodPack;
    layout: LayoutPack;
    scheme?: SchemePack;
    dictionary?: DictionaryPack;
    themes?: ThemeDraft[];
  };
  return {
    draft: { method: opened.method, layout: opened.layout, dictionary: opened.dictionary },
    scheme: opened.scheme,
    words: opened.dictionary ? formatWords(opened.dictionary) : "",
    themes: opened.themes ?? [],
  };
}

function formatWords(dictionary: DictionaryPack): string {
  return Object.entries(dictionary.words)
    .sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]))
    .map(([word, count]) => `${word}\t${count}`)
    .join("\n");
}

export function bumpPatch(version: string): string {
  const [major, minor, patch] = version.split("-", 1)[0].split(".").map((part) => BigInt(part));
  const next = patch + BigInt(1);
  if (next > BigInt("18446744073709551615")) throw new Error(`Cannot bump patch version ${version} any further.`);
  return `${major}.${minor}.${next}`;
}

export function matchingDictionary({ method, dictionary }: Draft) {
  return dictionary &&
    dictionary.manifest.language?.toLowerCase() === method.language?.toLowerCase() &&
    dictionary.manifest.script?.toLowerCase() === method.script?.toLowerCase()
    ? dictionary
    : undefined;
}

/**
 * The draft JSON the core turns into packs (CLDR layout XML, scheme JSON, AOSP combined words,
 * DTCG theme tokens.json, manifests with hashes).
 */
export function makeDraft(
  draft: Draft,
  source: SchemePack | undefined,
  rules: string,
  words: string,
  themes: ThemeDraft[] = [],
  include: { scheme?: boolean; dictionary?: boolean; themes?: boolean } = {}
) {
  const { layout, method } = draft;
  const wantScheme = include.scheme ?? true;
  const wantDictionary = include.dictionary ?? true;
  const wantThemes = include.themes ?? true;

  const previous = matchingDictionary(draft);
  const dictionary: DictionaryPack | undefined = wantDictionary && words.trim()
    ? {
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
      }
    : undefined;
  const scheme = wantScheme && source
    ? {
        manifest: { ...source.manifest, language: method.language, script: method.script },
        schema: parseEditorJson(rules),
      }
    : undefined;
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
  const includedThemes = wantThemes ? themes : [];
  return {
    method: input,
    layout: { ...layout, manifest: { ...layout.manifest, name: layout.layout.name } },
    ...(scheme ? { scheme } : {}),
    ...(dictionary ? { dictionary } : {}),
    ...(includedThemes.length ? { themes: includedThemes } : {}),
  };
}

export function parseWords(text: string): Record<string, number> {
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
    manifest: {
      ...unspecified,
      id: `${methodId}.transliteration`,
      kind: "transliteration",
      version: "1.0.0",
      name: `${language} transliteration`,
      language,
      script,
    },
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
    layout.pages.push({
      id: "code",
      rows: [
        { keys: ["=>", "->", "==", "!=", "<=", ">="].map((output) => ({ output })) },
        { keys: ["()", "[]", "{}", "/*", "*/", "//"].map((output) => ({ output })) },
        {
          keys: [
            { label: "ABC", action: "page", target: layout.pages[0].id, width: 2 },
            { action: "space", width: 4 },
            { label: "⌫", action: "delete", width: 2 },
          ],
        },
      ],
    });
  }
  return {
    manifest: {
      ...unspecified,
      id: `${methodId}.layout`,
      kind: "keyboard_layout",
      version: "1.0.0",
      name: layout.name,
    },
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
    input_method: {
      name: layout.layout.name,
      short_label: source.input_method.short_label,
      layout: layout.manifest.id,
    },
  };
}

export function createThemeDraft(
  appearance: Appearance,
  name: string,
  base?: ThemeTokens
): ThemeDraft {
  const id = `custom.${crypto.randomUUID()}.theme.${appearance}`;
  const isDark = appearance === "dark";
  const fallbackColors: Record<string, number> = isDark
    ? {
        "md.sys.color.surface-container": 0xff121212,
        "md.sys.color.primary": 0xffffffff,
        "md.sys.color.on-primary": 0xff000000,
        "md.sys.color.secondary": 0xffcccccc,
        "md.sys.color.on-surface": 0xf2ffffff,
        "md.sys.color.on-surface-variant": 0xb2ffffff,
        "md.sys.color.outline": 0x33ffffff,
        "md.sys.color.shadow": 0x40000000,
        "keyboard.separator": 0x22ffffff,
        "keyboard.key.normal": 0xff262626,
        "keyboard.key.functional": 0xff1a1a1a,
        "keyboard.key.action": 0xffffffff,
        "keyboard.key.normal-pressed": 0xff383838,
        "keyboard.key.functional-pressed": 0xff2b2b2b,
        "keyboard.key.action-pressed": 0xffdcdcdc,
        "keyboard.text.hint": 0x80ffffff,
        "keyboard.text.on-pressed": 0xffffffff,
      }
    : {
        "md.sys.color.surface-container": 0xfff0f0f0,
        "md.sys.color.primary": 0xff000000,
        "md.sys.color.on-primary": 0xffffffff,
        "md.sys.color.secondary": 0xff444444,
        "md.sys.color.on-surface": 0xff111111,
        "md.sys.color.on-surface-variant": 0xff555555,
        "md.sys.color.outline": 0x26000000,
        "md.sys.color.shadow": 0x26000000,
        "keyboard.separator": 0x1a000000,
        "keyboard.key.normal": 0xffffffff,
        "keyboard.key.functional": 0xffe0e0e0,
        "keyboard.key.action": 0xff000000,
        "keyboard.key.normal-pressed": 0xffebebeb,
        "keyboard.key.functional-pressed": 0xffd0d0d0,
        "keyboard.key.action-pressed": 0xff222222,
        "keyboard.text.hint": 0x80000000,
        "keyboard.text.on-pressed": 0xff000000,
      };
  const colors = base ? { ...fallbackColors, ...base.colors } : fallbackColors;
  const dimensions: Record<string, number> = {
    "keyboard.key.radius": 6,
    "keyboard.key.gap": 4,
    "keyboard.border.width": 1,
    "keyboard.text.size": 16,
    ...(base?.dimensions ?? {}),
  };
  return {
    manifest: {
      ...unspecified,
      id,
      kind: "theme",
      version: "1.0.0",
      name,
      theme: { appearance },
    },
    theme: { colors, dimensions, background: base?.background ?? null },
  };
}

export function argbToHex(argb: number): string {
  const r = (argb >>> 16) & 0xff;
  const g = (argb >>> 8) & 0xff;
  const b = argb & 0xff;
  return `#${r.toString(16).padStart(2, "0")}${g.toString(16).padStart(2, "0")}${b.toString(16).padStart(2, "0")}`;
}

export function hexToArgb(hex: string, existingArgb = 0xff000000): number | null {
  const clean = hex.trim().replace(/^#/, "");
  if (!/^[0-9a-fA-F]{6}$/.test(clean)) return null;
  const alpha = (existingArgb >>> 24) & 0xff || 0xff;
  const rgb = parseInt(clean, 16);
  return ((alpha << 24) | rgb) >>> 0;
}

export function argbToCss(argb: number | undefined, fallback = "#000000"): string {
  if (argb === undefined) return fallback;
  const a = ((argb >>> 24) & 0xff) / 255;
  const r = (argb >>> 16) & 0xff;
  const g = (argb >>> 8) & 0xff;
  const b = argb & 0xff;
  return a >= 0.996 ? `rgb(${r}, ${g}, ${b})` : `rgba(${r}, ${g}, ${b}, ${a.toFixed(2)})`;
}

/** Detect overlapping Latin inputs mapped to multiple script outputs in transliteration rules. */
export function findRuleOverlaps(rulesText: string): string[] {
  if (!rulesText.trim()) return [];
  try {
    const parsed = parseEditorJson<Record<string, unknown>>(rulesText);
    const seen = new Map<string, string[]>();
    for (const section of ["consonants", "vowels", "vowel_marks", "digits", "punctuation"]) {
      const table = parsed[section];
      if (!table || typeof table !== "object" || Array.isArray(table)) continue;
      for (const [output, inputs] of Object.entries(table as Record<string, unknown>)) {
        if (!Array.isArray(inputs)) continue;
        for (const item of inputs) {
          if (typeof item !== "string" || !item) continue;
          const list = seen.get(item) ?? [];
          if (!list.includes(`${section}:${output}`)) list.push(`${section}:${output}`);
          seen.set(item, list);
        }
      }
    }
    const warnings: string[] = [];
    for (const [typed, targets] of seen.entries()) {
      if (targets.length > 1) {
        const outputs = targets.map((t) => t.split(":")[1]);
        const uniqueOutputs = Array.from(new Set(outputs));
        if (uniqueOutputs.length > 1) {
          warnings.push(`Input "${typed}" maps to multiple outputs (${uniqueOutputs.join(", ")}).`);
        }
      }
    }
    return warnings.slice(0, 8);
  } catch {
    return [];
  }
}

export const actionLabels: Record<KeyAction, string> = {
  shift: "Shift",
  delete: "Delete",
  enter: "Enter",
  space: "Space",
  page: "Go to page",
  symbols: "System symbols",
  next_input_method: "Next input method",
};

export function keyLabel(key: Key): string {
  return key.label || key.output || (key.action ? actionLabels[key.action] : "Empty");
}

export function errorMessage(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}
