import test from 'node:test';
import {readFileSync} from 'node:fs';
import assert from 'node:assert/strict';
import '../src/patch.js';
import '../src/api.js';

const {Client, parseRoute, matchThread} = globalThis.BBRApi;
const origin = 'https://code.example.invalid:8443';
globalThis.location = {origin};
globalThis.chrome = {runtime:{sendMessage:async msg=>msg.action==='api-acquire'?{lease:1}:{accepted:true}}};
const base = origin + '/bb';
const resource = '/projects/TEAM/repos/demo/pull-requests/42';
const web = base + resource;
const api = base + '/rest/api/1.0' + resource;
const route = parseRoute(web + '/overview?skip=true#comment-10');
const pr = {
  id: 42, version: 5, title: 'Changes', state: 'OPEN',
  fromRef: {latestCommit: 'head', repository: {slug: 'fork'}},
  toRef: {latestCommit: 'target', repository: {slug: 'demo', project: {key: 'TEAM'}}}
};
const hashes = {fromHash:'base', toHash:'head'};
const item = {
  path: {components:['lib', 'заказ #%+.py']}, type: 'MOVE', srcPath: {toString:'legacy/order file.py'},
  contentId:'new', fromContentId:'old', executable:true, srcExecutable:false
};
const file = {path:'lib/заказ #%+.py',oldPath:'legacy/order file.py',before:'old',after:'new',
  executable:true,oldExecutable:false,nodeType:'FILE',type:'MOVE'};
const snapshot = {files:[file],from:'base',to:'head',partial:false};
const segments = [
  {type:'CONTEXT', lines:[{source:7,destination:11,line:'class Order:'}]},
  {type:'REMOVED', lines:[{source:8,destination:12,line:'    pass'}]},
  {type:'ADDED', lines:[{source:9,destination:12,line:'    amount = 0'}, {source:9,destination:13,line:'',noNewline:true}]}
];
const patch = {...hashes, diffs:[{source:item.srcPath,destination:item.path,hunks:[{segments}]}]};
const dataPage = (values, extra={}) => ({values, isLastPage:true,...extra});
const diffPage = (values, extra={}) => dataPage(values, {...hashes,...extra});
const reply = (data, name='reviewer') => Response.json(data, {headers:name ? {'X-AUSERNAME':name} : {}});

// No request can leave this file. Every read must consume a declared mock.
function server(...responses) {
  const calls = [];
  globalThis.fetch = async (url, opts) => {
    calls.push({url, opts});
    if (responses.length === 0) throw new Error('Unplanned fetch');
    const result = responses.shift();
    if (result instanceof Error) throw result;
    return result instanceof Response ? result : reply(result);
  };
  return calls;
}

test('PR routes use one trusted HTTPS installation and one numeric PR', () => {
  assert.deepEqual(route, {base,project:'TEAM',repo:'demo',id:42,web});
  for (const suffix of ['', '/', '/diff/path/to/file.py', '/commits', '/overview']) {
    assert.deepEqual(parseRoute(web+suffix),route);
  }
  for (const bad of [web+'oops', web+'/browse', web.replace('https:', 'http:'),
    web.replace('TEAM','foo%2Fbar'), web.replace('TEAM','foo%5Cbar'), web.replace('42','0'),
    web.replace('code.', 'self@code.'),web.replace('42','999999999999999999999'), 'text']) {
    assert.equal(parseRoute(bad),null);
  }
  assert.throws(() => new Client(parseRoute(web.replace('code.', 'elsewhere.'))),{code:'data'});
  assert.throws(() => new Client({...route, base: origin + '/wrong'}),{code:'data'});
});

