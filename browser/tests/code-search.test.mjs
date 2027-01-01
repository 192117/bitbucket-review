import test from 'node:test';
import assert from 'node:assert/strict';
import {installDOM} from './dom.mjs';

globalThis.BBR={};
globalThis.ResizeObserver=class { observe(){} disconnect(){} };
globalThis.requestAnimationFrame=()=>1;
globalThis.cancelAnimationFrame=()=>{};
for(const name of ['ui','diff','patch','feed']) await import('../src/'+name+'.js');

const patch='diff --git a/x.py b/x.py\n--- a/x.py\n+++ b/x.py\n'+
  '@@ -4,2 +9,2 @@\n def find():\n-    return "[a.*]"\n+    return "[A.*]" # [a.*]\n';

function fixture() {
  const doc=installDOM();
  const viewport=doc.createElement('main');
  doc.body.append(viewport);
  const app={
    root:doc, route:{web:'https://example.invalid/review'}, snapshot:{}, prefs:{},
    tree:{activate(){}}, actions:{dock(){},available(){return false;}},
    client:{diff(){assert.fail('unexpected API request');}}
  };
  const feed=new BBR.Feed(app,viewport);
  const f=feed.newFile({path:'x.py',oldPath:'x.py',type:'MODIFY'});
  app.files=[f];
  return {app,feed,f};
}

test('offscreen search reads valid compact patches, returns one hit per line and reports the cap',async()=>{
  const {feed,f}=fixture();
  feed.blocks.set(f.path,patch);
  const matches=[{side:'old',line:5},{side:'new',line:10}];
  assert.deepEqual(await feed.searchFile(f,'[a.*]'),{matches,partial:false});
  assert.deepEqual(await feed.searchFile(f,'[A.*]',undefined,1),{matches:matches.slice(0,1),partial:true});
  assert.deepEqual(await feed.searchFile(f,'FIND'),{matches:[{side:'new',line:9}],partial:false});
  assert.equal(feed.mounted.size,0);
  assert.equal(f.node,undefined);
  assert.equal(f.viewed,false);
});

test('fallback uses the current snapshot, preserves truncation and never retries a cached file',async()=>{
  const {app,feed,f}=fixture();
  const {signal}=new AbortController();
  feed.blocks.set(f.path,'invalid');
  f.context=30;
  app.client.diff=async(...args)=>{
    assert.deepEqual(args,[app.snapshot,f,signal,30,undefined]);
    return {...BBRPatch.parse(patch,f),truncated:true};
  };
  const result=await feed.searchFile(f,'def',signal);
  assert.deepEqual(result,{matches:[{side:'new',line:9}],partial:true});
  app.client.diff=()=>assert.fail('duplicate API request');
  assert.deepEqual(await feed.searchFile(f,'def',signal),result);
  assert.equal(f.complete,false);
  assert.equal(feed.mounted.size,0);
});

test('search respects pause, size limits and cancellation even if a late API result arrives',async()=>{
  const {app,feed,f}=fixture();
  app.paused=true;
  const incomplete={matches:[],partial:true};
  assert.deepEqual(await feed.searchFile(f,'def'),incomplete);
  app.paused=false;
  app.client.diff=async()=>{throw Object.assign(new Error(),{code:'large'});};
  assert.deepEqual(await feed.searchFile(f,'def'),incomplete);
  const ctrl=new AbortController();
  app.client.diff=async(snapshot,file,signal)=>{
    assert.equal(signal,ctrl.signal);
    ctrl.abort();
    return BBRPatch.parse(patch,f);
  };
  await assert.rejects(feed.searchFile(f,'def',ctrl.signal),{name:'AbortError'});
  assert.equal(feed.cache.has(f),false);
  assert.equal(f.complete,undefined);
});

test('search opens a viewed file, highlights the exact side, and leaves original tokens intact on close',()=>{
  const {feed,f,app}=fixture();
  f.viewed=true;
  app.split=true;
  feed.show([f]);
  assert.equal(f.folded,true);
  feed.cache.set(f,BBRPatch.parse(patch,f));
  feed.go(f,{side:'new',line:10,search:'[a.*]'});
  feed.update();
  const mark=f.body.querySelector('.bb-hit');
  assert.equal(mark.textContent,'[A.*]');
  assert.equal(mark.parentElement.dataset.side,'new');
  assert.equal(f.folded,false);
  app.split=false;
  feed.redraw();
  assert.equal(f.body.querySelector('.bb-hit').textContent,'[A.*]');
  feed.clearSearch();
  assert.equal(f.body.querySelector('.bb-hit'),null);
  assert.deepEqual(f.body.querySelectorAll('.bb-t-str').map(n=>n.textContent),['"[a.*]"','"[A.*]"']);
  feed.go(f,{side:'old',line:5});
  feed.update();
  assert.equal(f.body.querySelector('.bb-number[aria-current]').dataset.side,'old');
  feed.collapseViewed(true);
  assert.equal(f.folded,true);
  feed.collapseViewed(false);
  assert.equal(f.folded,false);
  assert.equal(f.viewed,true);
});

test('a late match in an oversized compact patch becomes visible after chunked rendering',async t=>{
  const {feed,f}=fixture();
  const frames=[], raf=globalThis.requestAnimationFrame;
  t.after(()=>{globalThis.requestAnimationFrame=raf;});
  globalThis.requestAnimationFrame=fn=>frames.push(fn);
  const block=patch.slice(0,patch.indexOf('@@'))+'@@ -1 +1,1600 @@\n-old\n'+'+line\n'.repeat(1599)+'+end\n';
  feed.blocks.set(f.path,block);
  f.error={code:'large'};
  feed.show([f]);
  const {matches}=await feed.searchFile(f,'end');
  assert.deepEqual(matches,[{side:'new',line:1600}]);
  feed.go(f,{...matches[0],search:'end'});
  const tick=()=>frames.shift()();
  tick();
  assert.ok(f.chunking);
  assert.equal(f.body.querySelector('.bb-hit'),null);
  for(let i=0;i<30&&frames.length;i++)tick();
  assert.equal(frames.length,0);
  assert.equal(f.body.querySelector('.bb-hit').closest('.bb-row').dataset.new,'1600');
  assert.equal(f.chunking,false);
});
