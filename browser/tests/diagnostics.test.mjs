import test from 'node:test';
import assert from 'node:assert/strict';
import {readPackage as read,version} from './package.mjs';
import {runInNewContext} from 'node:vm';
import {installDOM} from './dom.mjs';

const manifest=JSON.parse(read('manifest.json'));
const tabId=844375;
const origin='https://code.example.invalid';
const tab={id:tabId,url:origin+'/projects/TEST/repos/store/pull-requests/123/overview'};
const popup={url:'chrome-extension://fixture/popup.html'};
const page={tab,url:tab.url,frameId:0};

function harness() {
  let worker,granted=true,clock=1750000000000;
  const session={},messages=[];
  const event={addListener(){}};
  const chrome={
    runtime:{getManifest:()=>manifest, getURL:()=>popup.url,onInstalled:event,onStartup:event,
      onMessage:{addListener:fn=>{worker=fn;}},sendMessage:m=>send(m)},
    permissions:{onRemoved:event,onAdded:event,contains:async()=>granted},
    scripting:{getRegisteredContentScripts:async()=>[],registerContentScripts:async()=>{},
      executeScript:async()=>{}},
    tabs:{query:async()=>[tab],sendMessage:async (id,m)=>{messages.push(m);return true;}},
    storage:{local:{get:async()=>({serverOrigin:origin})},session:{get:async()=>structuredClone(session),set:async values=>Object.assign(session,structuredClone(values)),
      remove:async key=>delete session[key]}}
  };
  const boot=()=>runInNewContext(read('worker.js'),{chrome,URL,Date:{now:()=>clock}});
  boot();
  const send=(msg,sender=popup)=>new Promise(resolve=>{
    if(worker(msg,sender,r=>resolve(structuredClone(r)))!==true)resolve(null);
  });
  const start=async()=> (await send({action:'report-start',tabId,chromium:141})).ticket;
  const trace=(kind,data,sender=page,started=session.run?.started)=>send({action:'report-event',kind,data,started},sender);
  const finish=async()=> (await send({action:'report-finish'})).report;
  return {start,finish,send,trace,chrome,session,boot,messages,
    revoke:()=>{granted=false;},advance:ms=>{clock+=ms;}};
}

test('disabled by default, one tab and frame, no raw strings in session or exported JSON',async()=>{
  const {start,finish,send,trace,session,boot,messages}=harness();
  await trace('view',{index:1});
  assert.deepEqual(session,{});
  assert.equal((await send({action:'report-start',tabId:1})).wrongTab,true);
  const ticket=await start();
  assert.ok(ticket.started);
  assert.equal((await send({action:'report-start',tabId})).exists,true);
  assert.equal((await send({action:'report-ready'},page)).ticket.started,ticket.started);
  for(const sender of [{...page,frameId:1},{...page,url:'https://test.invalid/'},{...page,tab:{id:5}}]){
    assert.ok(!(await trace('move',{index:7},sender)).accepted);
  }
  await trace('move',{index:5},page,ticket.started-1);
  assert.equal(session.run.events.length,1);
  const unsafe='sensitive-example@invalid.invalid';
  await trace('http',{op:'diff',status:200,bytes:1024,ms:23.6,code:'ok',attempt:1,
    token:unsafe,url:tab.url,text:'PRIVATE COMMENT',headers:{cookie:unsafe}});
  await trace('http',{op:unsafe,status:403,bytes:unsafe,code:'denied'});
  await trace('error',{code:unsafe,stage:unsafe,stack:unsafe});
  await trace('__proto__',{});
  await trace('mark',{index:1,number:31337});
  const resumed=await send({action:'report-ready'},page);
  assert.equal(resumed.ticket.marks,1);
  await trace('view',{index:2,checked:true,path:unsafe});
  assert.ok(!JSON.stringify(session).includes(unsafe));
  boot();
  const state=(await send({action:'report-status'})).status;
  assert.equal(state.checks.viewed,true);
  assert.equal(state.active,true);
  assert.equal((await send({action:'report-finish'},page)).report,undefined);
  const report=await finish();
  assert.equal(report.requests,2);
  assert.equal(report.marks,1);
  assert.equal(report.events.find(event=>event.kind==='mark').number,1);
  assert.equal(report.events[1].ms,24);
  assert.equal(report.events.at(-1).kind,'stop');
  assert.equal(messages.at(-1).action,'record-off');
  assert.equal(report.version,version);
  assert.doesNotMatch(JSON.stringify(report),/invalid|PRIVATE|TEST|store|https:|844375|1750000000000|tabId|cookie|headers|token|stack/);
  assert.equal((await trace('move',{index:3})).accepted,undefined);
  assert.deepEqual(await finish(),report);
  await send({action:'report-clear'});
  assert.deepEqual(session,{});
});

