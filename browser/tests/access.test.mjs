import test from 'node:test';
import assert from 'node:assert/strict';
import {readPackage as read} from './package.mjs';
import {runInNewContext} from 'node:vm';
import {installDOM} from './dom.mjs';

const manifest=JSON.parse(read('manifest.json'));

test('popup and background register only the approved host, remove on revoke and preserve preferences on clear',async ()=>{
  assert.deepEqual(manifest.permissions.sort(),['scripting','storage']);
  assert.ok(!manifest.host_permissions && !manifest.content_scripts);
  assert.deepEqual(manifest.optional_host_permissions,['https://*/*']);
  const target='https://code.example.invalid:8443';
  const approved=['https://code.example.invalid/*'];
  const settings={'pos:x':{},'view:k':{},'visit:v1:pr':{},prefs:{}};
  const requests=[];
  let allow=false;
  let granted=false, currentUrl='https://unrelated.example.invalid', worker, closed=false;
  const scripts=[{id:'changes',matches:['https://previous.example.invalid/*']}],calls=[],removed=[];
  const event={addListener(){}};
  const popup='chrome-extension://fixture/popup.html';
  const chrome={
    runtime:{getManifest:()=>manifest, getURL:()=>popup, onInstalled:event,onStartup:event,
      onMessage:{addListener:fn=>{worker=fn;}},
      sendMessage:message=>message.action==='inbox-acquire'?Promise.resolve({}):new Promise(resolve=>worker(message,{url:popup},resolve))},
    permissions:{onRemoved:event,onAdded:event,
      contains:async({origins})=>granted&&origins[0]===approved[0],
      request:async ({origins})=>{requests.push([...origins]); return granted=allow;},
      remove:async({origins})=>{assert.deepEqual([...origins],approved);granted=false;return true;}},
    scripting:{
      getRegisteredContentScripts:async()=>scripts,
      registerContentScripts:async items=>scripts.push(...items),
      unregisterContentScripts:async()=>{scripts.length=0;},
      executeScript:async op=>calls.push(op.files[0])
    },
    tabs:{
      query:async()=>[{id:123,url:currentUrl}],
      sendMessage:async (id,m)=>{calls.push(m.action);return true;}
    },
    storage:{local:{get:async()=>({...settings}),set:async patch=>Object.assign(settings,patch),
      remove:async list=>{for(const key of [list].flat()){removed.push(key);delete settings[key];}}}}
  };
  runInNewContext(read('worker.js'),{chrome,URL});
  assert.equal(await chrome.runtime.sendMessage({action:'sync'}).then(x=>x.granted),false);
  assert.equal(scripts.length,0);
  const doc=installDOM(),nodes={};
  for(const [,id] of read('popup.html').matchAll(/id="([\w-]+)"/g))nodes[id]=doc.createElement('button');
  doc.getElementById=id=>nodes[id];
  runInNewContext(read('popup.js'),{chrome,URL,AbortController,document:doc,window:{close(){closed=true;}},confirm:()=>true});
  await new Promise(resolve=>setImmediate(resolve));
  assert.equal(nodes.setup.hidden,false);
  assert.equal(nodes.server.textContent,'');
  assert.equal(nodes.open.hidden,true);
  assert.doesNotMatch(read('popup.html'),/<input[^>]*id="serverUrl"[^>]*\svalue=/i);
  for(const value of ['','http://example.org','https://*','https://*.example.org','https://%2a',
    'https://a:b@host','https://example.org/path','https://a?x=1','https://example.org#fragment']) {
    nodes.serverUrl.value=value;
    await nodes.enable.onclick();
  }
  assert.equal(requests.length,0);
  nodes.serverUrl.value=target+'/';
  await nodes.enable.onclick();
  assert.equal(settings.serverOrigin,undefined);
  assert.equal(scripts.length,0);
  allow=true;
  await nodes.enable.onclick();
  assert.deepEqual(requests,[approved,approved]);
  assert.equal(settings.serverOrigin,target);
  assert.equal(nodes.setup.hidden,true);
  currentUrl='https://code.example.invalid/';
  await nodes.open.onclick();
  assert.ok(!calls.includes('changes.js')&&!calls.includes('open'));
  assert.equal(scripts.length,1);
  assert.deepEqual([...scripts[0].matches],approved);
  assert.deepEqual([...scripts[0].js],['changes.js']);
  currentUrl=target+'/projects/TEST/repos/cart/pull-requests/1/overview';
  await nodes.open.onclick();
  assert.deepEqual(calls.slice(-2),['changes.js','open']);
  assert.equal(closed,true);
  await nodes.disable.onclick();
  assert.equal(granted,false);
  assert.equal(scripts.length,0);
  assert.equal(calls.at(-1),'off');
  await nodes.clear.onclick();
  assert.deepEqual(removed,['serverOrigin','serverBase','pos:x','view:k','visit:v1:pr']);
  assert.deepEqual(settings,{prefs:{}});
});