test('only the current account supplies the last reviewed commit and commits keep optional metadata',async()=>{
  const id='a'.repeat(40), parent='b'.repeat(40), date=1771000000000;
  const me={user:{name:'Reviewer',slug:'review-user'},lastReviewedCommit:parent};
  const other={user:{name:'other',slug:'reviewer'},lastReviewedCommit:id};
  for(const field of ['participants','reviewers','author']){
    server({...pr,reviewers:[other],[field]:field==='author'?me:[other,me]});
    assert.equal((await new Client(route).pull()).lastReviewedCommit,parent);
  }
  server({...pr,participants:[other,{...me,lastReviewedCommit:'invalid'}]},
    reply({...pr,participants:[me]},null),
    dataPage([{id,parents:[{id:parent}],author:{displayName:'Team member'},authorTimestamp:date},
      {id:parent,author:{name:'developer'},committerTimestamp:date-1}]));
  assert.equal((await new Client(route).pull()).lastReviewedCommit,'');
  assert.equal((await new Client(route).pull()).lastReviewedCommit,'');
  assert.deepEqual(await new Client(route).commits({source:id}),[
    {id,parent,message:'',author:'Team member',date},
    {id:parent,parent:'',message:'',author:'developer',date:date-1}
  ]);
});

test('server marker wins, duplicates collapse, paths encode once, GET stays local', async () => {
  const calls = server(pr, diffPage([item],{start:0,size:1,isLastPage:false,nextPageStart:10}),
    diffPage([item],{start:10}), pr,patch);
  const c = new Client(route);
  const pull = await c.pull();
  const updates = [];
  const snap = await c.changes(pull,s=>updates.push(s));
  assert.deepEqual(snap,snapshot);
  assert.deepEqual(updates.map(p=>p.partial),[true,false]);
  assert.equal(c.user,'reviewer');
  const diff = await c.diff(snap,file,undefined,20);
  assert.equal(diff.hunks[0].header,'@@ -7,2 +11,3 @@');
  assert.deepEqual(diff.hunks[0].lines.map(l=>[l.old,l.new,l.text]),[
    [7,11,'class Order:'],[8,null,'    pass'],[null,12,'    amount = 0'],[null,13,'']
  ]);
  assert.equal(diff.hunks[0].lines.at(-1).noNewline,true);
  assert.equal(diff.added,2);
  assert.equal(diff.removed,1);
  assert.deepEqual(calls.map(c=>c.url),[api,api+'/changes?start=0&limit=250',api+'/changes?start=10&limit=250',
    api,api+'/diff/lib/'+encodeURIComponent('заказ #%+.py')+'?srcPath=legacy%2Forder+file.py&contextLines=20']);
  for (const {opts} of calls) {
    assert.equal(opts.method,'GET');
    assert.equal(opts.credentials,'same-origin');
    assert.equal(opts.cache,'no-store');
    assert.equal(opts.mode,'same-origin');
    assert.equal(opts.redirect,'manual');
    assert.equal(opts.headers.Authorization,undefined);
  }
});

test('malformed paths and mixed paths and revisions cannot become a valid diff',async()=>{
  for (const path of ['bad/../x','/absolute','../out','folder//file','f\\a','x/./a']) {
    const calls = server();
    await assert.rejects(new Client(route).diff(snapshot,{...file,path}),{code:'data'});
    assert.equal(calls.length,0);
  }
  for (const payload of [{...patch,fromHash:'mismatch'}, {...patch,toHash:'next'},
    {...patch,diffs:[{...patch.diffs[0],source:'other.py'}]}]) {
    server(payload);
    await assert.rejects(new Client(route).diff(snapshot,file),{code:'stale'});
  }
  server({...pr,id:99});
  await assert.rejects(new Client(route).pull(),{code:'data'});
});

test('missing, repeated, inconsistent and truncated pages remain partial', async()=>{
  for(const first of [{isLastPage:false}, {isLastPage:false,nextPageStart:0}, {size:4}, {truncated:true}]) {
    server(diffPage([item],first),pr);
    const snap=await new Client(route).changes({source:'head',target:'target'});
    assert.ok(snap.partial);
  }
  server(dataPage([],{isLastPage:false,nextPageStart:7}),dataPage([],{isLastPage:false,nextPageStart:7}));
  assert.deepEqual(await new Client(route).activities(),{threads:[],partial:true});
});

