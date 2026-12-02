import assert from 'node:assert/strict';
const { chromium } = await import(process.env.PLAYWRIGHT_MODULE || 'playwright');
const browser=await chromium.launch({executablePath:process.env.CHROMIUM_PATH});
const page=await browser.newPage(); const errors=[]; page.on('pageerror',e=>errors.push(e.message));
const origin=process.env.WEB_URL || 'http://127.0.0.1:3000';
try {
 await page.goto(origin+'/try',{waitUntil:'networkidle'});
 await page.locator('#try-language:enabled').waitFor();
 const ids=await page.locator('#try-language option').evaluateAll(els=>els.map(e=>e.value));
 assert.deepEqual(ids.sort(),['in.unsigned.input.as.phonetic','in.unsigned.input.bn.phonetic','in.unsigned.input.hi.phonetic']);
 for(const [id,typed,want] of [['in.unsigned.input.as.phonetic','moi nodi','মই নদী'],['in.unsigned.input.bn.phonetic','bangla','বাংলা'],['in.unsigned.input.hi.phonetic','namaste bharat','नमस्ते भारत']]){
  await page.selectOption('#try-language',id);
  await page.locator('#latin-text').fill(''); await page.locator('#latin-text').pressSequentially(typed);
  await page.waitForFunction(want=>document.querySelector('#native-result')?.value===want,want);
  assert.equal(await page.inputValue('#native-result'),want); console.log(id,typed,'=>',want);
 }
 const state={format:'unsigned-keyboard-pack-state',version:1,removed:['in.unsigned.layout.qwerty'],disabled:[]};
 await page.evaluate(state=>localStorage.setItem('unsigned-keyboard.pack-state',JSON.stringify(state)),state);
 await page.reload({waitUntil:'networkidle'});
 await page.waitForFunction(()=>!document.querySelector('[role=status]')?.textContent.includes('Loading'));
 assert.equal(await page.locator('#try-language option').count(),3,'unremovable QWERTY removal mark must be ignored by the core');
 await page.evaluate(()=>localStorage.setItem('unsigned-keyboard.pack-state',JSON.stringify({format:'unsigned-keyboard-pack-state',version:1,removed:[],disabled:['in.unsigned.transliteration.bn']})));
 await page.reload({waitUntil:'networkidle'}); await page.locator('#try-language:enabled').waitFor();
 assert.deepEqual((await page.locator('#try-language option').evaluateAll(els=>els.map(e=>e.value))).sort(),['in.unsigned.input.as.phonetic','in.unsigned.input.hi.phonetic']);
 assert.deepEqual(errors,[]);
 if (process.env.SCREENSHOT_PATH) await page.screenshot({path:process.env.SCREENSHOT_PATH});
 console.log('web typing, core state and dependency filtering passed');
}finally{await browser.close()}