test('only the recording tab can stop Changes diagnostics and the report survives for export',async()=>{
  const {start,send,messages}=harness();
  const {started}=await start();
  const stop={action:'report-stop',started};
  for(const other of [{...page,frameId:2},{...page,url:origin+':999/'},{...page,tab:{id:8}}]){
    assert.deepEqual(await send(stop,other),{});
  }
  assert.deepEqual(await send({...stop,started:started-1},page),{});
  assert.equal((await send({action:'report-status'})).status.active,true);
  assert.deepEqual(await send(stop,page),{stopped:true});
  assert.equal(messages.at(-1).action,'record-off');
  assert.equal((await send({action:'report-status'})).status.active,false);
  assert.equal((await send({action:'report-finish'})).report.events.at(-1).kind,'stop');
});

test('logs keep startup and the last events, expire after 20 minutes, access revocation stops a live run',async()=>{
  const {start,finish,send,trace,advance,revoke,session}=harness();
  await start();
  for(let i=0;i<405;i++)await trace('move',{index:i});
  advance(1200001);
  assert.equal((await trace('move',{index:600})).accepted,undefined);
  const data=await finish();
  assert.equal(data.durationMs,1200000);
  assert.equal(data.events.length,400);
  assert.equal(data.events[0].kind,'start');
  assert.equal(data.events.at(-1).index,404);
  assert.equal(data.omitted,6);
  await send({action:'report-clear'});
  await start();
  revoke();
  await send({action:'sync'});
  assert.equal(session.run.events.at(-1).kind,'stop');
  await send({action:'report-clear'});
  assert.equal(await start(),undefined);
});

test('popup can download and copy a report even if the packaged script failed to mount', async()=>{
  const {chrome,session}=harness();
  const send=chrome.runtime.sendMessage;
  chrome.runtime.sendMessage=m=>m.action==='inbox-acquire'?Promise.resolve({}):send(m);
  chrome.scripting.executeScript=async()=>{throw Error('sensitive raw error');};
  const doc=installDOM(),nodes={};
  for(const [,id] of read('popup.html').matchAll(/id="([\w-]+)"/g))nodes[id]=doc.createElement('button');
  doc.getElementById=id=>nodes[id];
  let download;
  const create=doc.createElement;
  doc.createElement=tag=>{
    const node=create(tag);
    if(tag==='a')node.onclick=()=>{download=node.download;};
    return node;
  };
  runInNewContext(read('popup.js'),{chrome,URL,Blob,AbortController,document:doc,window:{close(){}},confirm:()=>true});
  await new Promise(resolve=>setImmediate(resolve));
  assert.equal(nodes.start.hidden,false);
  await nodes.start.onclick();
  assert.ok(session.run);
  assert.equal(nodes.download.hidden,false);
  await nodes.download.onclick();
  assert.equal(download,'BitbucketReview-'+version+'-diagnostics.json');
  assert.equal(nodes.fallback.hidden,false);
  assert.match(nodes.json.value,/inject/);
  assert.doesNotMatch(nodes.json.value,/sensitive|https/);
  await nodes.forget.onclick();
  assert.equal(nodes.json.value,'');
  assert.deepEqual(session,{});
});

