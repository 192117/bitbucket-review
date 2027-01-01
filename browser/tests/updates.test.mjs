import test from 'node:test';
import assert from 'node:assert/strict';
import {runInNewContext} from 'node:vm';
import {readPackage} from './package.mjs';
import {installDOM} from './dom.mjs';

const releases='https://github.com/192117/bitbucket-review/releases';
function popup(fetch,serverOrigin) {
  const document=installDOM(),nodes={};
  for(const [,tag,id] of readPackage('popup.html').matchAll(/<(\w+)[^>]* id="([\w-]+)"/g))nodes[id]=document.createElement(tag);
  document.getElementById=id=>nodes[id];
  const chrome={
    runtime:{getManifest:()=>({version:'0.3.9'}),sendMessage:async()=>({granted:!!serverOrigin})},
    tabs:{query:async()=>[]},
    permissions:{contains:async()=>!!serverOrigin},
    storage:{local:{get:async()=>({serverOrigin})}}
  };
  runInNewContext(readPackage('popup.js'),{document,chrome,URL,AbortController,AbortSignal,fetch});
  return {button:nodes['check-update'],status:nodes['update-status'],link:nodes.release};
}

test('manual update check needs no Bitbucket connection and compares browser versions numerically',async()=>{
  const requests=[];
  let version='0.3.10';
  const {button,status,link}=popup(async(url,options)=>{
    requests.push({url,options});
    return Response.json({version,url:'https://unrelated.example.invalid'});
  });
  await new Promise(resolve=>setImmediate(resolve));
  assert.equal(requests.length,0);
  const pending=button.onclick();
  assert.ok(button.disabled&&link.hidden);
  await button.onclick();
  await pending;
  assert.equal(requests.length,1);
  assert.equal(button.disabled,false);
  assert.match(status.textContent,/0\.3\.10/);
  assert.equal(link.hidden,false);
  assert.equal(link.href,releases+'/tag/browser-v0.3.10');
  for(version of ['0.3.9','0.2.99']){
    await button.onclick();
    assert.equal(status.textContent,'Новых версий нет.');
    assert.equal(link.href,releases);
  }
});

test('one anonymous fixed request per click, errors and untrusted versions fall back to the release list',async()=>{
  let reply;
  const calls=[];
  const {button,status,link}=popup(async(url,options)=>{
    calls.push({url,...options});
    return reply();
  },'https://private.example.invalid');
  await new Promise(resolve=>setImmediate(resolve));
  assert.equal(calls.length,0);
  const errors=[()=>{throw Error('private');},()=>new Response('not json'),()=>Response.json({version:'1.2.3'},{status:404}),
    ...['1.0.0/../../','65536.0.1','01.1.1','1.2.3-rc',null,['1.2.3']].map(version=>()=>Response.json({version}))];
  for(reply of errors) {
    await button.onclick();
    assert.equal(status.textContent,'Не удалось проверить обновления.');
    assert.equal(link.href,releases);
    assert.ok(!link.hidden&&!button.disabled);
  }
  assert.equal(calls.length,errors.length);
  for(const {signal,...request} of calls){
    assert.ok(signal instanceof AbortSignal);
    assert.deepEqual(request,{url:'https://192117.github.io/bitbucket-review/browser.json',credentials:'omit',
      referrerPolicy:'no-referrer',redirect:'error',cache:'no-store'});
  }
});
