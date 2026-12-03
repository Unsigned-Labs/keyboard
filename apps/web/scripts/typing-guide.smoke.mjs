// Run against the dev or static server: node scripts/typing-guide.smoke.mjs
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

  for (const retired of ["/typing-practice", "/typing-info", "/pack-editor"]) {
    const res = await page.goto(`${base}${retired}`);
    assert.equal(res.status(), 404, `retired route ${retired} must return 404 without redirect`);
  }

  const browseRes = await page.goto(`${base}/browse`);
  assert.equal(browseRes.status(), 200, "/browse must be available");
  await page.getByRole("heading", { name: "Browse packs", exact: true }).waitFor();

  for (const width of [320, 1440]) {
    await page.setViewportSize({ width, height: 900 });
    const response = await page.goto(`${base}/guide`);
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
    assert.equal(await page.locator('a[href*="typing-practice"], a[href*="typing-info"], a[href*="pack-editor"]').count(), 0);
    await page.getByRole("link", { name: "Android setup instructions" }).click();
    await page.waitForURL(`${base}/download/android`);
    await page.getByRole("heading", { name: "Install and enable" }).waitFor();
    await page.getByRole("navigation", { name: "Main navigation" }).getByRole("link", { name: "Typing Guide" }).click();
    await page.waitForURL(`${base}/guide`);
    await page.getByRole("link", { name: "Try in browser", exact: true }).click();
    const language = page.getByLabel("Language", { exact: true });
    await language.locator('option[value="in.unsigned.input.hi.phonetic"]').waitFor({ state: "attached" });
    const opts = await language.locator("option").evaluateAll((options) => options.map((option) => option.value).sort());
    for (const expectedId of [
      "in.unsigned.input.as.phonetic",
      "in.unsigned.input.bn.phonetic",
      "in.unsigned.input.hi.phonetic",
      "in.unsigned.input.as.latin",
      "in.unsigned.input.bn.latin",
      "in.unsigned.input.hi.latin",
      "in.unsigned.input.en",
    ]) {
      assert.ok(opts.includes(expectedId), `expected ${expectedId} in /try language menu`);
    }
    for (const [tag, pairs] of Object.entries(examples)) {
      await language.selectOption(`in.unsigned.input.${tag}.phonetic`);
      for (const [input, expected] of pairs) {
        await page.getByLabel("Latin input", { exact: true }).fill(input);
        await page.waitForFunction((text) => document.querySelector("#native-result")?.value === text, expected);
      }
    }
    await page.getByRole("region", { name: "Learn" }).getByRole("link", { name: "Typing Guide" }).click();
    await page.waitForURL(`${base}/guide`);
    console.log(`Typing guide and browser demo: ${width}px passed`);
  }

  await page.goto(base);
  await page.getByRole("navigation", { name: "Main navigation" }).getByRole("link", { name: "Download", exact: true }).click();
  await page.waitForURL(`${base}/download`);
  await page.getByRole("link", { name: "Get for Linux", exact: true }).click();
  await page.waitForURL(`${base}/download/linux`);
  await page.getByRole("link", { name: /Universal Installer/ }).waitFor();
  await page.getByText(/Looking for distro-specific options/).click();
  await page.getByText(/\.deb/).first().waitFor();

  await page.goto(base);
  await page.getByRole("link", { name: "Try in browser", exact: true }).click();
  await page.waitForURL(`${base}/try`);
  await page.getByRole("link", { name: "← Overview" }).click();
  await page.waitForURL(`${base}/`);
  assert.deepEqual(failures, []);

  const staticPage = await browser.newPage({ javaScriptEnabled: false });
  await staticPage.goto(`${base}/guide`);
  await staticPage.getByRole("link", { name: "English", exact: true }).click();
  assert.equal(new URL(staticPage.url()).hash, "#english");
  await staticPage.getByText(/suggestions aren’t autocorrect/).waitFor();
  console.log("Typing guide is readable and navigable without JavaScript");
} finally {
  await browser.close();
}
