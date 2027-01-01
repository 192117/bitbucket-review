import test from 'node:test';
import assert from 'node:assert/strict';
import '../src/api.js';

const {Client,parseRoute}=globalThis.BBRApi;
const origin='https://test.example.invalid';
const path='/projects/APP/repos/service/pull-requests/12';
const base=origin+'/team';
const route=parseRoute(base+path);
const api=base+'/rest/api/1.0'+path;
const user={name:'reviewer',slug:'reviewer',displayName:'Team member'};
const pr={
  id:12,version:4,state:'OPEN',author:{user:{slug:'author'}},
  fromRef:{latestCommit:'head',displayId:'feature',repository:{slug:'fork',project:{key:'OTHER'}}},
  toRef:{latestCommit:'target',displayId:'main',repository:{slug:'service',project:{key:'APP'},id:33}}
};
const file={path:'new.js',srcPath:'old.js',type:'MOVE'};
const anchor={from:'base',to:'head',path:file.path,fileType:'FROM',lineType:'REMOVED',line:9};
const expected={fromHash:'base',toHash:'head',path:file.path,srcPath:file.srcPath,diffType:'EFFECTIVE',fileType:'FROM',lineType:'REMOVED',line:9};
const page=(...values)=>({values,isLastPage:true});
const changes={...page(file),fromHash:'base',toHash:'head'};
const draft={id:5,version:0,text:'private',state:'PENDING',author:user};
const thread={id:4,version:3,text:'Review',threadResolved:false,permittedOperations:{transitionable:true}};
const response=(data,account='reviewer')=>Response.json(data,{headers:account ? {'X-AUSERNAME':account} : {}});
const closed=()=>new Response(null,{status:204,headers:{'X-AUSERNAME':'reviewer'}});
const confirmed={...draft,state:'OPEN'};

globalThis.location={origin};
globalThis.chrome={runtime:{sendMessage:async msg=>msg.action==='api-acquire'?{lease:1}:{accepted:true}}};

// No network. A queue of full REST receipts, also exercising the read-after-write checks.
function server(...items) {
  const calls=[];
  globalThis.fetch=async (url,options)=>{
    const call={url,options,body:options.body && JSON.parse(options.body),method:options.method};
    calls.push(call);
    if (!items.length) throw Error('Unexpected request');
    const next=items.shift();
    if (next instanceof Error) throw next;
    return next instanceof Response ? next : response(next);
  };
  return {calls,writes:()=>calls.filter(c=>c.method!=='GET'),client:new Client(route)};
}

test('line comment, before/after validation, source path from verified snapshot, one POST, no diagnostics content',async t=>{
  const events=[];
  globalThis.BBR={trace:(type,data)=>events.push({type,data})};
  t.after(()=>delete globalThis.BBR);
  const {client,calls,writes}=server(pr,changes,pr,pr,confirmed,pr,page({comment:confirmed,commentAnchor:expected}));
  const pull=await client.pull();
  await client.changes(pull);
  assert.ok(client.canWrite(pull));
  assert.ok(client.canDecide(pull));
  for (const bad of [{from:'wrong'},{to:'wrong'},{stale:true},{path:'../other'},{lineType:'ADDED'},{line:0},{srcPath:'other.js'}]) {
    await assert.rejects(client.comment(pull,{text:draft.text,anchor:{...anchor,...bad}}));
  }
  assert.equal(calls.length,3);
  const {history}=await client.comment(pull,{text:draft.text,anchor});
  assert.equal(history.threads[0].id,5);
  assert.deepEqual(calls.map(c=>c.url),[api,api+'/changes?start=0&limit=250',api,api,
    api+'/comments',api,api+'/activities?start=0&limit=50']);
  assert.equal(writes().length,1);
  const [send]=writes();
  assert.equal(send.method,'POST');
  assert.deepEqual(send.body,{text:draft.text,anchor:expected});
  assert.equal(send.options.credentials,'same-origin');
  assert.equal(send.options.mode,'same-origin');
  assert.equal(send.options.redirect,'manual');
  assert.match(send.options.headers['Content-Type'],/^application\/json/);
  assert.equal(send.options.headers.Authorization,undefined);
  assert.doesNotMatch(JSON.stringify(events),/new\.js|private|reviewer|https:/);
});

