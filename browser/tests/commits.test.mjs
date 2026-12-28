import test from 'node:test';
import assert from 'node:assert/strict';
import '../src/api.js';

const {Client,parseRoute}=globalThis.BBRApi;
globalThis.location={origin:'https://code.example.invalid'};
globalThis.chrome={runtime:{sendMessage:async()=>({lease:1})}};
const route=parseRoute(location.origin+'/bb/projects/TEAM/repos/demo/pull-requests/1/overview');
const source='a'.repeat(40), target='b'.repeat(40), id='c'.repeat(40), parent='d'.repeat(40);
const pr={id:1,state:'OPEN',version:1,fromRef:{latestCommit:source},
  toRef:{latestCommit:target,repository:{slug:'demo',project:{key:'TEAM'}}}};
const hashes={fromHash:parent,toHash:id};
const move={type:'MOVE',srcPath:'old name',path:'new/path #?.py'};
const page=(values,extra={})=>({values,isLastPage:true,...extra});
const changes=page([move],hashes);
const patch={...hashes,diffs:[{source:move.srcPath,destination:move.path,
  hunks:[{segments:[{type:'ADDED',lines:[{line:'new',destination:1}]}]}]}]};
function server(...data) {
  const calls=[];
  globalThis.fetch=async (url,options)=>{
    calls.push({url:new URL(url),method:options.method});
    return Response.json(data.shift()??{}, {headers:{'X-AUSERNAME':'reviewer'}});
  };
  return calls;
}

test('commit list follows server cursors, uses first parent and marks root commits as unavailable',async()=>{
  const head={id:source,parents:[{id},{id:target}]};
  const calls=server(page([head],{isLastPage:false,nextPageStart:9}),
    page([head,{id,parents:[{id:parent}],message:'Title\nBody'},{id:parent,parents:[]}],{start:9}));
  const client=new Client(route);
  const list=await client.commits({source});
  assert.deepEqual(list,[{id:source,parent:id,message:''},{id,parent,message:'Title\nBody'},{id:parent,parent:'',message:''}]);
  assert.deepEqual(calls.map(c=>c.url.searchParams.get('start')),['0','9']);
  assert.ok(calls.every(c=>c.url.pathname.endsWith('/pull-requests/1/commits')&&c.method==='GET'));
  assert.throws(()=>client.selectCommit(list[2]),{code:'data'});
});

test('malformed, incomplete or stale commit lists fail closed',async()=>{
  for(const [response,code] of [
    [page([{id:source,parents:[{id:'oops'}]}]),'data'],
    [page([{id:source}],{truncated:true}),'data'],
    [page([{id}]),'stale'],
    [page([{id:source},{id:source,parents:[{id}]}]),'stale']
  ]) {
    server(response);
    await assert.rejects(new Client(route).commits({source}),{code});
  }
  const c=new Client(route);
  assert.throws(()=>c.selectCommit({id:id+'&untilId=other',parent}),{code:'data'});
  assert.throws(()=>c.selectCommit({id,parent:id}),{code:'data'});
});

test('single commit reads only lazy range diffs including renamed paths and context, with writes disabled',async()=>{
  const calls=server(pr,{...changes,isLastPage:false,nextPageStart:10},{...changes,start:10},pr,patch,patch);
  const client=new Client(route);
  const pull=await client.pull();
  assert.ok(client.canWrite(pull));
  client.selectCommit({id,parent});
  const snap=await client.changes(pull,undefined,()=>assert.fail('raw PR block in range'));
  assert.equal(snap.range,true);
  assert.equal(calls.length,4);
  assert.ok(!client.canWrite(pull));
  assert.throws(()=>client.selectCommit(null),{code:'stale'});
  await assert.rejects(client.comment(pull,{text:'x'}),{code:'denied'});
  for(const context of [undefined,12]) {
    assert.equal((await client.diff(snap,snap.files[0],undefined,context)).added,1);
  }
  assert.equal(calls.length,6);
  for(const i of [1,2,4,5]) {
    const {url,method}=calls[i];
    assert.equal(method,'GET');
    assert.equal(url.searchParams.get('sinceId'),parent);
    assert.equal(url.searchParams.get('untilId'),id);
    if(i<3) {
      assert.equal(url.searchParams.get('changeScope'),'RANGE');
      assert.equal(url.searchParams.get('start'),i===1?'0':'10');
    } else {
      assert.ok(url.pathname.endsWith('/diff/new/'+encodeURIComponent('path #?.py')));
      assert.equal(url.searchParams.get('srcPath'),move.srcPath);
      assert.equal(url.searchParams.get('withComments'),'false');
      assert.equal(url.searchParams.get('contextLines'),i===4?null:'12');
    }
  }
});

test('range and PR freshness are independent, and a range must not accept whole-PR diffs',async()=>{
  for(const responses of [[{...changes,fromHash:target}],[{...changes,toHash:source}],
    [changes,{...pr,fromRef:{latestCommit:id}}],[changes,{...pr,toRef:{...pr.toRef,latestCommit:id}}]]) {
    server(...responses);
    const c=new Client(route);
    c.selectCommit({id,parent});
    await assert.rejects(c.changes({source,target}),{code:'stale'});
  }
  const calls=server(changes,pr,{...patch,toHash:source});
  const client=new Client(route);
  client.selectCommit({id,parent});
  const snap=await client.changes({source,target});
  await assert.rejects(client.diff(snap,snap.files[0]),{code:'stale'});
  await assert.rejects(new Client(route).diff(snap,snap.files[0]),{code:'stale'});
  assert.equal(calls.length,3);
});
