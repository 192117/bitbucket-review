import test from 'node:test';
import assert from 'node:assert/strict';
import {setImmediate as tick} from 'node:timers/promises';
import {fire, installDOM} from './dom.mjs';
import {response, url} from './fixtures.mjs';

installDOM();
globalThis.BBR = {};
globalThis.location = new URL(url);
for (const name of ['ui', 'patch', 'api', 'progress', 'tree', 'diff', 'feed', 'actions', 'search', 'review']) {
  await import('../src/' + name + '.js');
}

// Coordinate tests exercise feed scheduling, not CSS. Give each file one simulated screen.
async function open(t, state = {total:3}) {
  const frames = new Map(), requests = [], records = {}, listeners = new Set();
  let frame = 0;
  globalThis.requestAnimationFrame = fn => { frames.set(++frame,fn); return frame; };
  globalThis.cancelAnimationFrame = id => frames.delete(id);
  globalThis.ResizeObserver = class { observe() {} disconnect() {} };
  globalThis.chrome = {runtime:{sendMessage:async msg=>msg.action==='api-acquire'?{lease:1}:{accepted:true}},storage:{
    local:{
      async get() { return structuredClone(records); },
      async set(values) { Object.assign(records, structuredClone(values)); },
      async remove(keys) { for (const k of [keys].flat()) delete records[k]; }
    },
    onChanged:{addListener:fn=>listeners.add(fn),removeListener:fn=>listeners.delete(fn)}
  }};
  globalThis.fetch = async (address, options) => {
    const req = new URL(address);
    requests.push({req, options});
    return state.override?.(req,options) ?? response(req, state);
  };
  const host = document.createElement('main');
  document.body.append(host);
  const review = new BBR.Review(host.attachShadow(), BBRApi.parseRoute(url), ()=>{}, {theme:'dark'});
  t.after(() => {
    review.destroy();
    host.remove();
    assert.equal(listeners.size,0);
    assert.equal(frames.size,0);
  });
  assert.match(review.empty.textContent, /Загрузка/);
  review.panel.clientWidth = 1440;
  review.layout();
  const idle = async () => {
    const deadline = performance.now() + 5000;
    do {
      await tick();
      assert.ok(performance.now() < deadline, 'Review failed to settle');
      if (review.refresh.classList.contains('spinning')) continue;
      const v = review.viewport;
      v.clientHeight = 600;
      v.scrollHeight = review.feed.files.length * v.clientHeight;
      review.feed.files.forEach((f,i)=>{f.node.offsetTop=i * v.clientHeight;});
      for (const [id,fn] of [...frames]) if (frames.delete(id)) fn();
    } while (review.refresh.classList.contains('spinning') || review.actions.busy || frames.size || review.feed.pending.size ||
      (review.history === 'loading' && !review.operation.signal.aborted));
    await review.progress?.writes;
  };
  if(!state.defer)await idle();
  const diffs = () => requests.map(({req})=>req).filter(r=>r.pathname.includes('/diff/'));
  return {review,state,records,idle,requests,diffs,frames};
}

test('112 files load in pages, direct jumps skip intervening diffs, switching views uses cached lines', async t => {
  const {review:r,requests,diffs,idle} = await open(t,{total:112});
  assert.equal(r.total.textContent,'112');
  assert.equal(r.viewport.querySelectorAll('.file-head').length,112);
  assert.deepEqual(requests.filter(({req})=>req.pathname.endsWith('/changes')).map(({req})=>req.searchParams.get('start')),['0','50','100']);
  assert.equal(r.feed.active.path,r.files[0].path);
  assert.equal(r.files[0].body.querySelectorAll('[data-thread]').length,2);
  assert.equal(r.files[0].count,1);
  assert.equal(r.files[0].check.disabled,false);
  assert.equal(r.files[89].check.disabled,true);
  assert.equal(diffs().length,0);
  assert.equal(requests.filter(({req})=>req.pathname.endsWith('/17.diff')).length,1);
  assert.equal(r.feed.blocks.size,112);
  assert.equal(requests.length,8);
  const file = r.files[89];
  r.treePanel.querySelector('[data-path="'+file.path+'"]').click();
  await idle();
  assert.equal(r.feed.active.path,file.path);
  assert.equal(r.treePanel.querySelector('[aria-selected=true]').dataset.path,file.path);
  assert.equal(r.viewport.scrollTop,file.node.offsetTop);
  assert.equal(diffs().length,0);
  assert.equal(file.body.querySelectorAll('.bb-row').length,60);
  const before = requests.length;
  file.body.querySelector('[data-old="13"]').querySelector('.bb-number').click();
  r.two.click();
  await idle();
  assert.ok(file.body.querySelector('.bb-split'));
  assert.equal(file.body.querySelector('.bb-selected').dataset.old,'13');
  fire(r.viewport,'keydown',{key:'D',shiftKey:true});
  await idle();
  assert.equal(file.body.querySelector('.bb-split'),null);
  assert.equal(file.body.querySelector('.bb-selected').dataset.old,'13');
  assert.equal(requests.length,before);
  for (const {req,options} of requests) {
    assert.equal(req.origin,location.origin);
    assert.equal(options.method,'GET');
    assert.equal(options.credentials,'same-origin');
    assert.deepEqual(options.headers,{Accept:req.pathname.endsWith('.diff')?'text/plain':'application/json'});
  }
});

test('Viewed, hide, undo and keyboard update the feed, notification, tree and scoped storage', async t => {
  const {review:r,idle,records} = await open(t);
  const first = r.files[0];
  r.filterButton.click();
  r.menu.querySelector('[aria-label="Скрыть просмотренные"]').click();
  // Removing the first file reflows the document synchronously in a browser.
  r.files[1].node.offsetTop=0;
  first.check.checked = true;
  fire(first.check,'change');
  await idle();
  assert.equal(first.node.isConnected,false);
  assert.equal(r.feed.active.path,r.files[1].path);
  assert.equal(r.countLabel.textContent,'1 / 3');
  assert.equal(r.treePanel.querySelectorAll('[data-path]').length,2);
  assert.ok(records[first.key]);
  assert.ok(!JSON.stringify(records).includes(first.path));
  assert.equal(r.toast.hidden,false);
  r.toast.querySelector('button').click();
  await idle();
  assert.equal(r.toast.hidden,true);
  assert.equal(first.node.isConnected,true);
  assert.equal(first.check.checked,false);
  assert.equal(r.feed.active.path,first.path);
  assert.equal(r.countLabel.textContent,'0 / 3');
  assert.equal(records[first.key],undefined);
  fire(r.viewport,'keydown',{key:'v'});
  await idle();
  assert.equal(first.viewed,true);
});

test('review refresh detects a changed source, preserves unchanged Viewed marks and reloads the diff', async t => {
  const {review:r,state,idle} = await open(t);
  fire(r.viewport,'keydown',{key:'v'});
  await idle();
  fire(r.viewport,'keydown',{key:'v'});
  await idle();
  assert.equal(r.countLabel.textContent,'2 / 3');
  state.revision = 2;
  await r.check();
  assert.equal(r.stale,true);
  assert.match(r.notice.textContent,/PR изменился/);
  assert.equal(r.snapshot.to,'head-1');
  r.notice.querySelector('button').click();
  await idle();
  assert.equal(r.stale,false);
  assert.equal(r.notice.hidden,true);
  assert.equal(r.snapshot.to,'head-2');
  assert.equal(r.countLabel.textContent,'1 / 3');
  assert.deepEqual(r.files.map(f=>f.viewed),[false,true,false]);
  r.go(r.files[0]);
  await idle();
  assert.match(r.files[0].body.textContent,/normalize/);
});