test('moving source or destination invalidates the snapshot, new PR version alone does not',async()=>{
  const pull = {source:'head',target:'target',version:4};
  for (const changed of [{fromRef:{latestCommit:'new'}},{toRef:{...pr.toRef,latestCommit:'new'}}]) {
    server(diffPage([item]),{...pr,...changed});
    await assert.rejects(new Client(route).changes(pull),{code:'stale'});
  }
  server(diffPage([item]),pr);
  assert.deepEqual(await new Client(route).changes(pull),snapshot);
  server(diffPage([item],{isLastPage:false,nextPageStart:15}),diffPage([],{fromHash:'different'}));
  await assert.rejects(new Client(route).changes(pull),{code:'stale'});
});

test('nested truncation, binary, ambiguous empty, mode and explicit expansion',async()=>{
  for (const level of ['patch','file','hunk','segment','line']) {
    const data=structuredClone(patch);
    const d=data.diffs[0],h=d.hunks[0],s=h.segments[0];
    ({patch:data,file:d,hunk:h,segment:s,line:s.lines[0]})[level].truncated=true;
    server(data);
    assert.ok((await new Client(route).diff(snapshot,file)).truncated);
  }
  server({...hashes,diffs:[{binary:true}]},{...hashes,diffs:[]},{...hashes,diffs:[]});
  const c = new Client(route);
  assert.ok((await c.diff(snapshot,file)).binary);
  await assert.rejects(c.diff(snapshot,file),{code:'data'});
  assert.ok((await c.diff(snapshot,{...file,after:file.before})).empty);
  const large = {...patch,padding:'x'.repeat(1024*1024)};
  const excessive = {...patch,padding:'x'.repeat(5*1024*1024)};
  server(large,large,excessive);
  await assert.rejects(c.diff(snapshot,file),{code:'large'});
  assert.ok((await c.diff(snapshot,file,undefined,undefined,true)).bytes>1024*1024);
  await assert.rejects(c.diff(snapshot,file,undefined,undefined,true),{code:'data'});
});

const anchor = {path:file.path,line:8,fileType:'FROM',lineType:'REMOVED',diffType:'EFFECTIVE'};
test('refresh reads the visible history depth with fresh cursors, authors and no private replies',async()=>{
  const c=new Client(route);
  const next=(comment,nextPageStart)=>dataPage([{comment}],{isLastPage:false,nextPageStart});
  const first={id:1,version:0,text:'old',createdDate:23,author:{name:'Reviewer'}};
  const second={id:2,text:'older',author:{slug:'other'}};
  const newer={...first,version:1,text:'updated',comments:[
    {id:4,text:'reply',author:{name:'other'},createdDate:24},
    {id:5,text:'private',author:{name:'other'},state:'PENDING'},
    {id:6,text:'private',author:{name:'reviewer'},pending:true}
  ]};
  const calls=server(next(first,9),next(second,17),next(newer,11),next(second,21),dataPage([{comment:first}]));
  await c.activities(true);
  const old=await c.activities(true);
  assert.equal(old.threads.length,2);
  const refreshed=await c.activities(true,true);
  assert.equal(refreshed.more,true);
  assert.equal(refreshed.threads.length,2);
  const mine=refreshed.threads.find(t=>t.id===1);
  assert.equal(mine.mine,true);
  assert.equal(mine.login,'Reviewer');
  assert.equal(mine.date,23);
  assert.equal(mine.text,'updated');
  assert.deepEqual(mine.replies.map(r=>[r.id,r.mine,r.login,r.date]),[[4,false,'other',24]]);
  assert.doesNotMatch(JSON.stringify(refreshed),/private/);
  assert.equal(old.threads.find(t=>t.id===1).text,'old');
  const all=await c.activities(true);
  assert.equal(all.partial,false);
  assert.equal(all.threads.find(t=>t.id===1).text,'updated');
  assert.deepEqual(calls.map(call=>new URL(call.url).searchParams.get('start')),['0','9','0','11','21']);
});

