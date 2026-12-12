// Actual gesture API through freshly built WASM or Node; no browser gesture UI is claimed.
import assert from 'node:assert/strict';
import {readFileSync, writeFileSync} from 'node:fs';
import {createRequire} from 'node:module';
import {resolve,join} from 'node:path';
import {pathToFileURL} from 'node:url';
import {performance} from 'node:perf_hooks';
const [artifact,packsDir,benchmark,output]=process.argv.slice(2);
const source=resolve(artifact),wasm=source.endsWith('.js');
const api=wasm?await import(pathToFileURL(source)):createRequire(import.meta.url)(source);
if(wasm)await api.default({module_or_path:readFileSync(source.replace(/\.js$/,'_bg.wasm'))});
const store=new api.PackStore();
for(const p of JSON.parse(readFileSync(join(packsDir,'index.json'))).packs)store.addBundled(JSON.stringify(p),wasm?new Uint8Array(readFileSync(join(packsDir,p.file))):readFileSync(join(packsDir,p.file)));
store.rebuild();
const keys=[];
for(const [y,row,offset] of [[0,'qwertyuiop',0],[50,'asdfghjkl',10],[100,'zxcvbnm',30]]) {
  [...row].forEach((text,i)=>keys.push({text,x:40*i+offset,y,width:40,height:50}));
}
const base={keys,limit:5,sensitivity:1,case:'lower',block_offensive:true};
const samples=[
 ['en','hello',[[230,75],[100,25],[350,75],[340,25]]],
 ['as.phonetic','মই',[[290,125],[340,25],[300,25]]],
 ['bn.phonetic','বাংলা',[[210,125],[30,75],[250,125],[190,75],[350,75],[30,75]]],
 ['hi.phonetic','नमस्ते',[[250,125],[30,75],[290,125],[30,75],[70,75],[180,25],[100,25]]],
];
const cold=[];
for(const [lang,expected,coords] of samples){
 const points=coords.map(([x,y],i)=>({x,y,time_ms:i*80}));const start=performance.now();
 const result=JSON.parse(store.gesture('in.unsigned.input.'+lang,JSON.stringify({...base,points})));
 cold.push({lang,ms:performance.now()-start});assert.equal(result.candidates[0]?.text,expected);
}
assert.throws(()=>store.gesture('in.unsigned.input.en','{broken'));
assert.deepEqual(JSON.parse(store.gesture('missing',JSON.stringify({...base,points:[]}))).candidates,[]);
const points=samples[0][2].map(([x,y],i)=>({x,y,time_ms:i*80}));
assert.equal(JSON.parse(store.gesture('in.unsigned.input.en',JSON.stringify({...base,points,case:'upper'}))).candidates[0].text,'HELLO');
store.setDisabled('in.unsigned.dictionary.en',true);
assert.deepEqual(JSON.parse(store.gesture('in.unsigned.input.en',JSON.stringify({...base,points}))).candidates,[]);
store.setDisabled('in.unsigned.dictionary.en',false);
console.log(JSON.stringify({binding:wasm?'wasm':'node',smoke:'pass',cold}));
if(benchmark){
 const fixtures=JSON.parse(readFileSync(benchmark));const rows=[];
 for(const f of fixtures){
  const start=performance.now();const result=JSON.parse(store.gesture(f.method,JSON.stringify(f.request)));const ms=performance.now()-start;
  rows.push({id:f.id,lang:f.lang,width:f.width,noise:f.noise,expected:f.expected,reading:f.reading,candidates:result.candidates.map(c=>c.text),ms});
 }
 writeFileSync(output,JSON.stringify({cold,rows},null,2));console.log(`${rows.length} held-out synthetic paths measured; accuracy is reported, not asserted`);
}