test('session loss clears visible code and discussions, retry starts a fresh review', async t => {
  const {review:r,state,idle} = await open(t);
  assert.equal(r.threads.length,2);
  state.override = () => new Response(null,{status:401});
  await r.check();
  await idle();
  assert.equal(r.viewport.children.length,0);
  assert.equal(r.treePanel.querySelectorAll('[data-path]').length,0);
  assert.equal(r.feed.cache.size,0);
  assert.equal(r.threads.length,0);
  assert.match(r.empty.textContent,/Войдите/);
  delete state.override;
  r.empty.querySelector('button').click();
  await idle();
  assert.equal(r.files.length,3);
  assert.equal(r.threads.length,2);
});

test('file error is retryable without reloading neighbors, a truncated patch cannot be marked Viewed', async t => {
  const {review:r,state,diffs,idle} = await open(t,{total:3,raw:false,override:req=>{
    if (req.pathname.endsWith('/diff/src/orders/models.py')) return new Response(null,{status:403});
    if (req.pathname.endsWith('/diff/src/orders/validation.py')) return withFlags(req,{truncated:true});
  }});
  const [a,b,c] = r.files;
  assert.ok(a.body.querySelector('.bb-row'));
  r.go(b);
  await idle();
  assert.equal(b.error.code,'denied');
  assert.match(b.body.textContent,/доступе/);
  r.go(c);
  await idle();
  assert.ok(c.body.querySelector('.bb-row'));
  assert.equal(c.truncated,true);
  assert.equal(c.check.disabled,true);
  assert.match(c.stat.textContent,/Часть/);
  fire(r.viewport,'keydown',{key:'v'});
  assert.equal(c.viewed,false);
  const before = diffs().length;
  delete state.override;
  r.go(b);
  await idle();
  b.body.querySelector('.action').click();
  await idle();
  assert.ok(b.body.querySelector('.bb-row'));
  assert.equal(diffs().length,before+1);
  assert.equal(r.feed.active.path,b.path);
});

async function withFlags(req,flags) {
  const original = response(req,{total:3});
  return Response.json({...await original.json(),...flags},{headers:original.headers});
}

test('invalid continuation cannot imply completion, failed activity history can be retried on its own', async t => {
  const {review:r,state,requests,idle} = await open(t,{total:3,override:req=>{
    if (req.pathname.endsWith('/activities')) return new Response(null,{status:403});
    if (req.pathname.endsWith('/changes')) return withFlags(req,{isLastPage:false,nextPageStart:0});
  }});
  assert.equal(r.completeList,false);
  assert.equal(r.total.textContent,'3+');
  assert.match(r.notice.textContent,/неполный/);
  assert.equal(r.history,'error');
  assert.ok(r.files[0].body.querySelector('.bb-row'));
  r.filterButton.click();
  assert.equal(r.menu.querySelector('[aria-label="С открытыми обсуждениями"]').disabled,true);
  const before = requests.length;
  delete state.override;
  r.comments.click();
  r.menu.querySelector('[aria-label="Загрузить снова"]').click();
  await idle();
  assert.equal(r.history,'ready');
  assert.equal(requests.length,before+1);
  assert.ok(requests.at(-1).req.pathname.endsWith('/activities'));
  assert.equal(r.files[0].body.querySelectorAll('[data-thread]').length,2);
  assert.equal(r.completeList,false);
});

test('without a confirmed user Viewed remains temporary and cannot cross a session change', async t => {
  const {review:r,state,records,idle} = await open(t,{total:3,user:''});
  fire(r.viewport,'keydown',{key:'v'});
  await idle();
  assert.equal(r.files[0].viewed,true);
  assert.equal(r.progress.writable,false);
  r.refresh.click();
  await idle();
  assert.equal(r.files[0].viewed,true);
  assert.deepEqual(records,{});
  state.user='someone-else';
  await r.check();
  await idle();
  assert.match(r.empty.textContent,/Аккаунт/);
  assert.equal(r.files.length,0);
  r.empty.querySelector('button').click();
  await idle();
  assert.equal(r.progress.writable,true);
  assert.equal(r.files[0].viewed,false);
});

test('truncated expansion keeps the original context and selected line, retry expands the same file', async t => {
  const {review:r,state,diffs,idle} = await open(t);
  const file = r.files[0];
  const rows = () => file.body.querySelectorAll('.bb-row').length;
  const before = rows();
  file.body.querySelector('[data-old="13"]').querySelector('.bb-number').click();
  state.override = req => req.searchParams.has('contextLines') ? withFlags(req,{truncated:true}) : null;
  file.body.querySelector('.bb-expand').click();
  await idle();
  assert.ok(diffs().at(-1).searchParams.has('contextLines'));
  assert.equal(rows(),before);
  assert.equal(file.body.querySelector('.bb-selected').dataset.old,'13');
  assert.match(file.body.querySelector('.warn').textContent,/исходный/);
  delete state.override;
  file.body.querySelector('.bb-expand').click();
  await idle();
  assert.ok(rows()>before);
  assert.equal(file.body.querySelector('.bb-selected').dataset.old,'13');
  assert.equal(file.body.querySelector('.warn'),null);
});

test('refresh after a tree jump restores file 90 after its page of changes arrives', async t => {
  const {review:r, idle} = await open(t,{total:112});
  const path = r.files[89].path;
  r.treePanel.querySelector('[data-path="'+path+'"]').click();
  await idle();
  assert.equal(r.feed.active.path,path);

  // The fake DOM needs offsets before load() restores the anchor, before its next frame.
  const v = r.viewport;
  const insert = v.insertBefore.bind(v);
  v.insertBefore = (node,next) => {
    insert(node,next);
    node.offsetTop = v.children.indexOf(node) * v.clientHeight;
    return node;
  };
  r.refresh.click();
  v.scrollTop = 0; // Emptying a real scroll container clamps the position to zero.
  await idle();
  assert.equal(r.feed.active.path,path);
  assert.equal(r.treePanel.querySelector('[aria-selected=true]').dataset.path,path);
  assert.equal(v.scrollTop,89 * v.clientHeight);
  assert.ok(r.files[89].body.querySelector('.bb-row'));
});

test('rapid jumps cancel irrelevant diffs, and late responses cannot undo the last jump',async t=>{
  const {review:r,state,idle,requests}=await open(t,{total:112,raw:false});
  const deferred=[];
  state.override=req=>req.pathname.includes('/diff/')?
    new Promise(resolve=>deferred.push(()=>resolve(response(req,state)))):null;
  r.go(r.files[23]);
  r.feed.update();
  await tick();
  assert.equal(r.feed.pending.size,1);
  assert.equal(deferred.length,1);
  const displaced=requests.at(-1);
  r.go(r.files[47]);
  r.feed.update();
  assert.ok(displaced.options.signal.aborted);
  r.go(r.files[89]);
  r.feed.update();
  delete state.override;
  for(const release of deferred.reverse())release();
  await idle();
  assert.equal(r.feed.active,r.files[89]);
  assert.ok(!r.feed.cache.has(r.files[23]));
  assert.equal(r.files[89].body.querySelectorAll('.bb-row').length,60);
});