test('a failed refresh preserves the previous activities cursor',async()=>{
  const c=new Client(route);
  const calls=server(dataPage([{comment:{id:4}}],{isLastPage:false,nextPageStart:12}),
    new Response(null,{status:403}),dataPage([{comment:{id:5}}]));
  await c.activities(true);
  await assert.rejects(c.activities(true,true),{code:'denied'});
  assert.deepEqual((await c.activities(true)).threads.map(t=>t.id),[4,5]);
  assert.equal(new URL(calls.at(-1).url).searchParams.get('start'),'12');
});

test('events collect nested and repeated replies, drop unpublished and deleted content, preserve file comments',async()=>{
  const c = new Client(route);
  server(dataPage([
    {comment:{id:5,text:'new',parent:{id:4},version:2}},
    {comment:{id:6,text:'removed'},commentAction:'DELETED'},
    {comment:{id:9,text:'not posted',state:'PENDING'}}
  ],{isLastPage:false,nextPageStart:99}),dataPage([
    {comment:{id:6,text:'removed'}},
    {comment:{id:4,text:'old line',threadResolved:true,author:{displayName:'Reviewer'},comments:[
      {id:5,text:'old reply',version:1}
    ]},commentAnchor:anchor,diff:hashes},
    {comment:{id:10,text:'whole file'},commentAnchor:{path:file.path}},
    {comment:{id:11,text:'general'}}
  ]),patch);
  const {threads,partial}=await c.activities();
  assert.equal(partial,false);
  assert.deepEqual(threads.map(t=>t.id),[4,10,11]);
  assert.equal(threads[0].author,'Reviewer');
  assert.equal(threads[0].replies.length,1);
  assert.equal(threads[0].replies[0].text,'new');
  assert.equal(threads[0].resolved,true);
  const diff=await c.diff(snapshot,file);
  const match=a=>matchThread({anchor:a},snapshot,file,diff);
  const old=threads[0].anchor;
  assert.deepEqual(match(old),{side:'old',line:8});
  assert.equal(match(threads[1].anchor),'file');
  assert.equal(match(threads[2].anchor),null);
  assert.deepEqual(match({...old,path:file.oldPath}),{side:'old',line:8});
  assert.deepEqual(match({...old,line:12,fileType:'TO',lineType:'ADDED'}),{side:'new',line:12});
  for (const fields of [{line:55},{lineType:'ADDED'},{fileType:'TO'},{stale:true},{from:'moved'},{from:'',to:''}]) {
    assert.equal(match({...old,...fields}),null);
  }
  assert.equal(matchThread(threads[0],snapshot,file,{...diff,truncated:true}),null);
});

test('broken parents remain visible separately and marked incomplete',async()=>{
  server(dataPage([{comment:{id:1,parent:{id:2}}},{comment:{id:2,parent:{id:1}}},{comment:{id:3,parent:{id:9}}}]));
  const {threads,partial}=await new Client(route).activities();
  assert.ok(partial);
  assert.equal(threads.length,3);
  assert.ok(threads.every(t=>t.anchor.stale));
});