test('a different port, lookalike hostname or revoked grant cannot get an API slot',async()=>{
  const {send,revoke}=harness();
  const acquire=url=>send({action:'api-acquire'},{...page,url});
  assert.deepEqual(await acquire(origin+':8443/'),{});
  assert.deepEqual(await acquire(origin+'.other.invalid/'),{});
  revoke();
  assert.deepEqual(await acquire(page.url),{});
});

test('one API request across tabs, one second between starts, 429 survives worker restart',async()=>{
  const {send,advance,boot,session}=harness();
  const other={...page,tab:{...tab,id:tabId+1}};
  const acquire=sender=>send({action:'api-acquire'},sender);
  const release=(sender,lease,retryAfter=0)=>send({action:'api-release',lease,retryAfter},sender);
  assert.deepEqual(await acquire(popup),{});
  assert.deepEqual(await acquire({...page,frameId:2}),{});
  assert.deepEqual(await acquire({...page,url:'https://test.invalid/'}),{});
  const [first,blocked]=await Promise.all([acquire(page),acquire(other)]);
  assert.ok(first.lease);
  assert.deepEqual(blocked,{delay:1000});
  await release(other,first.lease);
  advance(1200);
  assert.ok((await acquire(other)).delay);
  await release(page,first.lease);
  const second=await acquire(other);
  assert.ok(second.lease);
  await release(other,second.lease);
  advance(950);
  assert.equal((await acquire(page)).delay,50);
  advance(50);
  const third=await acquire(page);
  await release(page,third.lease,61000);
  boot();
  advance(30000);
  assert.deepEqual(await acquire(other),{retryAfter:31000});
  assert.deepEqual(await acquire(page),{retryAfter:31000});
  advance(31000);
  assert.ok((await acquire(other)).lease);
  assert.equal(JSON.stringify(session).includes(origin),false);
  advance(25001);
  assert.ok((await acquire(page)).lease,'abandoned tab cannot stall the worker forever');
});

test('a 429 reaches the shared gate and blocks a fresh client without a second HTTP call',async t=>{
  await import('../src/api.js');
  const {send,advance,boot}=harness();
  const other={...page,tab:{...tab,id:tabId+1}};
  let sender=page,calls=0;
  globalThis.chrome={runtime:{sendMessage:m=>send(m,sender)}};
  globalThis.location=new URL(tab.url);
  globalThis.fetch=async()=>{calls++;return new Response(null,{status:429});};
  t.after(()=>{delete globalThis.chrome;delete globalThis.location;});
  const read=()=>new BBRApi.Client(BBRApi.parseRoute(tab.url)).pull();
  await assert.rejects(read(),{code:'limit',retryAfter:30000,op:'pull',number:1});
  sender=other;
  boot();
  advance(29000);
  await assert.rejects(read(),{code:'limit',retryAfter:1000});
  assert.equal(calls,1);
  advance(1000);
  await assert.rejects(read(),{code:'limit',retryAfter:30000});
  assert.equal(calls,2);
  globalThis.chrome.runtime.sendMessage=async()=>{throw new Error('disconnected');};
  await assert.rejects(read(),{code:'access'});
  assert.equal(calls,2);
});

test('draft and mismatch reports only export approved reasons, operations and counters',async()=>{
  const {start,finish,trace}=harness();
  await start();
  await trace('reject',{reason:'hash',change:'DELETE',path:'secret.py'});
  await trace('reject',{reason:'secret draft',change:'secret.py'});
  await trace('review',{op:'publish',count:3,login:'secret user',body:'secret draft'});
  await trace('history',{threads:8,matched:3,general:1,revision:3,noPath:1,text:'secret.py'});
  await trace('http',{op:'comment',code:'uncertain',status:503,body:'secret reply'});
  const report=await finish();
  assert.equal(report.checks.review,true);
  assert.equal(report.events[1].reason,'hash');
  assert.equal(report.events[1].change,'DELETE');
  assert.equal(report.events.find(e=>e.kind==='history').revision,3);
  assert.equal(report.events.find(e=>e.kind==='http').code,'uncertain');
  assert.doesNotMatch(JSON.stringify(report),/secret/);
});