test('generated, large, binary and renamed files have distinct states at the end of a large PR',async t=>{
  const {review:r,idle,diffs}=await open(t,{total:112});
  assert.equal(r.files[100].folded,true);
  assert.match(r.files[100].stat.textContent,/Сгенерирован/);
  const big=r.files[108];
  r.go(big);
  await idle();
  assert.equal(big.error?.code,'large');
  assert.equal(big.check.disabled,true);
  big.body.querySelector('.action').click();
  await idle();
  assert.equal(big.body.querySelectorAll('.bb-row').length,1620);
  assert.equal(big.chunking,false);
  assert.equal(big.check.disabled,false);
  r.go(r.files[110]);
  await idle();
  assert.match(r.files[110].body.textContent,/Двоичный файл/);
  const last=r.files[111];
  r.go(last);
  await idle();
  assert.ok(last.body.querySelector('.bb-row'));
  assert.equal(diffs().length,0);
});

test('a stale response before the first list page stops the spinner and keeps a working refresh',async t=>{
  const {review:r,state,idle}=await open(t,{total:3,override:req=>
    req.pathname.endsWith('/changes') ? withFlags(req,{toHash:'unexpected'}) : null});
  assert.equal(r.stale,true);
  assert.equal(r.empty.querySelector('.spinner'),null);
  assert.match(r.notice.textContent,/PR изменился/);
  delete state.override;
  r.notice.querySelector('button').click();
  await idle();
  assert.ok(r.files[0].body.querySelector('.bb-row'));
});

test('Bitbucket prefixes work for new, deleted, moved, mode-only and submodule changes',async t=>{
  const {review:r,idle,diffs}=await open(t,{total:16,raw:'bitbucket'});
  assert.equal(r.feed.blocks.size,16);
  const f=r.files;
  for(const idx of [1,2]){r.go(f[idx]);await idle();}
  assert.deepEqual(f[1].stats,{added:4,removed:0});
  assert.deepEqual(f[2].stats,{added:0,removed:4});
  for(const idx of [9,10,11]){r.go(f[idx]);await idle();}
  assert.ok(f[9].body.querySelector('.bb-row'));
  assert.match(f[10].body.textContent,/право на исполнение/);
  assert.match(f[11].body.textContent,/подмодуль/);
  assert.equal(f[12].folded,true);
  for(const idx of [13,14,15]){r.go(f[idx]);await idle();}
  assert.match(f[13].body.textContent,/только путь/);
  assert.match(f[14].body.textContent,/Двоичный файл/);
  assert.ok(f[15].body.querySelector('.bb-row'));
  assert.equal(diffs().length,0);
});

test('a clamped viewport keeps the explicit file selection until a manual scroll',async t=>{
  const {review:r,idle}=await open(t);
  r.go(r.files[1]);
  await idle();
  const v=r.viewport;
  const [first,second,third]=r.files;
  let y=0;
  Object.defineProperty(v,'scrollTop',{get:()=>y,set:value=>{y=Math.max(0,Math.min(v.scrollHeight-v.clientHeight,value));}});
  v.clientHeight=640;
  for(const gap of [135,330]){
    v.scrollHeight=Math.max(640,3*gap+32);
    r.files.forEach((f,i)=>{f.node.offsetTop=14+i*gap;f.node.offsetHeight=gap-16;});
    r.go(second);
    r.feed.update();r.feed.update();
    assert.equal(r.feed.active?.path,second.path);
  }
  fire(v,'keydown',{key:'v'});
  assert.equal(first.viewed,false);
  assert.equal(third.viewed,false);
  assert.equal(second.viewed,true);
  fire(v,'wheel');
  v.scrollTop=0;
  r.feed.update();
  assert.equal(r.feed.active?.path,first.path);
});

test('native page shortcuts cannot intercept path search keystrokes that bubble out of Changes',async t=>{
  const {review:r}=await open(t);
  let bubbled=0;
  const input=r.treePanel.querySelector('.bt-input');
  const onKey=()=>bubbled++;
  for(const type of ['keydown','keyup','keypress']){
    document.addEventListener(type,onKey);
    const e=fire(input,type,{key:'v'});
    assert.equal(e.defaultPrevented,false);
    document.removeEventListener(type,onKey);
  }
  assert.equal(bubbled,0);
  assert.equal(r.files[0].viewed,false);
});

test('a discussion menu opened during a slow refresh updates in place',async t=>{
  const {review:r,state,idle}=await open(t);
  let release;
  state.override=req=>req.pathname.endsWith('/activities')?new Promise(resolve=>{
    release=()=>resolve(response(req,state));
  }):null;
  r.refresh.click();
  while(!release)await tick();
  r.comments.click();
  assert.match(r.menu.textContent,/Загрузка обсуждений/);
  release();
  await idle();
  assert.equal(r.opener,r.comments);
  assert.doesNotMatch(r.menu.textContent,/Загрузка обсуждений/);
  assert.equal(r.menu.querySelectorAll('.thread-entry').length,2);
});

test('one .diff supplies all 112 files, including after LRU eviction and scrolling back',async t=>{
  const {review:r,requests,diffs,idle}=await open(t,{total:112,pageLimit:250});
  assert.equal(r.files.length,112);
  assert.equal(requests.length,6);
  assert.equal(requests[1].req.search,'?start=0&limit=250');
  assert.equal(requests.filter(({req})=>req.pathname.endsWith('/activities')).length,1);
  assert.equal(requests.filter(({req})=>req.pathname.endsWith('/review')).length,1);
  assert.equal(requests[2].req.pathname.endsWith('/17.diff'),true);
  assert.equal(r.feed.blocks.size,112);
  for(const f of r.files.slice(1)){
    r.go(f);
    await idle();
    if(f.error?.code==='large'){f.body.querySelector('.action').click();await idle();}
    assert.ok(r.feed.cache.has(f),f.path);
  }
  assert.ok(!r.feed.cache.has(r.files[0]));
  r.go(r.files[0]);
  await idle();
  assert.ok(r.files[0].body.querySelector('.bb-row'));
  assert.equal(r.files[0].body.querySelectorAll('[data-thread]').length,2);
  assert.equal(requests.length,6);
  assert.equal(diffs().length,0);
});

test('older discussion pages load only on demand and merge replies once',async t=>{
  const {review:r,requests,idle}=await open(t,{total:3,pageLimit:1});
  assert.equal(r.history,'partial');
  assert.equal(r.threads.length,1);
  const pages=()=>requests.filter(({req})=>req.pathname.endsWith('/activities')).map(({req})=>req.searchParams.get('start'));
  assert.deepEqual(pages(),['0']);
  r.comments.click();
  r.menu.querySelector('[aria-label="Загрузить ещё"]').click();
  await idle();
  assert.deepEqual(pages(),['0','1']);
  assert.equal(r.history,'ready');
  assert.equal(r.threads.length,2);
  assert.equal(r.threads.flatMap(t=>t.replies).length,1);
});