test('auth failures, account changes, cancellation and backoff stop stale reads',async()=>{
  for (const [response,code] of [[new Response(null,{status:401}),'auth'],[new Response(null,{status:403}),'denied'],
    [new Response(null,{status:404}),'missing'], [new Response(null,{status:302}),'auth'],
    [new Response('<html>SSO</html>'),'auth'],[reply(pr,'anonymous'),'auth']]) {
    server(response);
    await assert.rejects(new Client(route).pull(),{code});
  }
  const c = new Client(route);
  const calls = server(reply(pr,'one'),reply(pr,'two'),new Response(null,{status:429,headers:{'Retry-After':'60'}}));
  await c.pull();
  await assert.rejects(c.pull(),{code:'user'});
  await assert.rejects(c.pull(),{code:'limit',retryAfter:60000});
  await assert.rejects(c.pull(),{code:'limit'});
  assert.equal(calls.length,3);
  const cancel = new AbortController();
  cancel.abort();
  await assert.rejects(new Client(route,cancel.signal).pull(),{name:'AbortError'});
  const delayed = server(new Response(null,{status:503}),new TypeError());
  await assert.rejects(new Client(route).pull(),{code:'network'});
  assert.equal(delayed.length,2);
});

test('Bitbucket branch IDs, nested comment anchors and author slugs remain usable when display fields are absent',async()=>{
  server({...pr,fromRef:{...pr.fromRef,id:'refs/heads/feature/price'},toRef:{...pr.toRef,id:'refs/heads/trunk',displayId:'main'}},
    dataPage([null,{commentAnchor:{},comment:{id:5,text:'old line',author:{slug:'reviewer'},anchor:{...anchor,...hashes}}}]),patch);
  const c = new Client(route);
  const pull = await c.pull();
  assert.equal(pull.sourceBranch,'feature/price');
  assert.equal(pull.targetBranch,'main');
  const {threads} = await c.activities();
  assert.equal(threads[0].author,'reviewer');
  assert.deepEqual(matchThread(threads[0],snapshot,file,await c.diff(snapshot,file)),{side:'old',line:8});
});

test('conflicting reply parents cannot attach a message to the wrong discussion',async()=>{
  server(dataPage([
    {comment:{id:10,comments:[{id:12,text:'reply',version:1}]}},
    {comment:{id:11,comments:[{id:12,text:'edit',version:2}]}},
    {comment:{id:13,text:'still here'}}
  ]));
  const result = await new Client(route).activities();
  assert.ok(result.partial);
  assert.deepEqual(result.threads.map(t=>t.id),[10,11,12,13]);
  assert.ok(result.threads.every(t=>!t.replies.length));
  assert.equal(result.threads[2].text,'edit');
  assert.ok(result.threads[2].anchor.stale);
});

test('ID-only responses still detect account switches without enabling persistent progress',async()=>{
  const onlyId = id => Response.json(pr,{headers:{'X-AUSERID':id}});
  server(onlyId('51'),onlyId('51'),onlyId('52'));
  const client = new Client(route);
  await client.pull();
  assert.equal(client.user,'');
  await client.pull();
  await assert.rejects(client.pull(),{code:'user'});
});

function capture(t) {
  const events = [];
  globalThis.BBR = {trace:(name,fields)=>events.push({name,fields})};
  t.after(()=>{delete globalThis.BBR;});
  return events;
}

