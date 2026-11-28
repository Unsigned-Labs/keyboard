import { useEffect, useRef, useState } from "react";
import { Field, field, panel, secondary } from "./editor-ui";
import { errorMessage, type SchemePack } from "./model";

export const schemeOptions = { as: "Assamese", bn: "Bangla", hi: "Hindi" } as const;
export type SchemeChoice = keyof typeof schemeOptions | "" | "opened";

export function LanguageEditor({ choice, choose, scheme, languageName, rules, setRules, words, setWords, loading, error }: {
  choice: SchemeChoice;
  choose: (choice: SchemeChoice) => void;
  scheme?: SchemePack;
  languageName: string;
  rules: string;
  setRules: (text: string) => void;
  words: string;
  setWords: (text: string) => void;
  loading: boolean;
  error: string;
}) {
  const [importStatus, setImportStatus] = useState<{ text: string; error?: boolean }>();
  const revision = useRef(0);
  useEffect(() => () => { revision.current += 1; }, []);

  async function importWords(file: File) {
    const request = ++revision.current;
    try {
      if (file.size > 1024 * 1024) throw new Error("Use a word list under 1 MiB.");
      const text = new TextDecoder("utf-8", { fatal: true }).decode(await file.arrayBuffer());
      if (request !== revision.current) return;
      setWords(text);
      setImportStatus({ text: `Loaded ${file.name}.` });
    } catch (error) {
      if (request !== revision.current) return;
      setImportStatus({ error: true, text: `Word list not imported: ${errorMessage(error)}` });
    }
  }

  return <section className={`${panel} space-y-4`} aria-labelledby="language-heading">
    <div>
      <h2 id="language-heading" className="text-lg font-semibold">Language rules</h2>
      <p className={secondary}>Add phonetic conversion, a dictionary, or both.</p>
    </div>
    <div className="grid gap-5 md:grid-cols-2">
      <div className="space-y-3">
        <Field label="Transliteration starter"><select className={field} value={choice} onChange={(event) => {
          const next = event.target.value as SchemeChoice;
          if ((words.trim() || (scheme && rules !== JSON.stringify(scheme.schema, null, 2))) && !window.confirm("Changing the language replaces the current rules and word list. Continue?")) return;
          revision.current += 1;
          setImportStatus(undefined);
          setWords("");
          choose(next);
        }}><option value="">None · no transliteration</option>{choice === "opened" && <option value="opened">Opened rules · {scheme?.language.name}</option>}{Object.entries(schemeOptions).map(([id, name]) => <option key={id} value={id}>{name}</option>)}</select></Field>
        {loading && <p role="status" className={secondary}>Loading rules…</p>}
        {error && <p role="alert" className="text-sm">{error}</p>}
        {scheme && <>
          <Field label="Rules JSON"><textarea className={`${field} h-48 font-mono`} value={rules} onChange={(event) => setRules(event.target.value)} spellCheck={false} /></Field>
          <p className={secondary}>Most sections map script output to a list of Latin inputs. Keep the starter’s JSON structure.</p>
        </>}
      </div>
      <div className="space-y-3">
        <Field label="Word list"><textarea className={`${field} h-48 font-mono`} value={words} onChange={(event) => {
          revision.current += 1;
          setImportStatus(undefined);
          setWords(event.target.value);
        }} spellCheck={false} aria-describedby="word-format" /></Field>
        <p id="word-format" className={secondary}>One word per line, with an optional count separated by a space or tab. Words should be in {languageName}. Leave blank to omit the dictionary.</p>
        <Field label="Import word list"><input className={`${field} file:mr-2 file:rounded file:border file:border-current file:bg-transparent file:px-2 file:text-current`} type="file" accept=".txt,.tsv,text/plain,text/tab-separated-values" onChange={(event) => {
          const file = event.target.files?.[0];
          event.target.value = "";
          if (file) void importWords(file);
        }} /></Field>
        {importStatus && <p className={secondary} role={importStatus.error ? "alert" : "status"}>{importStatus.text}</p>}
      </div>
    </div>
  </section>;
}
