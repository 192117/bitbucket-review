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
  await p.writes;
  assert.doesNotMatch(JSON.stringify(data),/reviewer|price.py|orders/);
  const q=await create(),same={...file};
  assert.equal((await q.attach([same],{from:'1',to:'3'})).line,15);
  assert.equal(same.viewed,true);
  for(const [owner,item] of [[await create('someone'),{...file}],[await create('reviewer',11),{...file}],[await create(),{...file,after:'c'}]]){
    assert.equal(await owner.attach([item],snapshot),undefined);
    assert.equal(item.viewed,false);
  }
  q.set(same,false);
  await q.attach([same],snapshot);
  assert.equal(same.viewed,false);
  await q.writes;
  const r=await create(),fresh={...file};
  await r.attach([fresh],snapshot);
  assert.equal(fresh.viewed,false);
});