test('a pending reply stays visible until its older parent loads, then appears once under it',async t=>{
  const reply={id:75,version:0,state:'PENDING',author:{name:'reviewer'},text:'on the older page'};
  const anchor={path:'src/orders/service.py',fromHash:'base',toHash:'head-1',fileType:'FROM',lineType:'REMOVED',line:14};
  const {review:r,requests,idle}=await open(t,{total:3,pageLimit:1,drafts:[{id:23,anchor,comments:[reply]}]});
  assert.match(r.files[0].body.querySelector('[data-thread="75"]').textContent,/on the older page/);
  r.comments.click();
  r.menu.querySelector('[aria-label="Загрузить ещё"]').click();
  await idle();
  assert.equal(r.threads.some(t=>t.id===75),false);
  assert.deepEqual(r.threads.find(t=>t.id===23).replies.map(n=>n.id),[75]);
  assert.equal(requests.filter(({req})=>req.pathname.endsWith('/review')).length,1);
});

test('unavailable private drafts do not remove public discussions or expose unverified text',async t=>{
  const {review:r,idle,state}=await open(t,{total:3,override:req=>
    req.pathname.endsWith('/review')?new Response(null,{status:403}):null});
  assert.equal(r.history,'ready');
  assert.equal(r.files[0].threads.length,2);
  assert.match(r.toast.textContent,/черновики/);
  delete state.override;
  state.drafts=[{id:75,version:0,state:'PENDING',author:{name:'other'},text:'wrong author'}];
  r.refresh.click();
  await idle();
  assert.equal(r.files[0].threads.length,2);
  assert.doesNotMatch(r.panel.textContent,/wrong author/);
  assert.equal(r.actions.drafts.length,0);
});

const limited=()=>new Response(null,{status:429,headers:{'Retry-After':'60'}});

test('rate limited draft preloading resumes only the read on request',async t=>{
  t.mock.timers.enable({apis:['Date','setTimeout'],now:1750000000000});
  const {review:r,requests,idle,state}=await open(t,{total:3,override:req=>req.pathname.endsWith('/review')?limited():null});
  assert.match(r.notice.textContent,/HTTP 429 · Черновики/);
  const before=requests.length;
  delete state.override;
  state.drafts=[{id:75,version:0,state:'PENDING',author:{name:'reviewer'},text:'a general draft'}];
  t.mock.timers.tick(60001);
  await idle();
  assert.equal(requests.length,before);
  r.notice.querySelector('.resume').click();
  await idle();
  assert.equal(requests.length,before+1);
  assert.equal(requests.at(-1).options.method,'GET');
  assert.equal(r.actions.control.textContent,'Ревью · 1');
});

test('429 on first request has a single countdown with no false empty tree, retry is manual',async t=>{
  t.mock.timers.enable({apis:['Date','setTimeout'],now:1750000000000});
  const {review:r,requests,idle,state}=await open(t,{total:3,override:limited});
  assert.equal(requests.length,1);
  assert.equal(r.notice.hidden,true);
  assert.ok(r.panel.classList.contains('no-files'));
  assert.equal(r.panel.querySelectorAll('.resume').length,1);
  assert.match(r.empty.textContent,/HTTP 429 · Данные PR · запрос № 1/);
  const button=r.empty.querySelector('.resume');
  assert.equal(button.disabled,true);
  assert.match(button.textContent,/60 с/);
  r.refresh.click();
  button.click();
  await r.check();
  await idle();
  assert.equal(requests.length,1);
  t.mock.timers.tick(60001);
  assert.equal(button.disabled,false);
  await idle();
  assert.equal(requests.length,1);
  delete state.override;
  button.click();
  await idle();
  assert.ok(!r.panel.classList.contains('no-files'));
  assert.ok(r.files[0].body.querySelector('.bb-row'));
});

test('a late 429 preserves cached diffs and resumes at the requested file without reloading the PR',async t=>{
  t.mock.timers.enable({apis:['Date','setTimeout'],now:1750000000000});
  const {review:r,requests,idle,state}=await open(t,{total:3,raw:false});
  const initial=requests.length;
  const [a,b,c]=r.files;
  const cached=r.feed.cache.get(a);
  state.override=limited;
  r.go(b);
  await idle();
  assert.equal(requests.length,initial+1);
  assert.equal(r.feed.cache.get(a),cached);
  assert.match(r.notice.textContent,/HTTP 429 · Дифф · запрос № 8/);
  assert.equal(r.notice.hidden,false);
  assert.equal(r.empty.hidden,true);
  assert.equal(r.panel.querySelectorAll('.resume').length,1);
  r.go(c);
  await idle();
  t.mock.timers.tick(60001);
  await idle();
  assert.equal(requests.length,initial+1);
  delete state.override;
  r.notice.querySelector('.resume').click();
  await idle();
  assert.equal(requests.length,initial+2);
  assert.equal(r.feed.cache.get(a),cached);
  assert.ok(r.feed.cache.has(c));
  assert.equal(r.notice.hidden,true);
});

test('a 429 on .diff blocks all per-file traffic, verification and discussions until the user resumes',async t=>{
  t.mock.timers.enable({apis:['Date','setTimeout'],now:1750000000000});
  const {review:r,requests,idle,state}=await open(t,{total:112,pageLimit:250,
    override:req=>req.pathname.endsWith('.diff')?limited():null});
  assert.equal(requests.length,3);
  assert.equal(r.files.length,112);
  assert.equal(r.panel.querySelectorAll('.resume').length,1);
  assert.match(r.notice.textContent,/HTTP 429 · Общий дифф · запрос № 3/);
  assert.equal(r.notice.hidden,false);
  t.mock.timers.tick(60001);
  await idle();
  assert.equal(requests.length,3);
  delete state.override;
  r.notice.querySelector('.resume').click();
  await idle();
  assert.equal(r.history,'ready');
  assert.equal(r.completeList,true);
  assert.equal(r.notice.hidden,true);
  assert.ok(r.feed.cache.has(r.files[0]));
});

test('manual scrolling waits for the last visible file and skips the intermediate ones',async t=>{
  t.mock.timers.enable({apis:['Date','setTimeout'],now:1750000000000});
  const {review:r,diffs,idle}=await open(t,{total:112,pageLimit:250,raw:false});
  for(const i of [12,35,67]){
    fire(r.viewport,'wheel');
    r.viewport.scrollTop=i*600;
    fire(r.viewport,'scroll');
    await idle();
    t.mock.timers.tick(90);
    assert.equal(diffs().length,1);
  }
  t.mock.timers.tick(51);
  await idle();
  assert.equal(diffs().length,2);
  assert.ok(r.feed.cache.has(r.files[67]));
});

const rawURL = req=>req.pathname.endsWith('/17.diff');
const rawHeaders = {'X-AUSERNAME':'reviewer','Content-Type':'text/plain; charset=utf-8'};
const rawText = (req,state)=>response(req,state).text();

