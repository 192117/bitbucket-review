import test from 'node:test';
import assert from 'node:assert/strict';
import {runInNewContext} from 'node:vm';
import {readPackage as read,version} from './package.mjs';
import {installDOM} from './dom.mjs';

const origin='https://code.example.invalid:8443',base=origin+'/team/bb';
const popup={url:'chrome-extension://fixture/popup.html'};
const web=base+'/projects/TEST/repos/cart/pull-requests/3';
const current={id:71,url:web+'/diff?token=private#comment'};
const page={frameId:0,tab:current,url:current.url};
const tick=()=>new Promise(resolve=>setImmediate(resolve));
const entry=(id=3,other={})=>({
  id,title:'Private review '+id,state:'OPEN',updatedDate:Date.now()-400000,
  author:{user:{name:'bob',displayName:'Bob Smith'}},
  reviewers:[{user:{name:'me',id:10},status:'UNAPPROVED',lastReviewedCommit:'a'.repeat(40)}],
  fromRef:{latestCommit:'b'.repeat(40)},toRef:{repository:{slug:'cart',project:{key:'TEST'}}},
  links:{self:[{href:'https://other.invalid/danger'}]},...other
});
const json=(values,extra={},headers={'X-AUSERNAME':'me'})=>Response.json({values,isLastPage:true,...extra},{headers});

async function harness(fetch,granted=true){
  const document=installDOM(),nodes={},local={serverOrigin:origin,prefs:{width:300}},session={},opened=[];
  for(const [,tag,id] of read('popup.html').matchAll(/<(\w+)[^>]* id="([\w-]+)"/g))nodes[id]=document.createElement(tag);
  document.getElementById=id=>nodes[id];
  const store=data=>({get:async()=>structuredClone(data),set:async values=>Object.assign(data,structuredClone(values))});
  let worker,time=1750000000000;
  const event={addListener(){}};
  const send=(msg,sender=popup)=>new Promise(resolve=>{
    if(worker(msg,sender,r=>resolve(structuredClone(r)))!==true)resolve(null);
  });
  const chrome={
    runtime:{getManifest:()=>({version}),getURL:()=>popup.url,onInstalled:event,onStartup:event,
      onMessage:{addListener:fn=>{worker=fn;}},sendMessage:msg=>send(msg)},
    permissions:{onRemoved:event,onAdded:event,contains:async()=>granted},
    scripting:{getRegisteredContentScripts:async()=>[],registerContentScripts:async()=>{}},
    tabs:{query:async()=>[current],create:async opts=>({id:opened.push(opts.url)}),sendMessage:async()=>true},
    storage:{local:store(local),session:store(session)}
  };
  runInNewContext(read('worker.js'),{chrome,URL,Date:{now:()=>time}});
  runInNewContext(read('popup.js'),{document,chrome,URL,fetch,AbortController,AbortSignal,TextDecoder,
    setTimeout:(f,n)=>{time+=n;setImmediate(f);}});
  await tick();
  return {nodes,local,session,opened,send,advance:ms=>{time+=ms;},revoke:()=>{granted=false;}};
}

