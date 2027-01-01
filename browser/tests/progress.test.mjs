import test from 'node:test';
import assert from 'node:assert/strict';
globalThis.BBR={};
await import('../src/progress.js');
const route={base:'https://test.invalid',project:'APP',repo:'orders',id:10};
const file={path:'price.py',oldPath:'price.py',type:'MODIFY',before:'a',after:'b'};
const snapshot={from:'1',to:'2'};

test('Viewed survives only for the same account, PR and file version, removal is durable',async()=>{
  const data={};
  globalThis.chrome={storage:{local:{
    get:async()=>structuredClone(data),set:async values=>Object.assign(data,values),
    remove:async keys=>{for(const key of [keys].flat())delete data[key];}
  }}};
  const create=async (name='reviewer',id=10)=>{
    const progress=new BBR.Progress({...route,id},name,assert.fail);
    await progress.init();
    return progress;
  };
  const p=await create(),f={...file};
  await p.attach([f],snapshot);
  p.set(f,true);
  p.save(f,{side:'old',line:15,offset:50});
  p.rememberVisit('a'.repeat(40),[f]);
  await p.writes;
  assert.equal((await create()).previous.latest,undefined);
  p.rememberVisit('a'.repeat(40),[f],7);
  await p.writes;
  assert.doesNotMatch(JSON.stringify(data),/reviewer|price.py|orders/);
  const q=await create(),same={...file};
  assert.equal(q.previous.head,'a'.repeat(40));
  assert.equal(q.previous.latest,7);
  assert.equal(q.previous.versions[f.pathId],f.key.slice(-16));
  assert.equal((await create('someone')).previous,null);
  assert.equal((await create('reviewer',11)).previous,null);
  assert.equal((await q.attach([same],{from:'1',to:'3'})).line,15);
  assert.equal(same.viewed,true);
  for(const [owner,item] of [[await create('someone'),{...file}],[await create('reviewer',11),{...file}],[await create(),{...file,after:'c'}]]){
    assert.equal(await owner.attach([item],snapshot),undefined);
    assert.equal(item.viewed,false);
  }
  q.set(same,false);
  q.rememberVisit('b'.repeat(40),[same]);
  await q.attach([same],snapshot);
  assert.equal(same.viewed,false);
  await q.writes;
  const r=await create(),fresh={...file};
  await r.attach([fresh],snapshot);
  assert.equal(fresh.viewed,false);
  assert.equal(r.previous.latest,7);
  data[r.visit].at-=31*86400000;
  assert.equal((await create()).previous,null);
  assert.equal(data[r.visit],undefined);
});