test('the first block is readable before EOF, no per-file reads or Viewed until verification',async t=>{
  let stream,rest,verify;
  const state={total:3,defer:true};
  state.override=async req=>{
    if(rawURL(req)){
      const patch=await rawText(req,state);
      const end=patch.indexOf('diff --git ',10)+'diff --git a/src/orders/models.py b/src/orders/models.py\n'.length;
      const bytes=new TextEncoder();
      rest=bytes.encode(patch.slice(end));
      return new Response(new ReadableStream({start(c){stream=c;c.enqueue(bytes.encode(patch.slice(0,end)));}}),{headers:rawHeaders});
    }
    if(stream && req.pathname.endsWith('/17')){
      return new Promise(resolve=>{verify=()=>resolve(response(req,state));});
    }
    return response(req,state);
  };
  const {review:r,requests,frames,idle,diffs}=await open(t,state);
  const until=async condition=>{
    const limit=performance.now()+2000;
    while(!condition()){
      assert.ok(performance.now()<limit,'streaming timed out');
      await tick();
    }
  };
  await until(()=>r.feed.blocks.size===1);
  const [a,b]=r.files;
  r.viewport.clientHeight=600;
  r.viewport.scrollHeight=1800;
  r.files.forEach((f,i)=>{f.node.offsetTop=i*600;});
  for(const [id,fn] of [...frames])if(frames.delete(id))fn();
  assert.ok(a.body.querySelector('.bb-row'));
  assert.ok(a.check.disabled);
  r.setViewed(a,true);
  assert.equal(a.viewed,false);
  r.go(b);
  r.feed.update();
  assert.equal(requests.length,3);
  assert.equal(r.feed.pending.size,0);
  stream.enqueue(rest);
  stream.close();
  await until(()=>!!verify);
  r.feed.update();
  assert.ok(b.body.querySelector('.bb-row'));
  assert.ok(b.check.disabled);
  verify();
  await idle();
  assert.equal(diffs().length,0);
  assert.equal(b.check.disabled,false);
  assert.equal(requests.length,6);
});

test('missing last block is read by path only on demand with the original rename path',async t=>{
  const state={total:112,pageLimit:250};
  state.override=async req=>{
    if(!rawURL(req))return response(req,state);
    return new Response((await rawText(req,state)).slice(0,-12),{headers:rawHeaders});
  };
  const {review:r,requests,idle,diffs}=await open(t,state);
  assert.equal(r.feed.blocks.size,111);
  assert.equal(requests.length,6);
  r.go(r.files[110]);
  await idle();
  assert.equal(diffs().length,0);
  const last=r.files[111];
  r.go(last);
  await idle();
  assert.equal(diffs().length,1);
  assert.equal(diffs()[0].searchParams.get('srcPath'),last.oldPath);
  assert.ok(last.body.querySelector('.bb-row'));
  assert.equal(requests.filter(({req})=>rawURL(req)).length,1);
});

test('one file with invalid UTF-8 needs one fallback, later files stay local',async t=>{
  const state={total:112,pageLimit:250};
  state.override=async req=>{
    if(!rawURL(req))return response(req,state);
    const bytes=new Uint8Array(await response(req,state).arrayBuffer());
    bytes[350]=255;
    return new Response(bytes,{headers:rawHeaders});
  };
  const {review:r,diffs,idle}=await open(t,state);
  assert.equal(r.feed.blocks.size,111);
  assert.equal(diffs().length,1);
  assert.ok(diffs()[0].pathname.endsWith('/diff/'+r.files[0].path));
  r.go(r.files[111]);
  await idle();
  assert.ok(r.files[111].body.querySelector('.bb-row'));
  assert.equal(diffs().length,1);
});

test('when the server refuses a large patch the visible file is loaded once, after revision verification',async t=>{
  const {review:r,requests,diffs}=await open(t,{total:3,override:req=>rawURL(req)?new Response(null,{status:413}):null});
  assert.equal(r.feed.blocks.size,0);
  assert.equal(requests.filter(({req})=>rawURL(req)).length,1);
  assert.ok(requests[3].req.pathname.endsWith('/17'));
  assert.equal(diffs().length,1);
  assert.ok(r.files[0].body.querySelector('.bb-row'));
});

test('stale final revision clears the entire preview and cannot trigger fallback',async t=>{
  let patchSent=false;
  const {review:r,requests,diffs}=await open(t,{total:3,override:req=>{
    if(rawURL(req))patchSent=true;
    if(patchSent&&req.pathname.endsWith('/17'))return response(req,{total:3,revision:2});
  }});
  assert.equal(r.stale,true);
  assert.equal(r.feed.blocks.size,0);
  assert.equal(r.feed.cache.size,0);
  assert.equal(r.files.length,0);
  assert.equal(requests.length,4);
  assert.equal(diffs().length,0);
  assert.match(r.notice.textContent,/PR изменился/);
  assert.equal(r.viewport.querySelector('.bb-row'),null);
});

test('a session change on the raw endpoint stops the load before preview and fallback',async t=>{
  const {review:r,requests}=await open(t,{total:3,override:req=>rawURL(req)?response(req,{total:3,user:'someone-else'}):null});
  assert.equal(requests.length,3);
  assert.equal(r.feed.blocks.size,0);
  assert.equal(r.files.length,0);
  assert.match(r.empty.textContent,/Аккаунт/);
});

test('local blocks are rendered during scrolling even when a context GET is still pending',async t=>{
  const {review:r,state,requests,idle}=await open(t);
  let release;
  state.override=req=>req.searchParams.has('contextLines')?new Promise(resolve=>{release=()=>resolve(response(req,state));}):null;
  const [a,b]=r.files;
  a.body.querySelector('.bb-expand').click();
  await tick();
  assert.ok(release);
  const call=requests.at(-1);
  fire(r.viewport,'wheel');
  r.viewport.scrollTop=600;
  fire(r.viewport,'scroll');
  r.feed.update();
  assert.ok(b.body.querySelector('.bb-row'));
  assert.equal(call.options.signal.aborted,false);
  release();
  await idle();
  assert.equal(requests.length,7);
});

// Exercise the controls, the real client and the response verification together.
async function session(t,drafts=[]){
  const events=[], writes=[];
  const headers={'X-AUSERNAME':'reviewer'}, json=value=>Response.json(value,{headers});
  const me={name:'reviewer',slug:'reviewer'};
  const initial=await response(url.replace('/overview','').replace('/projects/','/rest/api/1.0/projects/')+'/activities').json();
  const messages=initial.values;
  const first=messages[0].comment;
  first.permittedOperations={transitionable:true};
  const page=values=>json({values,start:0,isLastPage:true,size:values.length});
  const publish=note=>{
    note.state='OPEN';
    if(note.parent)first.comments.push(note);
    else messages.push({comment:note,commentAnchor:note.anchor});
  };
  let id=80;
  const state={total:3,raw:'bitbucket',override:async (req,options)=>{
    const part=req.pathname.split('/pull-requests/17')[1], method=options.method;
    const body=options.body&&JSON.parse(options.body);
    if(method!=='GET'){
      writes.push({method,part,body});
      if(state.failure)return new Response(null,{status:state.failure});
    }
    if(!part){
      const pr=await response(req,state).json();
      pr.author={user:{slug:'author'}};
      pr.reviewers=[{user:me,status:state.status}];
      return json(pr);
    }
    if(part==='/activities')return page(messages);
    if(part==='/review'&&method==='GET'){
      if(state.noReview)return new Response(null,{status:403});
      return page(drafts);
    }
    if(part==='/comments'&&method==='POST'){
      const note={version:0,id:id++,author:me,...body};
      if(note.state==='PENDING')drafts.push(note);
      else publish(note);
      return json(note);
    }
    if(part==='/comments/26'&&method==='PUT'){
      first.threadResolved=body.threadResolved;
      first.version++;
      return json(first);
    }
    if(part.startsWith('/comments/')&&method==='DELETE'){
      const i=drafts.findIndex(d=>part==='/comments/'+d.id);
      if(i<0)throw Error('wrong draft');
      drafts.splice(i,1);
      return new Response(null,{status:204,headers});
    }
    if(part==='/review'&&method==='PUT'){
      state.status=body.participantStatus;
      const count=drafts.length;
      drafts.splice(0).forEach(publish);
      return json(count);
    }
    if(part==='/participants/reviewer'&&method==='PUT'){
      state.status=body.status;
      return json({user:me,...body});
    }
    return response(req,state);
  }};
  BBR.trace=(kind,data)=>events.push({kind,...data});
  t.after(()=>delete BBR.trace);
  const loaded=await open(t,state);
  const r=loaded.review;
  const type=text=>{
    const box=r.actions.editor.querySelector('textarea');
    box.value=text;fire(box,'input');return box;
  };
  const button=(label,scope=r.panel)=>{
    const node=scope.querySelector('[aria-label="'+label+'"]');
    assert.ok(node,'Missing button '+label);
    return node;
  };
  const sheet=async()=>{
    r.actions.control.click();
    for(let i=0;i<50&&!r.menu?.querySelector('.review-context');i++)await tick();
    assert.ok(r.menu?.querySelector('.review-context'),r.menu?.textContent);
    return r.menu;
  };
  return {...loaded,r,button,sheet,type,writes,drafts,events,messages};
}