test('file comment has no line fields and must be confirmed at the same file',async()=>{
  const {client,writes}=server(pr,changes,pr,pr,confirmed,pr,page({comment:confirmed,commentAnchor:expected}));
  const pull=await client.pull();
  await client.changes(pull);
  await assert.rejects(client.comment(pull,{text:draft.text,anchor:{...anchor,line:null}}),{code:'uncertain'});
  const {line,fileType,lineType,...fileOnly}=expected;
  assert.deepEqual(writes()[0].body.anchor,fileOnly);
  assert.equal(client.canWrite(pull),false);
});

test('reply, resolve and reopen honor parent, version and transition permission',async()=>{
  const {client,writes}=server(pr,page({comment:thread},{comment:{...thread,id:8,permittedOperations:{}}}),
    pr,confirmed,pr,page({comment:{...thread,comments:[confirmed]}}),
    pr,{id:4,threadResolved:true},pr,pr,{id:4,threadResolved:false},pr);
  const pull=await client.pull();
  const {threads:[parent,locked]}=await client.activities();
  assert.equal(parent.transitionable,true);
  await assert.rejects(client.resolve(pull,locked,true),{code:'denied'});
  await assert.rejects(client.resolve(pull,parent,false),{code:'denied'});
  await assert.rejects(client.comment(pull,{parent:{...parent,resolved:true},text:'x'}),{code:'conflict'});
  await assert.rejects(client.comment(pull,{parent,anchor,text:'x'}),{code:'conflict'});
  const {history}=await client.comment(pull,{parent,text:draft.text});
  assert.equal(history.threads[0].replies[0].id,draft.id);
  await client.resolve(pull,parent,true);
  await client.resolve(pull,{...parent,resolved:true,version:4},false);
  assert.deepEqual(writes().map(w=>[w.method,w.url,w.body]),[
    ['POST',api+'/comments',{parent:{id:4},text:draft.text}],
    ['PUT',api+'/comments/4',{version:3,threadResolved:true}],
    ['PUT',api+'/comments/4',{version:4,threadResolved:false}]
  ]);
});

test('save pending reply, recover parent from /review, publish all paginated drafts with decision',async()=>{
  const root={...thread,anchor:expected,comments:[draft]};
  const other={...draft,id:6};
  const first={...page(root),isLastPage:false,nextPageStart:66};
  const approved={...pr,reviewers:[{user,status:'APPROVED'}]};
  const {client,calls,writes}=server(pr,pr,draft,pr,first,page(other),
    pr,first,page(other),2,approved,page(),page({comment:{...thread,comments:[confirmed]}},{comment:{...confirmed,id:6}}));
  const pull=await client.pull();
  const {drafts}=await client.comment(pull,{text:draft.text,parent:thread,draft:true});
  assert.equal(drafts.length,2);
  assert.equal(drafts[0].anchor.line,9);
  assert.equal(drafts[0].parentId,4);
  assert.equal(drafts[0].deletable,true);
  assert.equal(calls.at(-1).url,api+'/review?start=66&limit=50');
  const sent=await client.publish(pull,drafts,'APPROVED');
  assert.deepEqual(sent.drafts,[]);
  assert.equal(sent.history.threads.length,2);
  assert.deepEqual(writes().map(w=>[w.url,w.method,w.body]),[
    [api+'/comments','POST',{text:draft.text,state:'PENDING',parent:{id:4}}],
    [api+'/review','PUT',{lastReviewedCommit:'head',participantStatus:'APPROVED'}]
  ]);
});

test('draft verification fails closed if private data would be incomplete or inconsistent',async()=>{
  for (const invalid of [page({...draft,author:{slug:'someone'}}),page({...draft,anchored:true}),
    page({...thread,comments:[draft,{...draft,id:8,author:{name:'someone',slug:'reviewer'}}]}),
    page({...draft,version:-1}),page({...draft,reply:true}),page(draft,{...draft,text:'changed'}),
    page({...draft,comments:[{...draft,id:6,parent:{id:99}}]}),page(confirmed),
    {...page(draft),isLastPage:false},{...page(draft),truncated:true}]) {
    const {client,writes}=server(pr,invalid);
    await client.pull();
    await assert.rejects(client.drafts());
    assert.equal(writes().length,0);
  }
  const {client,writes}=server(pr,page(draft),pr,page(draft,{...draft,id:7}));
  const pull=await client.pull();
  const drafts=await client.drafts();
  await assert.rejects(client.publish(pull,drafts),{code:'conflict'});
  assert.equal(writes().length,0);
});

