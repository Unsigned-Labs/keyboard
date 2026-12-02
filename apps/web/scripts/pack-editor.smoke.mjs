// Start the web app with pnpm dev. Run with `node scripts/pack-editor.smoke.mjs`.
// Playwright is optional: set PLAYWRIGHT_MODULE to an installed playwright-core entry if needed.
// Downloads are ZIPs of packs; they are read back with the same WASM engine the site uses.
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import init, { openDraft, PackStore } from "@unsigned/transliterator-wasm";

await init({ module_or_path: await readFile(new URL("../../../bindings/wasm/pkg/transliterator_wasm_bg.wasm", import.meta.url)) });
const read = async (download) => JSON.parse(openDraft(new Uint8Array(await readFile(await download.path()))));

const { chromium } = await import(process.env.PLAYWRIGHT_MODULE || "playwright");
const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH });
const page = await browser.newPage({ acceptDownloads: true, viewport: { width: 1440, height: 900 } });
page.setDefaultTimeout(5000);
const failures = [];
page.on("pageerror", (error) => failures.push(error.message));
try {
  const response = await page.goto(process.env.EDITOR_URL || "http://localhost:3000/pack-editor", { waitUntil: "domcontentloaded", timeout: 30000 });
  assert.equal(response.status(), 200, "pack editor route is available");
  await page.getByRole("heading", { name: "Pack editor", exact: true }).waitFor();
  await page.getByLabel("Method name").fill("Smoke programmer");
  await page.getByRole("button", { name: "Edit row 1 key 1: q", exact: true }).click();
  await page.getByLabel("Key label").fill("Arrow");
  await page.getByLabel("Key output").fill("=>");
  await page.getByRole("button", { name: "Type Arrow", exact: true }).click();
  assert.equal(await page.getByLabel("Preview input").inputValue(), "=>");
  await page.getByLabel("Key output").fill("");
  await page.getByRole("button", { name: "Download packs" }).click();
  await page.getByRole("alert").filter({ hasText: /Packs not downloaded/ }).waitFor();
  await page.getByLabel("Key output").fill("=>");
  const downloadPromise = page.waitForEvent("download");
  await page.getByRole("button", { name: "Download packs" }).click();
  const download = await downloadPromise;
  assert.equal(download.suggestedFilename(), "keyboard-pack.zip");
  const first = await read(download);
  assert.equal(first.layout.manifest.kind, "keyboard_layout");
  assert.equal(first.method.input_method.layout, first.layout.manifest.id);
  assert.equal(first.method.input_method.name, "Smoke programmer");
  assert.equal(first.layout.layout.pages[0].rows[0].keys[0].label, "Arrow");
  assert.equal(first.layout.layout.pages[0].rows[0].keys[0].output, "=>");
  console.log(`Pack editor: downloaded ${download.suggestedFilename()} (CLDR layout pack + method), edited key read back`);

  await page.getByLabel("Transliteration starter").selectOption("as");
  const rules = page.getByLabel("Rules JSON");
  await rules.waitFor();
  await page.getByLabel("Preview input").fill("k");
  await page.getByLabel("Preview output").getByText("ক", { exact: true }).waitFor();
  const schema = JSON.parse(await rules.inputValue());
  schema.consonants["ক"] = ["K"];
  schema.consonants["খ"].push("k");
  await rules.fill(JSON.stringify(schema));
  await page.getByLabel("Preview output").getByText("খ", { exact: true }).waitFor();

  for (const [raw, message] of [
    [JSON.stringify(schema).replace('"ক":["K"]', '"ক":["k"],"\\u0995":["K"]'), /duplicate JSON member/i],
    [JSON.stringify(schema).replace(/}$/, ',"editor_test":9007199254740993}'), /unsafe integer/i],
  ]) {
    await rules.fill(raw);
    await page.getByRole("region", { name: "Preview output" }).getByRole("alert").filter({ hasText: message }).waitFor();
    await page.getByRole("button", { name: "Download packs" }).click();
    await page.getByRole("alert").filter({ hasText: "Packs not downloaded" }).filter({ hasText: message }).waitFor();
  }
  await rules.fill(JSON.stringify(schema));

  await page.getByLabel("Import word list").setInputFiles({ name: "words.txt", mimeType: "text/plain", buffer: Buffer.from("খ\t4\nক\n") });
  await page.getByRole("status").filter({ hasText: "Loaded words.txt." }).waitFor();
  const wordList = page.getByRole("textbox", { name: "Word list", exact: true });
  assert.match(await wordList.inputValue(), /খ\t4/u);
  await wordList.fill("খ\t8\nক\n");
  const pending = page.waitForEvent("download");
  await page.getByRole("button", { name: "Download packs" }).click();
  const initialDownload = await pending;
  const initialPath = await initialDownload.path();
  const initialBytes = await readFile(initialPath);
  const phonetic = await read(initialDownload);
  assert.equal(phonetic.method.input_method.transliteration, phonetic.scheme.manifest.id);
  assert.equal(phonetic.method.input_method.dictionary, phonetic.dictionary.manifest.id);
  assert.equal(phonetic.method.language, "as");
  assert.deepEqual(phonetic.scheme.schema.consonants["খ"], schema.consonants["খ"]);
  assert.deepEqual(phonetic.dictionary.words, { "খ": 8, "ক": 1 });
  const check = new PackStore();
  check.import(new Uint8Array(initialBytes), true);
  assert.equal(check.convert(phonetic.method.id, "k"), "খ");
  console.log("Pack editor: exported Assamese rules and an AOSP word list as packs the engine imports");

  await page.reload({ waitUntil: "domcontentloaded" });
  const openPacks = page.getByLabel("Open packs");
  const methodName = page.getByLabel("Method name");
  await methodName.waitFor();
  await openPacks.and(page.locator(":enabled")).waitFor();
  assert.notEqual(await methodName.inputValue(), phonetic.method.input_method.name);
  const open = async (file) => {
    page.once("dialog", (dialog) => dialog.accept());
    await openPacks.setInputFiles(file);
  };
  const damaged = Buffer.from(initialBytes);
  damaged[Math.floor(damaged.length / 2)] ^= 0xff;
  for (const [raw, message] of [
    [damaged, /not a pack file|damaged|changed/i],
    [Buffer.from("{\"bundle_version\":1}"), /not a pack file/i],
  ]) {
    await open({ name: "broken.zip", mimeType: "application/zip", buffer: raw });
    await page.getByRole("alert").filter({ hasText: message }).waitFor();
    assert.notEqual(await methodName.inputValue(), phonetic.method.input_method.name, "a refused file leaves the draft intact");
  }
  await open(initialPath);
  await page.getByRole("status").filter({ hasText: /Opened .* IDs preserved/ }).waitFor();
  assert.equal(await methodName.inputValue(), phonetic.method.input_method.name);
  assert.deepEqual(JSON.parse(await rules.inputValue()).consonants["খ"], schema.consonants["খ"]);
  assert.match(await wordList.inputValue(), /খ\t8/u);

  async function exportPacks() {
    const event = page.waitForEvent("download");
    await page.getByRole("button", { name: "Download packs" }).click();
    const downloaded = await event;
    return { draft: await read(downloaded), downloaded };
  }
  assert.deepEqual((await exportPacks()).draft, phonetic, "reopening without edits round-trips the same packs");
  await methodName.fill("Smoke programmer updated");
  await page.getByLabel("Key output").fill("->");
  schema.consonants["খ"].push("zk");
  await rules.fill(JSON.stringify(schema));
  await page.getByLabel("Preview input").fill("zk");
  await page.getByLabel("Preview output").getByText("খ", { exact: true }).waitFor();
  await wordList.fill("খ\t19\nক\n");
  await page.getByRole("button", { name: "Bump version" }).click();
  const { draft: updated, downloaded: updatedDownload } = await exportPacks();
  assert.equal(updated.method.id, phonetic.method.id);
  assert.equal(updated.dictionary.manifest.id, phonetic.dictionary.manifest.id);
  assert.equal(updated.layout.manifest.id, phonetic.layout.manifest.id);
  assert.equal(updated.scheme.manifest.id, phonetic.scheme.manifest.id);
  assert.equal(updated.method.version, "1.0.1");
  assert.equal(updated.dictionary.manifest.version, "1.0.1");
  assert.equal(updated.method.input_method.name, "Smoke programmer updated");
  assert.equal(updated.layout.layout.pages[0].rows[0].keys[0].output, "->");
  assert.deepEqual(updated.scheme.schema.consonants["খ"], schema.consonants["খ"]);
  assert.deepEqual(updated.dictionary.words, { "খ": 19, "ক": 1 });
  const plan = JSON.parse(check.planImport(new Uint8Array(await readFile(await updatedDownload.path()))));
  assert.equal(plan.needs_confirmation, true);
  assert.deepEqual(plan.packs.map((p) => p.status).sort(), ["replace", "replace", "upgrade", "upgrade"]);
  if (process.env.PACK_FIXTURE_DIR) {
    await initialDownload.saveAs(`${process.env.PACK_FIXTURE_DIR}/initial.zip`);
    await updatedDownload.saveAs(`${process.env.PACK_FIXTURE_DIR}/updated.zip`);
  }
  console.log("Pack editor: refused damaged files, reopened the download, exported a versioned update with stable ids");

  page.once("dialog", (dialog) => dialog.accept());
  await page.getByLabel("Starter", { exact: true }).selectOption("programming");
  await page.getByRole("button", { name: "Replace draft" }).click();
  await page.getByRole("button", { name: "Type Code", exact: true }).click();
  await page.getByRole("button", { name: "Type /*", exact: true }).click();
  await page.getByRole("button", { name: "Type ABC", exact: true }).click();
  await page.getByRole("button", { name: "Type q", exact: true }).click();
  assert.equal(await page.getByLabel("Preview input").inputValue(), "/*q");
  await page.getByRole("button", { name: "Add row", exact: true }).click();
  await page.getByRole("button", { name: "Move row up", exact: true }).click();
  await page.getByRole("button", { name: "Edit row 4 key 1: ?", exact: true }).waitFor();
  await page.getByRole("button", { name: "Remove row", exact: true }).click();
  await page.getByRole("button", { name: "Add page", exact: true }).click();
  await page.getByRole("button", { name: "page-2", exact: true, pressed: true }).waitFor();
  await page.getByRole("button", { name: "Remove page", exact: true }).click();
  assert.equal(await page.getByRole("button", { name: "page-2", exact: true }).count(), 0);
  console.log("Pack editor: exercised programming page navigation and row/page edits");

  if (process.env.SCREENSHOT_DIR) await page.screenshot({ path: `${process.env.SCREENSHOT_DIR}/pack-editor-desktop.png`, fullPage: true });
  await page.setViewportSize({ width: 390, height: 844 });
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true, "mobile layout fits the viewport");
  if (process.env.SCREENSHOT_DIR) await page.screenshot({ path: `${process.env.SCREENSHOT_DIR}/pack-editor-mobile.png`, fullPage: true });
  assert.deepEqual(failures, []);
} finally {
  await browser.close();
}
