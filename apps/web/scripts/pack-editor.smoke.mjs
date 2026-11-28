// Start the web app with pnpm dev. Run with `node scripts/pack-editor.smoke.mjs`.
// Playwright is optional: set PLAYWRIGHT_MODULE to an installed playwright-core entry if needed.
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";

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
  await page.getByRole("button", { name: "Download bundle" }).click();
  await page.getByRole("alert").filter({ hasText: /key without an action must type something/ }).waitFor();
  await page.getByLabel("Key output").fill("=>");
  const downloadPromise = page.waitForEvent("download");
  await page.getByRole("button", { name: "Download bundle" }).click();
  const download = await downloadPromise;
  const bundle = JSON.parse(await readFile(await download.path(), "utf8"));
  assert.equal(bundle.bundle_version, 1);
  const layout = bundle.resources.find((r) => r.resource.kind === "keyboard_layout");
  const method = bundle.resources.find((r) => r.resource.kind === "input_method");
  assert.match(layout.resource.id, /^sha256\.[a-f0-9]{64}$/);
  assert.equal(method.input_method.layout, layout.resource.id);
  assert.equal(method.input_method.name, "Smoke programmer");
  assert.equal(layout.layout.pages[0].rows[0].keys[0].label, "Arrow");
  assert.equal(layout.layout.pages[0].rows[0].keys[0].output, "=>");
  console.log(`Pack editor: downloaded ${download.suggestedFilename()}, validated rewritten layout reference and edited key`);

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
    [JSON.stringify(schema).replace(/}$/, ',"editor_test":9007199254740992}'), /unsafe integer/i],
    [JSON.stringify(schema).replace(/}$/, ',"editor_test":9.007199254740993e15}'), /unsafe integer/i],
    [JSON.stringify(schema).replace(/}$/, ',"editor_test":18446744073709551617}'), /unsafe integer/i],
  ]) {
    await rules.fill(raw);
    await page.getByRole("region", { name: "Preview output" }).getByRole("alert").filter({ hasText: message }).waitFor();
    await page.getByRole("button", { name: "Download bundle" }).click();
    await page.getByRole("alert").filter({ hasText: "Bundle not downloaded" }).filter({ hasText: message }).waitFor();
  }
  await rules.fill(JSON.stringify(schema));

  await page.getByLabel("Import word list").setInputFiles({ name: "words.txt", mimeType: "text/plain", buffer: Buffer.from("খ\t4\nক\n") });
  await page.getByRole("status").filter({ hasText: "Loaded words.txt." }).waitFor();
  const wordList = page.getByRole("textbox", { name: "Word list", exact: true });
  assert.match(await wordList.inputValue(), /খ\t4/u);
  await wordList.fill("খ\t8\nক\n");
  const pending = page.waitForEvent("download");
  await page.getByRole("button", { name: "Download bundle" }).click();
  const initialDownload = await pending;
  const initialPath = await initialDownload.path();
  const contents = await readFile(initialPath, "utf8");
  const phonetic = JSON.parse(contents);
  const phoneticMethod = phonetic.resources.find((r) => r.resource.kind === "input_method");
  const scheme = phonetic.resources.find((r) => r.resource.kind === "transliteration");
  const dictionary = phonetic.resources.find((r) => r.resource.kind === "dictionary");
  assert.match(scheme.resource.id, /^sha256\.[a-f0-9]{64}$/);
  assert.equal(phoneticMethod.input_method.transliteration, scheme.resource.id);
  assert.equal(phoneticMethod.input_method.dictionary, dictionary.resource.id);
  assert.deepEqual(scheme.schema, schema);
  assert.deepEqual(dictionary.dictionary.words, { "খ": 8, "ক": 1 });
  console.log("Pack editor: exported edited Assamese rules and imported dictionary with valid references");

  await page.reload({ waitUntil: "domcontentloaded" });
  const openBundle = page.getByLabel("Open bundle");
  const methodName = page.getByLabel("Method name");
  await methodName.waitFor();
  await openBundle.and(page.locator(":enabled")).waitFor();
  assert.notEqual(await methodName.inputValue(), phoneticMethod.input_method.name);
  const open = async (file) => {
    page.once("dialog", (dialog) => dialog.accept());
    await openBundle.setInputFiles(file);
  };
  for (const [raw, message] of [
    [contents.replace('"bundle_version":1', '"bundle_version":2,"bundle_version":1'), /duplicate JSON member/i],
    [contents.replace('"words":{', '"words":{"unsafe":9007199254740993,'), /integer/i],
    [contents.replace('"label":"Arrow"', '"label":"Tampered"'), /expected content hash/i],
  ]) {
    assert.notEqual(raw, contents, "malformed fixture actually modifies the downloaded file");
    await open({ name: "broken.bundle.json", mimeType: "application/json", buffer: Buffer.from(raw) });
    await page.getByRole("alert").filter({ hasText: message }).waitFor();
    assert.notEqual(await methodName.inputValue(), phoneticMethod.input_method.name, "rejected bundle leaves the draft intact");
  }
  await open(initialPath);
  await page.getByRole("status").filter({ hasText: /Opened .* IDs preserved/ }).waitFor();
  assert.equal(await methodName.inputValue(), phoneticMethod.input_method.name);
  assert.deepEqual(JSON.parse(await rules.inputValue()), schema);
  assert.match(await wordList.inputValue(), /খ\t8/u);

  async function exportBundle() {
    const event = page.waitForEvent("download");
    await page.getByRole("button", { name: "Download bundle" }).click();
    const downloaded = await event;
    return { bundle: JSON.parse(await readFile(await downloaded.path(), "utf8")), downloaded };
  }
  assert.deepEqual((await exportBundle()).bundle, phonetic, "reopening without edits round-trips the same bundle");
  await methodName.fill("Smoke programmer updated");
  await page.getByLabel("Key output").fill("->");
  schema.consonants["খ"].push("zk");
  await rules.fill(JSON.stringify(schema));
  await page.getByLabel("Preview input").fill("zk");
  await page.getByLabel("Preview output").getByText("খ", { exact: true }).waitFor();
  await wordList.fill("খ\t19\nক\n");
  await page.getByRole("button", { name: "Bump version" }).click();
  const { bundle: updated, downloaded: updatedDownload } = await exportBundle();
  const byKind = (kind) => updated.resources.find((r) => r.resource.kind === kind);
  const updatedMethod = byKind("input_method");
  const updatedDictionary = byKind("dictionary");
  const updatedLayout = byKind("keyboard_layout");
  const updatedScheme = byKind("transliteration");
  assert.equal(updatedMethod.resource.id, phoneticMethod.resource.id);
  assert.equal(updatedDictionary.resource.id, dictionary.resource.id);
  assert.notEqual(updatedLayout.resource.id, phoneticMethod.input_method.layout);
  assert.notEqual(updatedScheme.resource.id, scheme.resource.id);
  assert.equal(updatedMethod.input_method.layout, updatedLayout.resource.id);
  assert.equal(updatedMethod.input_method.transliteration, updatedScheme.resource.id);
  assert.equal(updatedMethod.input_method.dictionary, updatedDictionary.resource.id);
  assert.equal(updatedMethod.resource.version, "1.0.1");
  assert.equal(updatedDictionary.resource.version, "1.0.1");
  assert.equal(updatedMethod.input_method.name, "Smoke programmer updated");
  assert.equal(updatedLayout.layout.pages[0].rows[0].keys[0].output, "->");
  assert.deepEqual(updatedScheme.schema, schema);
  assert.deepEqual(updatedDictionary.dictionary.words, { "খ": 19, "ক": 1 });
  if (process.env.PACK_FIXTURE_DIR) {
    await initialDownload.saveAs(`${process.env.PACK_FIXTURE_DIR}/initial.bundle.json`);
    await updatedDownload.saveAs(`${process.env.PACK_FIXTURE_DIR}/updated.bundle.json`);
  }
  console.log("Pack editor: rejected malformed bundle files, reopened the download, and exported a versioned update with stable IDs");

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
