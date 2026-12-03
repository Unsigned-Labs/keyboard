// Check the original JSON tokens before JSON.parse can overwrite keys or round integers.
// Strings are decoded independently for key comparison; object and number values are
// not passed to JSON.parse until the entire input has passed these checks.
export function parseEditorJson<T>(text: string): T {
  const token = /[\t\n\r ]*([{}\[\],:]|"(?:[^"\\\u0000-\u001f]|\\(?:["\\/bfnrt]|u[0-9a-fA-F]{4}))*"|true|false|null|-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?)/y;
  let offset = 0;
  let current: string | undefined;
  function advance() {
    token.lastIndex = offset;
    const match = token.exec(text);
    current = match?.[1];
    if (match) offset = token.lastIndex;
  }
  function invalid(): never {
    throw new Error(`Invalid JSON near character ${offset + 1}.`);
  }
  function take(value: string) {
    if (current !== value) return false;
    advance();
    return true;
  }
  function readValue(depth: number) {
    if (depth > 128) throw new Error("JSON is nested too deeply.");
    if (take("{")) {
      const keys = new Set<string>();
      if (take("}")) return;
      do {
        if (!current?.startsWith('"')) invalid();
        const key = JSON.parse(current) as string;
        if (keys.has(key)) throw new Error(`Duplicate JSON member ${JSON.stringify(key)}.`);
        keys.add(key);
        advance();
        if (!take(":")) invalid();
        readValue(depth + 1);
      } while (take(","));
      if (!take("}")) invalid();
      return;
    }
    if (take("[")) {
      if (take("]")) return;
      do { readValue(depth + 1); } while (take(","));
      if (!take("]")) invalid();
      return;
    }
    if (!current || /^[}\],:]$/.test(current)) invalid();
    if (/^[-0-9]/.test(current)) {
      const value = Number(current);
      if (!Number.isFinite(value) || Math.abs(value) > Number.MAX_SAFE_INTEGER) {
        throw new Error(`Unsafe integer or out-of-range number: ${current}.`);
      }
    }
    advance();
  }

  advance();
  readValue(0);
  if (current || /[^\t\n\r ]/.test(text.slice(offset))) invalid();
  return JSON.parse(text) as T;
}
