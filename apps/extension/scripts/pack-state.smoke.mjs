// Real Chrome extension, background WASM, content-script keystrokes and saved core state.
// Run after npm run package; set PLAYWRIGHT_MODULE/CHROMIUM_PATH for a local Playwright install.
import assert from 'node:assert/strict';
import http from 'node:http';
import path from 'node:path';
const { chromium } = await import(process.env.PLAYWRIGHT_MODULE || 'playwright');
const server = http.createServer((req, res) => { res.setHeader('Content-Type', 'text/html'); res.end('<label>Editor<textarea id="editor"></textarea></label>'); });
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
const extension = path.resolve(process.env.EXTENSION_DIR || 'unpacked/chrome');
const context = await chromium.launchPersistentContext('', {
 executablePath: process.env.CHROMIUM_PATH,
 args: [`--disable-extensions-except=${extension}`, `--load-extension=${extension}`, '--headless=new'],
});
try {
 let [worker] = context.serviceWorkers(); worker ??= await context.waitForEvent('serviceworker');
 const popup = await context.newPage();
 await popup.goto(`chrome-extension://${worker.url().split('/')[2]}/popup.html`);
 const methods = () => popup.evaluate(() => new Promise(resolve => chrome.runtime.sendMessage({action:'inputMethods'}, resolve)));
 const ids = async () => (await methods()).inputMethods.map(p=>p.id).sort();
 const all=['in.unsigned.input.as.phonetic','in.unsigned.input.bn.phonetic','in.unsigned.input.hi.phonetic'];
 assert.deepEqual(await ids(),all);
 const page=await context.newPage(); const errors=[]; page.on('pageerror',e=>errors.push(e.message));
 await page.goto(`http://127.0.0.1:${server.address().port}/`);
 async function typeWord(typed,want,full){
  await page.locator('#editor').pressSequentially(typed);
  await page.getByRole('option',{name:want,exact:true}).waitFor();
  await page.locator('#editor').press('Space');
  assert.equal(await page.inputValue('#editor'),full);
 }
 await page.locator('#editor').click();
 await typeWord('oxom','অসম','অসম '); await typeWord('bhaxa','ভাষা','অসম ভাষা ');
 const setState=async state=>{
  const json=JSON.stringify({format:'unsigned-keyboard-pack-state',version:1,removed:[],disabled:[],...state});
  await worker.evaluate(json=>chrome.storage.local.set({packState:json}),json);
  assert.equal(await worker.evaluate(async()=> (await chrome.storage.local.get('packState')).packState),json);
 };
 await setState({removed:['in.unsigned.layout.qwerty']});
 assert.deepEqual(await ids(),all,'saved state cannot remove unremovable QWERTY');
 await setState({disabled:['in.unsigned.transliteration.as']});
 assert.deepEqual(await ids(),all.slice(1));
 await page.locator('#editor').fill(''); await page.locator('#editor').click();
 await typeWord('bangla','বাংলা','বাংলা '); // the disabled Assamese style falls back to an active method
 await setState({}); assert.deepEqual(await ids(),all);
 assert.deepEqual(errors,[]);
 if(process.env.SCREENSHOT_PATH) await page.screenshot({path:process.env.SCREENSHOT_PATH});
 console.log('Chrome: actual typing, core filtering, unremovable base, state readback and dependent fallback passed');
} finally { await context.close(); await new Promise(resolve=>server.close(resolve)); }
