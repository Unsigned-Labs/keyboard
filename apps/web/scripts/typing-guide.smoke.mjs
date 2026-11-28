// Run against the dev server: node scripts/typing-guide.smoke.mjs
// Optionally point PLAYWRIGHT_MODULE and CHROMIUM_PATH at local installations.
import assert from "node:assert/strict";

const { chromium } = await import(process.env.PLAYWRIGHT_MODULE || "playwright");
const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH });
const base = process.env.WEB_URL || "http://localhost:3000";
const languages = ["assamese", "bangla", "hindi"];
const methods = ["phonetic", "native", "latin"];
const anchors = [...languages.flatMap((language) => methods.map((method) => `${language}-${method}`)), "english"];
const examples = {
  as: [["bhaxa", "ভাষা"], ["x", "স"], ["mo.i", "মই"]],
  bn: [["bangla", "বাংলা"], ["ami", "আমি"]],
  hi: [["hindi", "हिन्दी"], ["namaste", "नमस्ते"], ["namaskar", "नमस्कार"]],
};

try {
  const page = await browser.newPage();
  const failures = [];
  page.on("pageerror", (error) => failures.push(error.message));
  const removed = await page.goto(`${base}/typing-practice`);
  assert.equal(removed.status(), 404, "the retired practice route must return 404");
  for (const width of [320, 1440]) {
    await page.setViewportSize({ width, height: 900 });
    const response = await page.goto(`${base}/typing-info`);
    assert.equal(response.status(), 200);
    await page.getByRole("heading", { name: "Typing Guide", exact: true }).waitFor();
    const toc = page.getByRole("navigation", { name: "On this page" });
    assert.deepEqual(await toc.getByRole("link").evaluateAll((links) => links.map((link) => link.hash.slice(1))), anchors);
    for (const id of anchors) {
      assert.equal(await page.locator(`h2#${id}, h3#${id}`).count(), 1, `unique heading: ${id}`);
    }
    await toc.locator('[href="#hindi-native"]').click();
    assert.equal(new URL(page.url()).hash, "#hindi-native");
    assert.ok(await page.locator("#hindi-native").evaluate((heading) => heading.getBoundingClientRect().top < innerHeight));
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), `no overflow at ${width}px`);
    assert.equal(await page.locator('a[href*="typing-practice"]').count(), 0);
    await page.getByRole("link", { name: "Android setup instructions" }).click();
    await page.waitForURL(`${base}/download/android`);
    await page.getByRole("heading", { name: "Install and enable" }).waitFor();
    await page.getByRole("navigation", { name: "Main navigation" }).getByRole("link", { name: "Typing Guide" }).click();
    await page.getByRole("link", { name: "Try in browser", exact: true }).click();
    const language = page.getByLabel("Language", { exact: true });
    await language.locator('option[value="in.unsigned.input.hi.phonetic"]').waitFor({ state: "attached" });
    assert.deepEqual(await language.locator("option").evaluateAll((options) => options.map((option) => option.value).sort()),
      ["as", "bn", "hi"].map((tag) => `in.unsigned.input.${tag}.phonetic`));
    for (const [tag, pairs] of Object.entries(examples)) {
      await language.selectOption(`in.unsigned.input.${tag}.phonetic`);
      for (const [input, expected] of pairs) {
        await page.getByLabel("Latin input", { exact: true }).fill(input);
        await page.waitForFunction((text) => document.querySelector("#native-result")?.value === text, expected);
      }
    }
    assert.equal(await page.locator('a[href*="typing-practice"]').count(), 0);
    await page.getByRole("region", { name: "Learn" }).getByRole("link", { name: "Typing Guide" }).click();
    await page.waitForURL(`${base}/typing-info`);
    console.log(`Typing guide and browser demo: ${width}px passed`);
  }
  await page.goto(base);
  await page.getByRole("link", { name: "Try in browser", exact: true }).click();
  await page.waitForURL(`${base}/try`);
  await page.getByRole("link", { name: "← Overview" }).click();
  await page.waitForURL(`${base}/`);
  assert.deepEqual(failures, []);

  const staticPage = await browser.newPage({ javaScriptEnabled: false });
  await staticPage.goto(`${base}/typing-info`);
  await staticPage.getByRole("link", { name: "English", exact: true }).click();
  assert.equal(new URL(staticPage.url()).hash, "#english");
  await staticPage.getByText(/suggestions aren’t autocorrect/).waitFor();
  console.log("Typing guide is readable and navigable without JavaScript");
} finally {
  await browser.close();
}
