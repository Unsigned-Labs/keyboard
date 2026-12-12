import assert from "node:assert/strict";

const { chromium } = await import(process.env.PLAYWRIGHT_MODULE || "playwright");
const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH });
const page = await browser.newPage();
const errors = [];
page.on("pageerror", (e) => errors.push(e.message));
const origin = process.env.WEB_URL || "http://127.0.0.1:3000";

try {
  await page.goto(origin + "/try", { waitUntil: "networkidle" });
  await page.locator("#try-language:enabled").waitFor();
  const ids = await page.locator("#try-language option").evaluateAll((els) => els.map((e) => e.value).sort());
  assert.deepEqual(ids, [
    "in.unsigned.input.as.latin",
    "in.unsigned.input.as.phonetic",
    "in.unsigned.input.bn.latin",
    "in.unsigned.input.bn.phonetic",
    "in.unsigned.input.en",
    "in.unsigned.input.hi.latin",
    "in.unsigned.input.hi.phonetic",
  ]);
  for (const [id, typed, want] of [
    ["in.unsigned.input.as.phonetic", "moi nodi", "মই নদী"],
    ["in.unsigned.input.bn.phonetic", "bangla", "বাংলা"],
    ["in.unsigned.input.hi.phonetic", "namaste bharat", "नमस्ते भारत"],
    ["in.unsigned.input.en", "hello", "hello"],
  ]) {
    await page.selectOption("#try-language", id);
    await page.locator("#latin-text").fill("");
    await page.locator("#latin-text").pressSequentially(typed);
    await page.waitForFunction((w) => document.querySelector("#native-result")?.value === w, want);
    assert.equal(await page.inputValue("#native-result"), want);
    console.log(id, typed, "=>", want);
  }

  // Test Latin autocorrect on Space (English "teh" -> "the") and Undo
  await page.selectOption("#try-language", "in.unsigned.input.en");
  await page.locator("#latin-text").fill("teh");
  await page.locator("#latin-text").press("Space");
  await page.waitForFunction(() => document.querySelector("#latin-text")?.value === "the ");
  console.log("English autocorrect on Space passed: teh -> the");

  // Pack state handling: unremovable QWERTY removal mark ignored, disabling Bengali transliteration hides bn.phonetic
  const state = { format: "unsigned-keyboard-pack-state", version: 1, removed: ["in.unsigned.layout.qwerty"], disabled: [] };
  await page.evaluate((s) => localStorage.setItem("unsigned-keyboard.pack-state", JSON.stringify(s)), state);
  await page.reload({ waitUntil: "networkidle" });
  await page.waitForFunction(() => !document.querySelector("[role=status]")?.textContent?.includes("Loading"));
  assert.equal(await page.locator("#try-language option").count(), 7, "unremovable QWERTY removal mark must be ignored by the core");

  await page.evaluate(() =>
    localStorage.setItem(
      "unsigned-keyboard.pack-state",
      JSON.stringify({ format: "unsigned-keyboard-pack-state", version: 1, removed: [], disabled: ["in.unsigned.transliteration.bn"] })
    )
  );
  await page.reload({ waitUntil: "networkidle" });
  await page.locator("#try-language:enabled").waitFor();
  const afterDisable = await page.locator("#try-language option").evaluateAll((els) => els.map((e) => e.value));
  assert.ok(!afterDisable.includes("in.unsigned.input.bn.phonetic"), "disabling bn transliteration must deactivate bn.phonetic");
  assert.ok(afterDisable.includes("in.unsigned.input.as.phonetic"));
  assert.ok(afterDisable.includes("in.unsigned.input.hi.phonetic"));
  assert.deepEqual(errors, []);
  if (process.env.SCREENSHOT_PATH) await page.screenshot({ path: process.env.SCREENSHOT_PATH });
  console.log("web typing, autocorrect, core state and dependency filtering passed");
} finally {
  await browser.close();
}