test('one session request on opening, local search and settings, new source SHA only for my own review',async()=>{
  const requests=[];
  const {nodes,local,session}=await harness(async(url,options)=>{
    requests.push({url,options});
    return json([entry(),entry(4,{reviewers:[{user:{name:'other'},lastReviewedCommit:'a'.repeat(40)}]}),
      entry(5,{fromRef:{latestCommit:'a'.repeat(40)}}),entry(6,{draft:true}),entry(7,{state:'DECLINED'}),
      entry(8,{toRef:{repository:{slug:'../x',project:{key:'TEST'}}}})]);
  });
  assert.equal(requests.length,1);
  const {url,options}=requests[0];
  assert.equal(url,base+'/rest/api/1.0/dashboard/pull-requests?state=OPEN&role=REVIEWER&participantStatus=UNAPPROVED&start=0&limit=25');
  assert.equal(options.credentials,'include');
  assert.equal(options.redirect,'manual');
  assert.equal(options.referrerPolicy,'no-referrer');
  assert.equal(nodes.list.children.length,3);
  assert.match(nodes.list.children[0].textContent,/Новый коммит/);
  assert.doesNotMatch(nodes.list.children[1].textContent+nodes.list.children[2].textContent,/Новый коммит/);
  nodes.find.value='#5';
  nodes.find.oninput();
  assert.equal(nodes.list.children.length,1);
  assert.match(nodes.list.textContent,/cart · #5/);
  assert.equal(requests.length,1);
  nodes.settings.onclick();
  nodes.compact.checked=true;
  await nodes.compact.onchange();
  nodes.theme.value='dark';
  await nodes.theme.onchange();
  nodes.back.onclick();
  assert.deepEqual(local,{serverOrigin:origin,serverBase:base,compactInbox:true,prefs:{width:300,theme:'dark'}});
  assert.doesNotMatch(JSON.stringify(session),/cart|private|token|TEST|Bob|https|review/i);
  assert.equal(nodes.record.hidden,true);
});

test('paging uses server cursors across empty pages, ignores duplicate PRs and never combines accounts',async()=>{
  const calls=[];
  const {nodes}=await harness(async url=>{
    calls.push(url);
    if(calls.length===1)return json([entry(1,{draft:true})],{isLastPage:false,nextPageStart:51});
    if(calls.length===2)return json([entry(),entry()],{isLastPage:false,nextPageStart:90});
    return json([entry(4)],{}, {'X-AUSERNAME':'someone'});
  });
  assert.equal(nodes.more.hidden,false);
  await nodes.more.onclick();
  assert.match(calls[1],/start=51/);
  assert.equal(nodes.list.children.length,1);
  assert.equal(nodes.count.textContent,'1+');
  await nodes.more.onclick();
  assert.match(calls[2],/start=90/);
  assert.equal(nodes.list.children.length,0);
  assert.match(nodes['list-state'].textContent,/Аккаунт/);
});

test('role changes request once, ignore late replies, and do not infer my review without an identity',async()=>{
  const calls=[];
  let finish;
  const {nodes}=await harness(async url=>{
    calls.push(url);
    if(calls.length===1)return new Promise(resolve=>{finish=resolve;});
    return json([entry(5)],{},{});
  });
  const author=nodes.author.onchange();
  finish(json([entry(9)]));
  await author;
  assert.match(calls[1],/role=AUTHOR/);
  assert.equal(nodes.list.children.length,1);
  assert.doesNotMatch(nodes.list.textContent,/#9|Новый коммит/);
  await nodes.member.onchange();
  assert.doesNotMatch(calls[2],/role=|participantStatus/);
  await nodes.refresh.onclick();
  assert.equal(calls.length,4);
});

test('only an authorized popup can open a canonical PR, once, in its own new tab',async()=>{
  const {nodes,opened,send,revoke,advance}=await harness(async()=>json([entry()]));
  const open={action:'inbox-open',web};
  assert.equal(await send(open,page),null);
  for(const value of [web+'?x',web+'#fragment',web.replace(base,origin),web.replace('cart','..'),web.replace(origin,origin+'.other.invalid')]){
    assert.deepEqual(await send({...open,web:value}),{});
  }
  await nodes.list.firstElementChild.onclick();
  assert.deepEqual(opened,[web+'/overview']);
  const ready={action:'report-ready'};
  assert.deepEqual(await send(ready,page),{});
  const sender={...page,tab:{id:1}};
  assert.deepEqual(await send(ready,{...sender,frameId:1}),{});
  assert.deepEqual(await send(ready,sender),{open:web});
  assert.deepEqual(await send(ready,sender),{});
  await send(open);
  advance(31000);
  assert.deepEqual(await send(ready,{...sender,tab:{id:2}}),{});
  revoke();
  assert.deepEqual(await send(open),{});
});

test('disabled means no dashboard, 429 shares the tab budget, auth and pagination errors stay actionable',async()=>{
  let calls=0;
  await harness(async()=>{calls++;},false);
  assert.equal(calls,0);
  const {nodes,send,advance}=await harness(async()=>{
    calls++;
    if(calls===1)return new Response(null,{status:429,headers:{'Retry-After':'45'}});
    if(calls===2)return new Response('<private>',{headers:{'Content-Type':'text/html'}});
    return json([entry()],{isLastPage:false,nextPageStart:0});
  });
  assert.match(nodes['list-state'].textContent,/частоту/);
  assert.deepEqual(await send({action:'api-acquire'},page),{retryAfter:45000});
  await nodes.refresh.onclick();
  assert.equal(calls,1);
  advance(45000);
  await nodes.refresh.onclick();
  assert.match(nodes['list-state'].textContent,/Войдите/);
  await nodes.refresh.onclick();
  assert.match(nodes['list-state'].textContent,/Не удалось/);
  assert.equal(nodes.more.hidden,true);
});