test('Changes shows drafts left in Bitbucket Diff on open and refresh without opening Review',async t=>{
  const draft={id:70,version:0,state:'PENDING',author:{name:'reviewer'},text:'private line from Diff',
    anchor:{path:'src/orders/service.py',fromHash:'base',toHash:'head-1',diffType:'EFFECTIVE',
      fileType:'TO',lineType:'ADDED',line:15}};
  const reply={...draft,id:71,anchor:undefined,text:'private reply from Diff'};
  const {r,idle,requests,writes,drafts,events,records}=await session(t,[draft,{id:26,comments:[reply]}]);
  const reads=()=>requests.filter(({req})=>req.pathname.endsWith('/review'));
  assert.equal(reads().length,1);
  assert.equal(r.actions.control.textContent,'Ревью · 2');
  const file=r.files[0];
  assert.match(file.body.querySelector('[data-thread="70"]').textContent,/Черновик.*private line from Diff/);
  assert.match(file.body.querySelector('[data-thread="26"]').textContent,/Черновик.*private reply from Diff/);
  assert.equal(file.body.querySelectorAll('.bb-draft-badge').length,2);
  assert.equal(file.matches.find(t=>t.id===70).match.line,15);
  assert.doesNotMatch(JSON.stringify([events,records]),/private (line|reply)/);
  assert.equal(r.published[0].replies.some(n=>n.draft),false);
  drafts.splice(0,2,{...draft,id:72,text:'replacement from Diff'});
  r.refresh.click();
  await idle();
  assert.equal(reads().length,2);
  assert.equal(r.actions.control.textContent,'Ревью · 1');
  assert.doesNotMatch(r.viewport.textContent,/private (line|reply)/);
  assert.match(r.viewport.textContent,/replacement from Diff/);
  assert.equal(writes.length,0);
});

test('inline draft, delete confirmation, reply publication with decision, no content in diagnostics',async t=>{
  const {r,requests,idle,type,sheet,button,writes,drafts,events,state,records}=await session(t);
  assert.equal(requests.length,6);
  assert.equal(writes.length,0);
  const file=r.files[0];
  const add=button('Комментировать строку 15 справа',file.body);
  add.click();
  const box=type('user text for the line');
  assert.ok(file.body.contains(box));
  fire(box,'keydown',{key:'Enter',metaKey:true,isTrusted:false});
  assert.equal(writes.length,0);
  fire(box,'keydown',{key:'Enter',metaKey:true,isTrusted:true});
  button('В черновики').click();
  await idle();
  assert.equal(writes.length,1);
  assert.equal(drafts.length,1);
  assert.equal(drafts[0].anchor.fileType,'TO');
  assert.equal(drafts[0].anchor.lineType,'ADDED');
  assert.equal(drafts[0].anchor.line,15);
  assert.equal(r.actions.editor,null);
  assert.ok(file.body.querySelector('.bb-draft-badge'));
  file.body.querySelector('.bb-review-delete').click();
  assert.equal(writes.length,1);
  button('Удалить',r.menu).click();
  await idle();
  assert.equal(drafts.length,0);
  assert.equal(file.body.querySelector('.bb-draft-badge'),null);
  file.body.querySelector('.bb-review-reply').click();
  type('reply under review');
  button('В черновики').click();
  await idle();
  assert.deepEqual(drafts[0].parent,{id:26});
  assert.equal(drafts[0].anchor,undefined);
  assert.match(file.body.textContent,/reply under review/);
  const menu=await sheet();
  assert.match(menu.textContent,/reply under review/);
  menu.querySelector('select').value='NEEDS_WORK';
  button('Опубликовать всё (1)',menu).click();
  assert.equal(writes.length,3);
  assert.match(r.menu.textContent,/Запросить правки/);
  button('Отправить',r.menu).click();
  await idle();
  assert.equal(state.status,'NEEDS_WORK');
  assert.equal(r.actions.drafts.length,0);
  assert.equal(file.body.querySelector('.bb-draft-badge'),null);
  assert.match(file.body.textContent,/reply under review/);
  assert.equal(writes.length,4);
  assert.equal(events.filter(e=>e.kind==='review').length,4);
  assert.doesNotMatch(JSON.stringify({events,records}),/user text for|reply under|reviewer|models.py/);
});

test('public file comment, resolve and reopen verify versions, general PR comment and standalone approve',async t=>{
  const {r,idle,type,sheet,button,writes,state}=await session(t);
  const file=r.files[0];
  file.body.querySelector('.bb-comment-file').click();
  type('file discussion');
  button('Опубликовать сразу').click();
  await idle();
  assert.equal(writes[0].body.anchor.path,file.path);
  assert.equal(writes[0].body.anchor.line,undefined);
  assert.match(file.body.textContent,/file discussion/);
  for(const [op,label,resolved,version] of [['resolve','Решить',true,0],['reopen','Открыть снова',false,1]]){
    const thread=file.body.querySelector('[data-thread="26"]');
    if(!thread.querySelector('.bb-review-'+op))thread.querySelector('.bb-comment-toggle').click();
    file.body.querySelector('[data-thread="26"]').querySelector('.bb-review-'+op).click();
    button(label,r.menu).click();await idle();
    assert.deepEqual(writes.at(-1).body,{threadResolved:resolved,version});
    assert.equal(r.threads.find(t=>t.id===26).resolved,resolved);
  }
  button('Комментарий к PR',await sheet()).click();
  type('public general');
  button('Опубликовать сразу').click();await idle();
  assert.deepEqual(writes.at(-1).body,{text:'public general'});
  assert.equal(r.historyStats.general,1);
  const menu=await sheet(), select=menu.querySelector('select');
  select.value='APPROVED';fire(select,'change');
  button('Отправить решение',menu).click();
  button('Отправить',r.menu).click();await idle();
  assert.equal(state.status,'APPROVED');
  assert.equal(writes.length,5);
});