test('one bounded, content-free HTTP trace per GET, including stale, malformed and oversized JSON responses',async t=>{
  const events = capture(t);
  const calls = server(pr,diffPage([item]),pr,patch,patch,dataPage([]),{...patch,toHash:'next'},
    {...pr,id:999},{...patch,padding:'x'.repeat(1024*1024)},reply(pr,'different'),
    new Response(null,{status:403}),new Response(null,{status:404}),new Response(null,{status:401}),
    new Response(null,{status:429,headers:{'Retry-After':'60'}}));
  const client = new Client(route);
  const snap = await client.changes(await client.pull());
  await client.diff(snap,file);
  await client.diff(snap,file,undefined,20);
  await client.activities();
  await assert.rejects(client.diff(snap,file),{code:'stale'});
  await assert.rejects(client.pull(),{code:'data'});
  await assert.rejects(client.diff(snap,file),{code:'large'});
  for (const code of ['user','denied','missing','auth','limit','limit']) {
    await assert.rejects(client.pull(),{code});
  }
  assert.equal(events.length,calls.length);
  for (const {name,fields} of events) {
    assert.equal(name,'http');
    assert.deepEqual(Object.keys(fields).sort(),['attempt','bytes','code','ms','op','status']);
    assert.ok(Number.isInteger(fields.ms) && fields.ms>=0);
    assert.ok(Number.isInteger(fields.bytes) && fields.bytes>=0);
    assert.equal(fields.attempt,1);
  }
  assert.equal(events[3].fields.bytes,Buffer.byteLength(JSON.stringify(patch)));
  assert.deepEqual(events.map(({fields:e})=>[e.op,e.status,e.code]),[
    ['pull',200,'ok'],['changes',200,'ok'],['pull',200,'ok'],['diff',200,'ok'],['context',200,'ok'],
    ['activities',200,'ok'],['diff',200,'stale'],['pull',200,'data'],['diff',200,'large'],['pull',200,'user'],
    ['pull',403,'denied'],['pull',404,'missing'],['pull',401,'auth'],['pull',429,'limit']
  ]);
});

test('attempt traces separate retries, timeout and cancellation and exclude opaque error codes',async t=>{
  const events = capture(t);
  server(Object.assign(new Error('private text'),{code:'private_code'}),pr,
    new DOMException('private text','TimeoutError'),new Response(null,{status:503}));
  const c = new Client(route);
  await c.pull();
  await assert.rejects(c.pull(),{code:'network'});
  const controller = new AbortController();
  globalThis.fetch = async () => {controller.abort(); throw controller.signal.reason;};
  await assert.rejects(new Client(route, controller.signal).pull(),{name:'AbortError'});
  assert.deepEqual(events.map(({fields:e})=>[e.status,e.code,e.attempt]),[
    [0,'network',1],[200,'ok',2],[0,'timeout',1],[503,'network',2],[0,'abort',1]
  ]);
  assert.doesNotMatch(JSON.stringify(events),/private/);
  globalThis.BBR.trace = () => {throw new Error('unavailable');};
  server(pr);
  assert.equal((await c.pull()).id,pr.id);
});

test('partial responses and malformed UTF-8 cannot appear as complete code; split UTF-8 characters survive',async()=>{
  const text = JSON.stringify(patch);
  const bytes = Buffer.from(text);
  const split = bytes.indexOf('заказ') + 1;
  const malformed = Buffer.from(bytes);
  malformed[bytes.indexOf('class Order')] = 255;
  server(new Response(text,{status:206}),new Response(text,{headers:{'Content-Range':'bytes 0-19/200'}}),
    new Response(malformed),new Response(new ReadableStream({start(controller){
      controller.enqueue(bytes.subarray(0,split));
      controller.enqueue(bytes.subarray(split));
      controller.close();
    }})));
  const c = new Client(route);
  for (let i=0;i<3;i++) await assert.rejects(c.diff(snapshot,file),{code:'data'});
  assert.equal((await c.diff(snapshot,file)).bytes,bytes.length);
});

const rawHeaders={'Content-Type':'text/plain','X-AUSERNAME':'reviewer'};
const rawFile={path:{toString:'lib/кот.py'},type:'MODIFY',contentId:'after',fromContentId:'before'};
const rawBlock='diff --git a/lib/кот.py b/lib/кот.py\nindex abcdef0..1234567 100644\n'+
  '--- a/lib/кот.py\n+++ b/lib/кот.py\n@@ -1 +1 @@\n-один\n+два\n';