test('only a confirmed popup reset clears this extension, including previously granted sites',async()=>{
  const origin='https://code.example.invalid';
  const sites=[origin+'/*','https://previous.example.invalid/*'];
  const settings={serverOrigin:origin,prefs:{width:300},'view:key':{},'pos:key':{}};
  const session={traffic:{owner:1},run:{duration:10,events:[],marks:0}};
  const storage=data=>({
    get:async()=>({...data}),
    remove:async key=>{delete data[key];},
    clear:async()=>{for(const key of Object.keys(data))delete data[key];}
  });
  const popup='chrome-extension://demo/popup.html';
  const event={addListener(){}};
  let worker,confirm=false,stop=false,registered=true;
  const chrome={
    runtime:{getManifest:()=>manifest,getURL:()=>popup,onInstalled:event,onStartup:event,
      onMessage:{addListener:fn=>{worker=fn;}},
      sendMessage:message=>new Promise(resolve=>worker(message,{url:popup},resolve))},
    storage:{local:storage(settings),session:storage(session)},
    permissions:{onRemoved:event,onAdded:event,
      contains:async()=>sites.length>0,getAll:async()=>({origins:[...sites]}),
      remove:async({origins})=>{assert.deepEqual([...origins],sites);sites.length=0;return true;}},
    scripting:{getRegisteredContentScripts:async()=>registered?[{matches:[sites[0]]}]:[],
      unregisterContentScripts:async()=>{registered=false;}},
    tabs:{query:async()=>[{id:1}],sendMessage:async(id,m)=>{
      if(m.action==='off' && m.reset){
        await new Promise(resolve=>setImmediate(resolve));
        settings['pos:last']={};
        stop=true;
      }
    }}
  };
  runInNewContext(read('worker.js'),{chrome,URL});
  const doc=installDOM(),nodes={};
  for(const [,id] of read('popup.html').matchAll(/id="([\w-]+)"/g))nodes[id]=doc.createElement('button');
  doc.getElementById=id=>nodes[id];
  runInNewContext(read('popup.js'),{chrome,URL,AbortController,document:doc,window:{},confirm:()=>confirm});
  await new Promise(resolve=>setImmediate(resolve));
  assert.equal(nodes.server.textContent,origin);
  assert.equal(worker({action:'reset'},{url:origin,tab:{id:1}},()=>assert.fail()),undefined);
  await nodes.reset.onclick();
  assert.equal(settings.serverOrigin,origin);
  assert.equal(sites.length,2);
  nodes.json.value='old export';
  nodes.serverUrl.value=origin;
  confirm=true;
  await nodes.reset.onclick();
  assert.equal(stop,true);
  assert.equal(registered,false);
  assert.deepEqual(sites,[]);
  assert.deepEqual(settings,{});
  assert.deepEqual(session,{});
  assert.equal(nodes.json.value,'');
  assert.equal(nodes.serverUrl.value,'');
  assert.equal(nodes.server.textContent,'');
  assert.equal(nodes.setup.hidden,false);
  assert.equal(nodes.test.hidden,true);
  assert.match(nodes.state.textContent,/удалены/);
});
