import { actionLabels, keyActions, keyLabel, type Key, type KeyAction, type LayoutPage, type LayoutPack } from "./model";
import { Button, Field, field, panel, secondary } from "./editor-ui";

export type Selection = { row: number; key: number };
const keyStyle = "min-h-11 min-w-0 truncate rounded-md border border-foreground/30 bg-background px-1 font-mono text-sm grayscale hover:border-foreground focus-visible:outline focus-visible:outline-2 focus-visible:outline-current disabled:opacity-50";
const widthOf = (key: Key) => key.width && key.width > 0 ? key.width : 1;

export function LayoutEditor({ pages, page, selection, setSelection, setPage, edit, replaceKey }: {
  pages: LayoutPage[];
  page: LayoutPage;
  selection: Selection;
  setSelection: (value: Selection) => void;
  setPage: (value: string) => void;
  edit: (change: (pages: LayoutPage[], page: LayoutPage) => void) => void;
  replaceKey: (key: Key) => void;
}) {
  const row = page.rows[selection.row];
  const key = row.keys[selection.key];
  function addPage() {
    let n = 2;
    while (pages.some((item) => item.id === `page-${n}`)) n += 1;
    const id = `page-${n}`;
    edit((all) => all.push({ id, rows: [{ keys: [{ label: "ABC", action: "page", target: all[0].id }] }] }));
    setPage(id);
  }

  function removePage() {
    edit((all) => {
      all.splice(all.findIndex((item) => item.id === page.id), 1);
      for (const item of all) for (const row of item.rows) for (const key of row.keys) {
        if (key.action === "page" && key.target === page.id) key.target = all[0].id;
      }
    });
    setPage(pages[0].id);
  }

  function moveRow(direction: -1 | 1) {
    const destination = selection.row + direction;
    edit((_, item) => {
      const [moved] = item.rows.splice(selection.row, 1);
      item.rows.splice(destination, 0, moved);
    });
    setSelection({ ...selection, row: destination });
  }

  return <>
    <section className={panel} aria-labelledby="layout-heading">
      <h2 id="layout-heading" className="text-lg font-semibold">Keyboard layout</h2>
      <p className={secondary}>Select a key to edit it. Use the preview to try what it types.</p>
      <div className="my-4 flex flex-wrap gap-2" aria-label="Layout pages">
        {pages.map((item) => <Button key={item.id} variant={page.id === item.id ? "secondary" : "outline"} aria-pressed={page.id === item.id} onClick={() => setPage(item.id)}>{item.id}</Button>)}
        <Button variant="outline" onClick={addPage}>Add page</Button>
        {page.id !== pages[0].id && <Button variant="ghost" onClick={removePage}>Remove page</Button>}
      </div>
      <div className="space-y-2" aria-label="Editable key rows">
        {page.rows.map((row, r) => <div key={r} className="flex gap-1" style={{ paddingInlineStart: `${(row.offset || 0) * 3}%` }}>
          {row.keys.map((key, k) => <button key={k} type="button" className={`${keyStyle} aria-pressed:border-foreground aria-pressed:font-bold aria-pressed:underline`} style={{ flex: widthOf(key) }} aria-label={`Edit row ${r + 1} key ${k + 1}: ${keyLabel(key)}`} aria-pressed={r === selection.row && k === selection.key} onClick={() => setSelection({ row: r, key: k })}>{keyLabel(key)}</button>)}
        </div>)}
      </div>
      <div className="mt-4 flex flex-wrap gap-2">
        <Button variant="outline" onClick={() => {
          edit((_, item) => item.rows[selection.row].keys.push({ output: "?" }));
          setSelection({ row: selection.row, key: row.keys.length });
        }}>Add key to row {selection.row + 1}</Button>
        <Button variant="outline" onClick={() => {
          edit((_, item) => item.rows.push({ keys: [{ output: "?" }] }));
          setSelection({ row: page.rows.length, key: 0 });
        }}>Add row</Button>
      </div>
    </section>
    <section className={panel} aria-labelledby="key-heading">
      <h2 id="key-heading" className="text-lg font-semibold">Row {selection.row + 1} · Key {selection.key + 1}</h2>
      <div className="mt-3 grid gap-3 sm:grid-cols-2 lg:grid-cols-1 xl:grid-cols-2">
        <Field label="Key label"><input className={field} value={key.label ?? ""} placeholder={key.output || undefined} onChange={(event) => replaceKey({ ...key, label: event.target.value || undefined })} /></Field>
        <Field label="Key action"><select className={field} value={key.action ?? ""} onChange={(event) => {
          const action = (event.target.value || undefined) as KeyAction | undefined;
          replaceKey({ ...key, action, target: action === "page" ? pages[0].id : undefined, label: key.label || (action ? actionLabels[action] : undefined) });
        }}><option value="">Type text</option>{keyActions.map((action) => <option key={action} value={action}>{actionLabels[action]}</option>)}</select></Field>
        {!key.action && <Field label="Key output"><input className={`${field} font-mono`} value={key.output ?? ""} onChange={(event) => replaceKey({ ...key, output: event.target.value })} /></Field>}
        {key.action === "page" && <Field label="Target page"><select className={field} value={key.target ?? ""} onChange={(event) => replaceKey({ ...key, target: event.target.value })}>{pages.map((item) => <option key={item.id}>{item.id}</option>)}</select></Field>}
        <Field label="Key width"><input className={field} type="number" min="0.25" max="10" step="any" value={key.width ?? 1} onChange={(event) => replaceKey({ ...key, width: event.target.value === "" ? undefined : Number(event.target.value) })} /></Field>
      </div>
      <div className="mt-4 flex flex-wrap gap-2">
        <Button variant="outline" disabled={selection.key === 0} onClick={() => {
          edit((_, item) => {
            const keys = item.rows[selection.row].keys;
            const [moved] = keys.splice(selection.key, 1);
            keys.splice(selection.key - 1, 0, moved);
          });
          setSelection({ ...selection, key: selection.key - 1 });
        }}>Move key left</Button>
        <Button variant="outline" disabled={row.keys.length === 1} onClick={() => {
          edit((_, item) => item.rows[selection.row].keys.splice(selection.key, 1));
          setSelection({ ...selection, key: Math.min(selection.key, row.keys.length - 2) });
        }}>Remove key</Button>
        <Button variant="outline" disabled={selection.row === 0} onClick={() => moveRow(-1)}>Move row up</Button>
        <Button variant="outline" disabled={selection.row === page.rows.length - 1} onClick={() => moveRow(1)}>Move row down</Button>
        <Button variant="outline" disabled={page.rows.length === 1} onClick={() => {
          edit((_, item) => item.rows.splice(selection.row, 1));
          setSelection({ row: Math.min(selection.row, page.rows.length - 2), key: 0 });
        }}>Remove row</Button>
      </div>
    </section>
  </>;
}

export function PreviewKeys({ page, layout, shift, press }: { page: LayoutPage; layout: LayoutPack["layout"]; shift: boolean; press: (key: Key, output: string) => void }) {
  return <div aria-label="Preview keyboard" className="space-y-1.5">
    {page.rows.map((row, r) => <div key={r} className="flex gap-1" style={{ paddingInlineStart: `${(row.offset || 0) * 3}%` }}>
      {row.keys.map((key, k) => {
        const output = (shift ? key.shift?.output : undefined) ?? (shift && layout.input === "latin" && /^[a-z]$/.test(key.output ?? "") ? key.output!.toUpperCase() : key.output ?? "");
        const label = (shift ? key.shift?.label : undefined) ?? (key.label || output || keyLabel(key));
        return <button key={k} type="button" className={keyStyle} style={{ flex: widthOf(key) }} disabled={key.action === "symbols" || key.action === "next_input_method"} aria-label={`Type ${label}`} aria-pressed={key.action === "shift" ? shift : undefined} onClick={() => press(key, output)}>{label}</button>;
      })}
    </div>)}
  </div>;
}