test('editing a private reply updates the same comment once, preserving its anchor, task and siblings',async()=>{
  const task={...draft,severity:'BLOCKER',version:7,permittedOperations:{editable:true}};
  const updated={...task,text:'  indented Markdown  \nline two  ',version:8};
  const other={...draft,id:7,permittedOperations:{editable:false}};
  const list=item=>page({...thread,anchor:expected,comments:[item]},other);
  const {client,writes}=server(pr,changes,pr,list(task),pr,list(task),updated,pr,list(updated));
  const pull=await client.pull();
  await client.changes(pull);
  const [original,readonly]=await client.drafts();
  assert.equal(original.editable,true);
  assert.equal(readonly.editable,false);
  await assert.rejects(client.editDraft(pull,readonly,'test'),{code:'denied'});
  await assert.rejects(client.editDraft(pull,original,original.text),{code:'data'});
  await assert.rejects(client.editDraft(pull,original,'  '),{code:'data'});
  const active=client.editDraft(pull,original,updated.text);
  await assert.rejects(client.editDraft(pull,original,'again'),{code:'conflict'});
  const {drafts}=await active;
  assert.deepEqual(drafts,[{...original,version:8,text:updated.text},readonly]);
  assert.deepEqual(writes().map(w=>[w.method,w.url,w.body]),[
    ['PUT',api+'/comments/5',{version:7,text:updated.text,state:'PENDING'}]
  ]);
});

test('editing rejects stale, public, unowned or changed drafts before writing',async()=>{
  for(const changed of [{version:1},{text:'other'},{permittedOperations:{editable:false}},
    {state:'OPEN',pending:true},{state:'PENDING',pending:false},{author:{name:'other'}},{parentId:12}]) {
    const {client,writes}=server(pr,page(draft),pr,page({...draft,...changed}));
    const pull=await client.pull();
    await assert.rejects(client.editDraft(pull,(await client.drafts())[0],'updated'));
    assert.equal(writes().length,0);
  }
  for(const next of [response(pr,'other'),{...pr,fromRef:{latestCommit:'different'}}]){
    const {client,writes}=server(pr,page(draft),next);
    const pull=await client.pull();
    await assert.rejects(client.editDraft(pull,(await client.drafts())[0],'updated'));
    assert.equal(writes().length,0);
  }
  const {client,writes}=server(pr,changes,pr,page({...draft,anchor:{...expected,toHash:'old'}}));
  const pull=await client.pull();
  await client.changes(pull);
  const [expired]=await client.drafts();
  assert.equal(expired.editable,false);
  await assert.rejects(client.editDraft(pull,expired,'updated'),{code:'denied'});
  assert.equal(writes().length,0);
});

test('a missing or inconsistent draft edit receipt disables further writes without replay',async()=>{
  const updated={...draft,version:1,text:'updated'};
  for(const [receipt,after] of [[new Error('lost')],[{...updated,state:'OPEN'}],
    [{...updated,version:0}],[{...updated,id:9}],[{...updated,author:{name:'other'}}],
    [updated,page(draft)],[updated,page({...updated,parentId:3})],[updated,page()]]){
    const {client,writes}=server(pr,page(draft),pr,page(draft),receipt,pr,after);
    const pull=await client.pull();
    const [original]=await client.drafts();
    await assert.rejects(client.editDraft(pull,original,updated.text),{code:'uncertain'});
    await assert.rejects(client.editDraft(pull,original,updated.text),{code:'denied'});
    assert.equal(writes().length,1);
  }
});

test('delete precisely one confirmed draft with matching version and verify what remains',async()=>{
  const other={...draft,id:7};
  const initial=page(draft,other);
  const {client,writes}=server(pr,initial,pr,initial,closed(),pr,page(other));
  const pull=await client.pull();
  const [first,second]=await client.drafts();
  const {drafts}=await client.deleteDraft(pull,first);
  assert.deepEqual(drafts,[second]);
  assert.deepEqual(writes().map(w=>[w.method,w.url,w.body]),[['DELETE',api+'/comments/5?version=0',undefined]]);
  for (const changed of [{version:1},{state:'OPEN',pending:true},{permittedOperations:{deletable:false}},
    {comments:[{id:7,state:'OPEN'}]}]) {
    const mock=server(pr,page(draft),pr,page({...draft,...changed}));
    const original=await mock.client.pull();
    await assert.rejects(mock.client.deleteDraft(original,(await mock.client.drafts())[0]));
    assert.equal(mock.writes().length,0);
  }
});