test('draft permission failure, disabled synthetic clicks, redrawing and ambiguous write do not lose the message or replay it',async t=>{
  const {r,idle,type,button,writes,state}=await session(t);
  state.noReview=true;
  const file=r.files[0];
  file.body.querySelector('.bb-review-reply').click();
  const box=type('keep this text');
  r.change({mode:'split'});
  assert.ok(r.panel.contains(box));
  fire(button('Опубликовать сразу'),'click',{isTrusted:false});
  button('В черновики').click();await idle();
  assert.equal(writes.length,0);
  assert.equal(button('В черновики').disabled,true);
  assert.equal(box.value,'keep this text');
  state.failure=503;
  button('Опубликовать сразу').click();await idle();
  assert.equal(writes.length,1);
  assert.equal(box.value,'keep this text');
  assert.ok(r.panel.contains(box));
  assert.equal(button('Опубликовать сразу').disabled,true);
  assert.match(r.notice.textContent,/подтвердить результат/);
  assert.equal(r.actions.control.disabled,true);
});

test('an additional server draft prevents publication of the previously displayed list',async t=>{
  const {r,idle,type,button,sheet,drafts,writes}=await session(t);
  button('Комментарий к PR',await sheet()).click();
  type('draft one');button('В черновики').click();await idle();
  button('Опубликовать всё (1)',await sheet()).click();
  drafts.push({...drafts[0],id:99,text:'another draft'});
  button('Отправить',r.menu).click();await idle();
  assert.equal(writes.length,1);
  assert.equal(drafts.length,2);
  assert.match(r.notice.textContent,/Список черновиков изменился/);
});

test('commit selection is opt-in, read only and scoped to one parent, returning restores the full review',async t=>{
  const head='a'.repeat(40),parent='b'.repeat(40);
  const headers={'X-AUSERNAME':'reviewer'}, json=value=>Response.json(value,{headers});
  const state={total:3,override:async req=>{
    const part=req.pathname.split('/pull-requests/17')[1];
    if(part==='/commits')return json({values:[{id:head,parents:[{id:parent}],message:'Selected change'}],isLastPage:true});
    const result=response(req,state);
    if(part==='.diff'||part==='/activities')return result;
    const value=await result.json();
    if(!part)value.fromRef.latestCommit=head;
    if(value.toHash){
      value.toHash=head;
      if(req.searchParams.has('sinceId'))value.fromHash=parent;
    }
    return json(value);
  }};
  const {review:r,requests,idle}=await open(t,state);
  assert.equal(requests.length,6);
  r.range.click();
  for(let i=0;i<50&&!r.menu.querySelector('.commit-choice');i++)await tick();
  const entry=r.menu.querySelector('.commit-choice');
  assert.match(entry.textContent,/Selected change/);
  const before=r.files[0].key;
  entry.click();
  await idle();
  assert.ok(r.snapshot.range);
  assert.notEqual(before,r.files[0].key);
  assert.ok(r.actions.control.hidden);
  assert.equal(requests.filter(({req})=>req.pathname.endsWith('/review')).length,1);
  assert.ok(r.comments.hidden);
  assert.ok(r.viewport.querySelector('.bb-row'));
  assert.ok(!r.viewport.querySelector('.bb-comment-line'));
  assert.equal(requests.filter(({req})=>req.pathname.endsWith('.diff')).length,1);
  assert.equal(requests.find(({req})=>req.pathname.includes('/diff/')).req.searchParams.get('sinceId'),parent);
  r.range.click();
  r.menu.querySelector('[aria-label="Все изменения PR"]').click();
  await idle();
  assert.equal(r.files[0].key,before);
  assert.equal(r.actions.control.hidden,false);
  assert.equal(r.comments.hidden,false);
  assert.ok(r.viewport.querySelector('.bb-comment-line'));
  assert.equal(requests.filter(({req})=>req.pathname.endsWith('.diff')).length,2);
  assert.equal(requests.filter(({req})=>req.pathname.endsWith('/review')).length,2);
  assert.ok(requests.every(({options})=>options.method==='GET'));
});

test('missing file matches are accounted for without guessing a line or hiding the discussion',async t=>{
  const {r,messages,idle,events}=await session(t);
  const pos=messages[0].commentAnchor;
  for(const anchor of [null,{...pos,orphaned:true},{...pos,toHash:'old'},{...pos,path:'not-in-current-diff'}])
    messages.push({comment:{id:100+messages.length,version:1,text:'note'},commentAnchor:anchor});
  await r.getThreads(r.client,r.operation.signal);await idle();
  const {threads,matched,general,stale,revision,noPath}=events.filter(e=>e.kind==='history').at(-1);
  assert.deepEqual({threads,matched,general,stale,revision,noPath},{threads:6,matched:2,general:1,stale:1,revision:1,noPath:1});
  assert.equal(r.files[0].threads.length,2);
  r.comments.click();
  assert.equal(r.menu.querySelectorAll('.thread-entry').length,6);
});

test('denied /review does not enable draft commands or prevent a standalone decision',async t=>{
  const {r,idle,sheet,type,button,writes,state}=await session(t);
  state.noReview=true;
  const menu=await sheet();
  assert.match(menu.textContent,/Список черновиков недоступен/);
  const select=menu.querySelector('select');
  select.value='NEEDS_WORK';
  fire(select,'change');
  button('Отправить решение',menu).click();
  button('Отправить',r.menu).click();
  await idle();
  assert.equal(writes.length,1);
  assert.equal(writes[0].part,'/participants/reviewer');
  r.files[0].body.querySelector('.bb-review-reply').click();
  const box=type('private until explicit action');
  assert.equal(r.actions.editor.querySelector('[aria-label="В черновики"]'),null);
  fire(box,'keydown',{key:'Enter',metaKey:true,isTrusted:true});
  await idle();
  assert.equal(writes.length,1);
});

const revisions=['a','b','c','d'].map(letter=>letter.repeat(40));
const history=revisions.map((id,i)=>({id,message:'Commit '+i,parents:i<3?[{id:revisions[i+1]}]:[]}));
async function comparisonMenu(r){
  r.range.click();
  for(let i=0;i<100&&!r.menu?.querySelector('.commit-choice');i++)await tick();
  assert.ok(r.menu?.querySelector('.commit-choice'));
  return label=>r.menu.querySelector('[aria-label="'+label+'"]');
}

