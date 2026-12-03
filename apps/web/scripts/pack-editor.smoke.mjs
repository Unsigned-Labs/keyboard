// Start the web app with pnpm dev or static server. Run with `node scripts/pack-editor.smoke.mjs`.
// Playwright is optional: set PLAYWRIGHT_MODULE to an installed playwright-core entry if needed.
// Downloads are ZIPs of standard packs; they are read back with the same WASM engine the site uses.
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import init, { openDraft, PackStore } from "@unsigned/transliterator-wasm";

await init({
  module_or_path: await readFile(new URL("../../../bindings/wasm/pkg/transliterator_wasm_bg.wasm", import.meta.url)),
});
const read = async (download) => JSON.parse(openDraft(new Uint8Array(await readFile(await download.path()))));

const { chromium } = await import(process.env.PLAYWRIGHT_MODULE || "playwright");
const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH });
const page = await browser.newPage({ acceptDownloads: true, viewport: { width: 1440, height: 900 } });
page.setDefaultTimeout(6000);
const failures = [];
page.on("pageerror", (error) => failures.push(error.message));

const base = process.env.WEB_URL || "http://localhost:3000";

try {
  // Confirm old /pack-editor returns 404 (no redirect)
  const oldRoute = await page.goto(`${base}/pack-editor`, { waitUntil: "domcontentloaded", timeout: 30000 });
  assert.equal(oldRoute.status(), 404, "/pack-editor must return 404 without redirect");

  const response = await page.goto(process.env.EDITOR_URL || `${base}/studio`, { waitUntil: "domcontentloaded", timeout: 30000 });
  assert.equal(response.status(), 200, "/studio route is available");
  await page.getByRole("heading", { name: "Pack Studio", exact: true }).waitFor();

  await page.getByLabel("Method name").fill("Smoke programmer");
  await page.getByRole("button", { name: "Edit row 1 key 1: q", exact: true }).click();
  await page.getByLabel("Key label").fill("Arrow");
  await page.getByLabel("Key output").fill("=>");

  // Exercise Undo & Redo
  await page.getByRole("button", { name: "Undo", exact: true }).click();
  assert.notEqual(await page.getByLabel("Key output").inputValue(), "=>");
  await page.getByRole("button", { name: "Redo", exact: true }).click();
  assert.equal(await page.getByLabel("Key output").inputValue(), "=>");
  console.log("Pack Studio: Undo/Redo verified");

  await page.getByRole("button", { name: "Type Arrow", exact: true }).click();
  assert.equal(await page.getByLabel("Preview input").inputValue(), "=>");

  // Invalid empty output blocks download
  await page.getByLabel("Key output").fill("");
  await page.getByRole("button", { name: "Download packs" }).first().click();
  await page.getByRole("alert").filter({ hasText: /Packs not downloaded/ }).waitFor();
  await page.getByLabel("Key output").fill("=>");

  const downloadPromise = page.waitForEvent("download");
  await page.getByRole("button", { name: "Download packs" }).first().click();
  const download = await downloadPromise;
  assert.equal(download.suggestedFilename(), "keyboard-pack.zip");
  const first = await read(download);
  assert.equal(first.layout.manifest.kind, "keyboard_layout");
  assert.equal(first.method.input_method.layout, first.layout.manifest.id);
  assert.equal(first.method.input_method.name, "Smoke programmer");
  assert.equal(first.layout.layout.pages[0].rows[0].keys[0].label, "Arrow");
  assert.equal(first.layout.layout.pages[0].rows[0].keys[0].output, "=>");
  console.log(`Pack Studio: downloaded ${download.suggestedFilename()} (CLDR layout + method)`);

  // Switch inspector to Rules & words
  await page.getByRole("tab", { name: "Rules & words" }).click();
  await page.getByLabel("Transliteration starter").selectOption("as");
  const rules = page.getByLabel("Rules JSON");
  await rules.waitFor();
  await page.getByLabel("Preview input").fill("k");
  await page.getByLabel("Preview output").getByText("ক", { exact: true }).first().waitFor();
  const schema = JSON.parse(await rules.inputValue());
  schema.consonants["ক"] = ["K"];
  schema.consonants["খ"].push("k");
  await rules.fill(JSON.stringify(schema));
  await page.getByLabel("Preview output").getByText("খ", { exact: true }).first().waitFor();

  for (const [raw, message] of [
    [JSON.stringify(schema).replace('"ক":["K"]', '"ক":["k"],"\\u0995":["K"]'), /duplicate JSON member/i],
    [JSON.stringify(schema).replace(/}$/, ',"editor_test":9007199254740993}'), /unsafe integer/i],
  ]) {
    await rules.fill(raw);
    await page.getByRole("region", { name: "Preview output" }).getByRole("alert").filter({ hasText: message }).waitFor();
    await page.getByRole("button", { name: "Download packs" }).first().click();
    await page.getByRole("alert").filter({ hasText: "Packs not downloaded" }).filter({ hasText: message }).waitFor();
  }
  await rules.fill(JSON.stringify(schema));

  await page.getByLabel("Import word list").setInputFiles({
    name: "words.txt",
    mimeType: "text/plain",
    buffer: Buffer.from("খ\t4\nক\n"),
  });
  await page.getByRole("status").filter({ hasText: "Loaded words.txt." }).waitFor();
  const wordList = page.getByRole("textbox", { name: "Word list", exact: true });
  assert.match(await wordList.inputValue(), /খ\t4/u);
  await wordList.fill("খ\t8\nক\n");

  // Navigate to Themes section (/studio/themes), edit theme name, verify preview and inclusion in export
  await page.getByRole("navigation", { name: "Studio sections" }).getByRole("link", { name: "Themes" }).click();
  await page.waitForURL(`${base}/studio/themes`);
  await page.getByRole("heading", { name: "Live theme preview" }).waitFor();
  await page.getByLabel("Theme name").fill("Monochrome Ink");

  // Navigate to Export section (/studio/export), check validation + ZIP download including theme
  await page.getByRole("navigation", { name: "Studio sections" }).getByRole("link", { name: "Export" }).click();
  await page.waitForURL(`${base}/studio/export`);
  await page.getByText(/All core format checks passed/).waitFor();
  const pending = page.waitForEvent("download");
  await page.getByRole("button", { name: "Download packs" }).first().click();
  const initialDownload = await pending;
  const initialPath = await initialDownload.path();
  const initialBytes = await readFile(initialPath);
  const phonetic = await read(initialDownload);
  assert.equal(phonetic.method.input_method.transliteration, phonetic.scheme.manifest.id);
  assert.equal(phonetic.method.input_method.dictionary, phonetic.dictionary.manifest.id);
  assert.equal(phonetic.method.language, "as");
  assert.deepEqual(phonetic.scheme.schema.consonants["খ"], schema.consonants["খ"]);
  assert.deepEqual(phonetic.dictionary.words, { "খ": 8, "ক": 1 });
  assert.ok(phonetic.themes.length >= 1, "exported bundle must include edited DTCG themes");
  assert.equal(phonetic.themes[0].manifest.name, "Monochrome Ink");
  const check = new PackStore();
  check.import(new Uint8Array(initialBytes), true);
  assert.equal(check.convert(phonetic.method.id, "k"), "খ");
  console.log("Pack Studio: exported Assamese rules, AOSP dictionary, and DTCG themes as standard packs");

  // Reopen the downloaded ZIP on /studio and verify round-trip + version bump
  await page.goto(`${base}/studio`, { waitUntil: "domcontentloaded" });
  const openPacks = page.getByLabel("Open packs");
  await page.getByLabel("Method name").waitFor();
  await openPacks.and(page.locator(":enabled")).waitFor();
  const open = async (file) => {
    page.once("dialog", (dialog) => dialog.accept());
    await openPacks.setInputFiles(file);
  };
  await open(initialPath);
  await page.getByRole("status").filter({ hasText: /Opened .* IDs preserved/ }).waitFor();
  assert.equal(await page.getByLabel("Method name").inputValue(), phonetic.method.input_method.name);

  await page.getByRole("button", { name: "Bump version" }).click();
  const updatedEvent = page.waitForEvent("download");
  await page.getByRole("button", { name: "Download packs" }).first().click();
  const updatedDownload = await updatedEvent;
  const updated = await read(updatedDownload);
  assert.equal(updated.method.id, phonetic.method.id);
  assert.equal(updated.method.version, "1.0.1");
  console.log("Pack Studio: reopened ZIP and exported versioned update with stable IDs");

  // Responsive check at 390px mobile viewport
  await page.setViewportSize({ width: 390, height: 844 });
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true, "mobile layout fits the viewport");
  assert.deepEqual(failures, []);
} finally {
  await browser.close();
}