test('participant status is restricted to other non-draft PRs, validated against account and commit',async()=>{
  const status='NEEDS_WORK';
  const reviewer={...user,slug:'review-slug'};
  const data={...pr,reviewers:[{user:reviewer}]};
  const {client,writes}=server(data,data,{user:reviewer,status,lastReviewedCommit:'head'},data);
  const pull=await client.pull();
  await assert.rejects(client.decision(pull,'UNAPPROVED'),{code:'denied'});
  await client.decision(pull,status);
  assert.equal(writes()[0].url,api+'/participants/review-slug');
  assert.deepEqual(writes()[0].body,{status,lastReviewedCommit:'head'});
  for (const forbidden of [{draft:true},{author:{user}},{author:null},{state:'MERGED'}]) {
    const mock=server({...pr,...forbidden});
    const p=await mock.client.pull();
    await assert.rejects(mock.client.decision(p,status),{code:'denied'});
    assert.equal(mock.writes().length,0);
  }
});

test('identity fallback is explicit and rechecked for each mutation when the header is absent',async()=>{
  const noHeader=response(pr,null);
  const {client,calls,writes}=server(noHeader,new Response('reviewer'),response(pr,null),new Response('someone'));
  const pull=await client.pull();
  assert.equal(client.canWrite(pull),false);
  assert.equal(calls.length,1);
  assert.equal(await client.identify(),'reviewer');
  assert.equal(calls.at(-1).url,base+'/plugins/servlet/applinks/whoami');
  assert.equal(client.canWrite(pull),true);
  await assert.rejects(client.comment(pull,{text:'x'}),{code:'user'});
  assert.equal(writes().length,0);
});

test('a concurrent click, changed account or new revision cannot publish a comment',async()=>{
  for (const next of [response(pr,'other'),{...pr,state:'DECLINED'},{...pr,fromRef:{...pr.fromRef,latestCommit:'changed'}},
    {...pr,toRef:{...pr.toRef,displayId:'other'}}]) {
    const {client,writes}=server(pr,next);
    const pull=await client.pull();
    const active=client.comment(pull,{text:'x'});
    await assert.rejects(client.comment(pull,{text:'x'}),{code:'conflict'});
    await assert.rejects(active);
    assert.equal(writes().length,0);
  }
});

test('post-write failures are uncertain and never replayed, HTTP denials and limits remain actionable',async()=>{
  for (const [result,code] of [[new TypeError('no network'),'uncertain'],[new Response(null,{status:500}),'uncertain'],
    [new Response('<html>login'),'uncertain'],[new Response(null,{status:409}),'conflict'],
    [new Response(null,{status:403}),'denied'],[new Response(null,{status:429}),'limit'],
    [confirmed,'uncertain'],[response(draft,'other'),'uncertain']]) {
    const {client,writes}=server(pr,pr,result,pr);
    const pull=await client.pull();
    await assert.rejects(client.comment(pull,{text:draft.text,draft:true}),{code});
    assert.equal(writes().length,1);
    if (code==='uncertain') assert.equal(client.canWrite(pull),false);
  }
});

test('attachments stay in the target repository, with same-origin checks, image bound and cancellation',async()=>{
  const headers={'Content-Type':'image/png','X-AUSERNAME':'reviewer'};
  const {client,calls}=server(pr,new Response('image',{headers}),new Response('<html>',{headers}),
    new Response(new Uint8Array(8*1024*1024+1),{headers}),new Response('image',{headers:{'X-AUSERNAME':'other'}}));
  await client.pull();
  const image=await client.attachment('22');
  assert.equal(calls[1].url,base+'/rest/api/1.0/projects/APP/repos/service/attachments/22');
  assert.equal(image.type,'image/png');
  assert.equal(await image.text(),'image');
  await assert.rejects(client.attachment('../outside'),{code:'data'});
  await assert.rejects(client.attachment('22',AbortSignal.abort()),{name:'AbortError'});
  await assert.rejects(client.attachment('22'),{code:'data'});
  await assert.rejects(client.attachment('22'),{code:'large'});
  await assert.rejects(client.attachment('22'),{code:'user'});
  assert.equal(calls.length,5);
});