test('single .diff URL respects the installation prefix and decoded bytes never leak into diagnostics',async t=>{
  const events=capture(t);
  const bytes=new TextEncoder().encode(rawBlock);
  const raw=new Response(new ReadableStream({start(c){
    for(const byte of bytes)c.enqueue(Uint8Array.of(byte));
    c.close();
  }}),{headers:rawHeaders});
  const calls=server(pr,diffPage([rawFile]),raw,pr);
  const c=new Client(route);
  const blocks=[];
  await c.changes(await c.pull(),null,(file,block)=>blocks.push([file.path,block]));
  assert.deepEqual(blocks,[['lib/кот.py',rawBlock]]);
  assert.equal(calls.length,4);
  assert.equal(calls[2].url,api+'.diff');
  assert.equal(calls[2].opts.headers.Accept,'text/plain');
  assert.equal(calls[2].opts.credentials,'same-origin');
  assert.equal(calls[2].opts.redirect,'manual');
  assert.equal(events[2].fields.op,'raw');
  assert.equal(events[2].fields.bytes,bytes.length);
  assert.doesNotMatch(JSON.stringify(events),/кот|один|два|\.py|abcdef|https:/);
});

test('raw endpoint rejects HTML login, forbidden and service outages without automatic retries',async()=>{
  for(const [response,code] of [
    [new Response(null,{status:401}),'auth'],[new Response(null,{status:403}),'denied'],
    [new Response(null,{status:503}),'network'],[new Response('<html>',{headers:rawHeaders}),'auth'],
    [new Response(rawBlock,{headers:{...rawHeaders,'Content-Type':'text/html'}}),'auth']
  ]){
    const calls=server(pr,diffPage([rawFile]),response);
    const c=new Client(route);
    await assert.rejects(c.changes(await c.pull(),null,()=>assert.fail('unexpected block')),{code});
    assert.equal(calls.length,3);
  }
});

test('partial HTTP headers and capped streams never expose the last incomplete block',async()=>{
  for(const response of [
    new Response(rawBlock,{status:206,headers:rawHeaders}),
    new Response(rawBlock,{headers:{...rawHeaders,'Content-Range':'bytes 0-19/200'}}),
    new Response(new ReadableStream({start(ctrl){
      ctrl.enqueue(new TextEncoder().encode(rawBlock));
      ctrl.enqueue(new Uint8Array(24*1024*1024));
      ctrl.close();
    }}),{headers:rawHeaders})
  ]){
    const calls=server(pr,diffPage([rawFile]),response,pr);
    const c=new Client(route);
    const blocks=[];
    const result=await c.changes(await c.pull(),null,(...args)=>blocks.push(args));
    assert.deepEqual(blocks,[]);
    assert.equal(calls.length,4);
    assert.equal(result.files.length,1);
  }
});

test('closing a PR cancels the unfinished .diff stream with no verification or fallback',async()=>{
  const abort=new AbortController();
  let cancelled=false;
  const raw=new Response(new ReadableStream({
    start(ctrl){ctrl.enqueue(new TextEncoder().encode(rawBlock));},
    cancel(){cancelled=true;}
  }),{headers:rawHeaders});
  const calls=server(pr,diffPage([rawFile]),raw,pr);
  const c=new Client(route,abort.signal);
  const read=c.changes(await c.pull(),null,()=>assert.fail('unexpected block'));
  await new Promise(resolve=>setImmediate(resolve));
  abort.abort();
  await assert.rejects(read,{name:'AbortError'});
  assert.equal(cancelled,true);
  assert.equal(calls.length,3);
});

test('shared activities contract keeps one anchored discussion and the newest reply',async()=>{
  server(JSON.parse(readFileSync(new URL('../../shared/fixtures/activities.json',import.meta.url),'utf8')));
  const {threads,partial}=await new Client(route).activities();
  assert.equal(partial,false);
  assert.deepEqual(threads.map(t=>t.id),[11]);
  const [thread]=threads;
  assert.equal(thread.resolved,true);
  assert.equal(thread.anchor.path,'src/cart.py');
  assert.equal(thread.anchor.line,8);
  assert.equal(thread.anchor.fileType,'TO');
  assert.deepEqual(thread.replies.map(r=>[r.id,r.text]),[[12,'Updated.']]);
});