test('re-review compares only known revisions, keeps the full progress and identifies changed files',async t=>{
  const [head,previous,reviewed]=revisions;
  const {review:r,requests,records,idle,state}=await open(t,{total:3,user:'anna',commits:history.slice(1),reviewed});
  const firstKey=r.files[0].key;
  assert.equal(records[r.progress.visit].head,previous);
  assert.doesNotMatch(JSON.stringify(records),/anna|orders|service|корзина/);
  let choose=await comparisonMenu(r);
  assert.equal(choose('С последнего посещения').disabled,true);
  r.dismiss();
  r.setViewed(r.files[0],true);
  await idle();
  r.setViewed(r.files[1],true);
  await idle();
  state.commits=history;
  state.revision=2;
  await r.check();
  assert.match(r.notice.textContent,/новые коммиты/);
  r.notice.querySelector('button').click();
  await idle();
  assert.deepEqual(r.files.map(f=>f.viewed),[false,true,false]);
  assert.notEqual(r.files[0].key,firstKey);
  assert.deepEqual(r.files.map(f=>!!f.updated),[true,false,false]);
  assert.equal(r.treePanel.querySelectorAll('.bt-updated').length,1);
  r.filterButton.click();
  r.menu.querySelector('[aria-label="Новые и изменённые · 1"]').click();
  assert.equal(r.feed.files.length,1);
  const scopes=new Set();
  for(const [label,start] of [['С последнего посещения',previous],['С моего ревью',reviewed]]){
    choose=await comparisonMenu(r);
    assert.equal(choose(label).disabled,false);
    choose(label).click();
    await idle();
    assert.equal(r.caption.textContent,label);
    assert.equal(r.snapshot.from,start);
    assert.equal(r.snapshot.to,head);
    assert.equal(r.total.textContent,'2');
    assert.equal(r.actions.available(),false);
    assert.ok(r.readOnly.hidden===false&&r.actions.control.hidden&&r.comments.hidden);
    scopes.add(r.files[0].key);
    assert.equal(Object.keys(records).filter(k=>k.startsWith('visit:')).length,1);
  }
  for(const base of [previous,reviewed]){
    choose=await comparisonMenu(r);
    choose('Диапазон коммитов').click();
    const start=choose('Начальный коммит'),end=choose('Конечный коммит');
    start.value=end.value=head;
    fire(end,'change');
    assert.ok(choose('Сравнить').disabled);
    start.value=base;
    fire(start,'change');
    choose('Сравнить').click();
    await idle();
    assert.equal(r.snapshot.from,base);
    assert.equal(r.snapshot.to,head);
    scopes.add(r.files[0].key);
  }
  assert.equal(scopes.size,4);
  choose=await comparisonMenu(r);
  choose('Все изменения PR').click();
  await idle();
  assert.equal(r.files[1].viewed,true);
  assert.equal(r.actions.available(),true);
  assert.equal(r.previousVisit.head,previous);
  assert.equal(records[r.progress.visit].head,head);
  assert.ok(requests.every(({options})=>options.method==='GET'));
});

test('missing review baseline after a force-push never becomes an arbitrary range request',async t=>{
  const {review:r,requests}=await open(t,{total:3,user:'anna',commits:history.slice(0,2),reviewed:revisions[3]});
  const choose=await comparisonMenu(r);
  const before=requests.length;
  assert.match(choose('С моего ревью').textContent,/уже нет/);
  choose('С моего ревью').click();
  assert.equal(r.snapshot.range,undefined);
  assert.equal(requests.length,before);
});

test('returning to Changes refreshes personal drafts and new replies without replacing an editor',async t=>{
  const {review:r,requests,records,state,idle}=await open(t,{total:3,user:'anna',commits:history});
  const current=records[r.progress.visit];
  assert.equal(current.latest,27);
  const api=url.replace('/overview','').replace('/projects/','/rest/api/1.0/projects/');
  state.activity=(await response(api+'/activities',state).json()).values;
  const parent=state.activity[0].comment;
  parent.comments.push({id:38,author:{name:'bob'},text:'later answer',createdDate:Date.now()});
  state.activity.push({comment:{id:40,author:{name:'alice'},text:'irrelevant'}});
  state.drafts=[{id:26,comments:[{id:42,text:'private answer',state:'PENDING',version:0,author:{name:'anna'}}]}];
  const before=requests.length;
  fire(document,'visibilitychange');
  while(r.checking)await tick();
  await idle();
  assert.deepEqual(requests.slice(before).map(({req})=>req.pathname.slice(new URL(api).pathname.length)),['','/activities','/review']);
  assert.equal(records[r.progress.visit].latest,40);
  assert.equal(r.threads.filter(t=>t.newReply).length,1);
  assert.equal(r.actions.drafts.length,1);
  assert.ok(r.comments.classList.contains('has-replies'));
  r.comments.click();
  const select=label=>r.menu.querySelector('[aria-label="'+label+'"]').click();
  select('Новые ответы');
  assert.match(r.menu.textContent,/later answer/);
  assert.equal(r.menu.querySelectorAll('.thread-entry').length,1);
  select('Мои обсуждения');
  assert.doesNotMatch(r.menu.textContent,/irrelevant/);
  select('Мои черновики');
  assert.match(r.menu.textContent,/private answer/);
  select('Изменить черновик');
  assert.equal(r.actions.editor.querySelector('textarea').value,'private answer');
  r.actions.editor.querySelector('textarea').value='unfinished edit';
  const after=requests.length;
  await r.check();
  assert.equal(requests.length,after);
  assert.equal(r.actions.editor.querySelector('textarea').value,'unfinished edit');
  r.actions.editor.querySelector('textarea').value='';
  r.actions.leave();
  state.drafts=[];
  await r.check();
  await idle();
  assert.equal(r.actions.drafts.length,0);
  assert.equal(r.threads.some(t=>t.hasDraft),false);
  assert.doesNotMatch(JSON.stringify(records),/private answer|later answer|alice/);
  assert.ok(requests.every(({options})=>options.method==='GET'));
});

test('toolbar search covers unmounted files, keeps matches local and closes with Escape',async t=>{
  const {review:r,requests,idle,records}=await open(t,{total:112});
  const before=requests.length;
  const search=r.search;
  fire(r.viewport,'keydown',{key:'f',metaKey:true});
  assert.equal(search.bar.hidden,false);
  search.input.value='product_id=8603,';
  fire(search.input,'input');
  assert.equal(requests.length,before);
  await search.run(1);
  await idle();
  assert.equal(search.matches.length,1);
  assert.equal(r.feed.active,r.files[86]);
  assert.equal(r.files[86].body.querySelector('.bb-hit').textContent,'product_id=8603,');
  assert.equal(requests.length,before);
  assert.doesNotMatch(JSON.stringify(records),/product_id/);
  fire(search.input,'keydown',{key:'Escape'});
  assert.equal(search.bar.hidden,true);
  assert.equal(r.viewport.querySelector('.bb-hit'),null);
  fire(r.treePanel.querySelector('input'),'keydown',{key:'f',ctrlKey:true});
  assert.equal(search.bar.hidden,true);
});

test('a late search cannot move to another snapshot and the automatic fold can be turned off',async t=>{
  const {review:r,idle}=await open(t);
  const first=r.files[0];
  r.options.click();
  r.menu.querySelector('[aria-label="Сворачивать просмотренные"]').click();
  r.setViewed(first,true);
  assert.equal(first.folded,false);
  assert.equal(r.feed.active,first);
  let done;
  r.feed.searchFile=()=>new Promise(resolve=>{done=resolve;});
  r.search.open();
  r.search.input.value='return';
  const pending=r.search.run(1);
  r.refresh.click();
  await idle();
  done({matches:[{side:'new',line:15}],partial:false});
  await pending;
  assert.equal(r.search.bar.hidden,true);
  assert.equal(r.files[0].folded,false);
  assert.equal(r.feed.search,null);
});

test('links preserve rename paths and revision, and private drafts do not have a public link',async t=>{
  const {review:r}=await open(t,{total:16,drafts:[{id:39,version:1,state:'PENDING',author:{name:'reviewer'},text:'note'}]});
  const copied=[];
  r.copy=value=>copied.push(value);
  const file=r.files.at(-1);
  r.copyLine(file,'old',14);
  r.copyLine(file,'new',15);
  assert.ok(copied[0].endsWith('/browse/src/legacy/report.py?at=base#14'));
  assert.ok(copied[1].endsWith('/browse/'+file.path.split('/').map(encodeURIComponent).join('/')+'?at=head-1#15'));
  r.comments.click();
  const links=r.menu.querySelectorAll('[aria-label="Скопировать ссылку на обсуждение"]');
  assert.equal(links.length,2);
  links[0].click();
  assert.match(copied[2],/pull-requests\/17\/overview\?commentId=(\d+)#comment-\1$/);
});
