import test from 'node:test';
import assert from 'node:assert/strict';
import {readPackage} from './package.mjs';
import {setImmediate as tick} from 'node:timers/promises';
import {runInThisContext} from 'node:vm';
import {installDOM, fire} from './dom.mjs';
import {response, url} from './fixtures.mjs';

const script=readPackage('changes.js');

test('packaged Changes waits for a trusted click, preserves the native editor and exits across navigation',async ()=>{
  const doc=installDOM();
  const drafts=[];
  const events=new EventTarget(), frames=new Map(), listeners=new Set(), calls=[], journal=[];
  Element.prototype.getClientRects=function(){return [this.getBoundingClientRect()];};
  let index=0;
  Object.assign(globalThis,{
    location:new URL(url),top:globalThis,innerHeight:900,innerWidth:1440,NodeFilter:{SHOW_TEXT:4},
    chrome:{
      runtime:{id:'fixture',
        sendMessage:async msg=>{
          if(msg.action==='api-acquire')return {lease:1};
          if(msg.action==='api-release')return {accepted:true};
          if(msg.action==='report-event')journal.push(msg);
          return {accepted:true};
        },
        onMessage:{addListener:fn=>listeners.add(fn),removeListener:fn=>listeners.delete(fn)}},
      storage:{local:{get:async()=>({serverOrigin:new URL(url).origin}),set:async()=>{}},onChanged:{addListener(){},removeListener(){}}}
    },
    fetch:async (u,o)=>{calls.push({u,o});return response(u,{total:3,raw:'bitbucket',drafts});},
    getComputedStyle:node=>({backgroundColor:'rgb(255,255,255)',
      color:node.getAttribute('aria-selected')==='true'?'rgb(12, 72, 200)':'rgb(53, 65, 81)',
      fontFamily:'Arial',fontWeight:'500',fontSize:'14px',lineHeight:'20px',letterSpacing:'normal',paddingLeft:'10px',paddingRight:'10px'}),
    CSSStyleSheet:class {replaceSync(css){this.css=css;}},
    MutationObserver:class {observe(){} disconnect(){}},
    ResizeObserver:class {observe(){} unobserve(){} disconnect(){}},
    addEventListener:events.addEventListener.bind(events),
    requestAnimationFrame:fn=>{frames.set(++index,fn); return index;},
    cancelAnimationFrame:id=>frames.delete(id)
  });
  const flush=async ()=>{
    // Progress storage and the diff load can span many event-loop turns on CI.
    const deadline=performance.now()+5000;
    let view;
    do{
      await tick();
      assert.ok(performance.now()<deadline,'Changes did not finish loading');
      for(const [id,fn] of [...frames]) if(frames.delete(id))fn();
      view=doc.querySelector('[data-bbr-view]')?.shadowRoot;
    }while(frames.size || view?.querySelector('.spinning') ||
      view?.querySelector('[aria-label="Обсуждения"]')?.textContent==='…');
  };
  const msg=(action,params={})=>new Promise(resolve=>[...listeners][0]({action,...params},{},resolve));
  const tablist=doc.createElement('ul'), item=doc.createElement('li'), diff=doc.createElement('a');
  const rail=doc.createElement('nav'), overview=doc.createElement('a'), first=doc.createElement('li');
  const native=doc.createElement('textarea'), pane=doc.createElement('section');
  const sheet={};
  doc.adoptedStyleSheets=[sheet];
  doc.getElementById=id=>doc.querySelector('#'+id);
  doc.elementsFromPoint=()=>[rail,doc.body];
  doc.createTreeWalker=node=>{
    const texts=node.childNodes.filter(child=>child.nodeType===3);
    return {nextNode:()=>texts.shift()};
  };
  doc.createRange=()=>({
    selectNodeContents(text){this.text=text.data;},
    getBoundingClientRect(){return {top:this.text==='Diff'?120:124,height:16};}
  });
  rail.getBoundingClientRect=()=>({left:0,right:52,height:800});
  tablist.getBoundingClientRect=()=>({left:67,top:110,bottom:150,height:40});
  diff.getBoundingClientRect=()=>({left:160,top:110,bottom:150,height:40});
  first.className='active-tab';
  overview.href=url;
  overview.textContent='Overview';
  overview.setAttribute('role','tab');
  overview.setAttribute('aria-selected','true');
  overview.setAttribute('aria-current','page');
  overview.setAttribute('aria-controls','overview-panel');
  overview.style.color='blue';
  first.append(overview);
  pane.id='overview-panel';
  pane.setAttribute('role','tabpanel');
  pane.append(native);
  native.value='unsubmitted text';
  tablist.setAttribute('role','tablist');
  diff.href=url.replace('overview','diff');
  diff.textContent='Diff';
  diff.setAttribute('role','tab');
  diff.getClientRects=()=>[diff.getBoundingClientRect()];
  item.after=node=>tablist.insertBefore(node,item.nextElementSibling);
  item.append(diff);
  tablist.append(first,item);
  doc.body.append(rail,tablist,pane);
  const inject=()=>runInThisContext(script,{filename:'changes.js'});
  location.port='8443';
  await inject();
  assert.equal(listeners.size,0);
  location.port='';
  await Promise.all([inject(),inject()]);
  assert.equal(listeners.size,1);
  assert.equal(doc.querySelectorAll('[data-bbr-tab]').length,1);
  const tab=doc.querySelector('[data-bbr-tab]').shadowRoot.firstElementChild;
  tab.style.getPropertyValue=key=>tab.style[key]||'';
  assert.equal(tab.textContent,'Changes');
  assert.equal(tab.querySelector('svg'),null);
  assert.equal(tab.style.fontWeight,'500');
  assert.equal(tab.style.height,'40px');
  assert.equal(tab.style.paddingBottom,'8px');
  assert.equal(tab.style['--tab-active'],'rgb(12, 72, 200)');
  tab.click();
  await flush();
  assert.equal(calls.length,0);
  fire(tab,'click',{isTrusted:true});
  await flush();
  const root=doc.querySelector('[data-bbr-view]').shadowRoot;
  assert.equal(root.host.style.left,'52px');
  assert.equal(root.host.style.top,'150px');
  assert.equal(tab.getAttribute('aria-pressed'),'true');
  assert.equal(overview.getAttribute('aria-selected'),'false');
  assert.equal(overview.getAttribute('aria-current'),'false');
  assert.ok(first.hasAttribute('data-bbr-muted'));
  assert.ok(overview.hasAttribute('data-bbr-muted'));
  assert.equal(pane.inert,true);
  assert.equal(doc.adoptedStyleSheets.length,2);
  assert.match(root.adoptedStyleSheets[0].css,/\.bb-diff/);
  assert.equal(root.querySelectorAll('.file').length,3);
  assert.ok(root.querySelector('.bb-row'));
  assert.ok(calls.length>0&&calls.every(({o})=>o.method==='GET' && o.credentials==='same-origin'));
  const rawCalls=()=>calls.filter(({u})=>new URL(u).pathname.endsWith('/pull-requests/17.diff'));
  const perFile=()=>calls.filter(({u})=>new URL(u).pathname.includes('/diff/'));
  assert.equal(rawCalls().length,1);
  assert.equal(rawCalls()[0].o.headers.Accept,'text/plain');
  assert.equal(perFile().length,0);
  assert.deepEqual(journal,[]);
  const requestsBeforeRecording=calls.length,firstRow=root.querySelector('.bb-row');
  const ticket={started:Date.now(),until:Date.now()+5000};
  assert.equal(await msg('open',{ticket}),true);
  await flush();
  assert.equal(root.querySelector('.record').hidden,false);
  const event=k=>journal.find(m=>m.kind===k);
  for(const kind of ['page','open','list','draw','history'])assert.ok(event(kind),kind);
  assert.equal(event('load'),undefined);
  assert.equal(event('http'),undefined);
  assert.equal(calls.length,requestsBeforeRecording);
  assert.equal(root.querySelector('.bb-row'),firstRow);
  assert.equal(event('page').data.attached,true);
  assert.equal(event('list').data.files,3);
  assert.equal(event('patch').data.matched,3);
  assert.equal(event('patch').data.missing,0);
  root.querySelector('.record').click();
  assert.equal(event('mark').data.number,1);
  assert.match(root.querySelector('.toast').textContent,/Метка № 1/);
  root.querySelector('[aria-label="Обновить PR"]').click();
  await flush();
  assert.ok(calls.length>requestsBeforeRecording);
  assert.equal(rawCalls().length,2);
  assert.equal(perFile().length,0);
  assert.equal(journal.filter(m=>m.kind==='http'&&m.data.op==='raw'&&m.data.status===200).length,1);
  assert.equal(event('http').data.status,200);
  assert.doesNotMatch(JSON.stringify(journal),/DEMO|orders|price|service|Волкова|example\.invalid|reviewer/);
  const count=journal.length;
  assert.equal(await msg('record-off',{started:ticket.started}),true);
  assert.equal(root.querySelector('.record').hidden,true);
  assert.equal(root.querySelector('.bb-draft-badge'),null);
  fire(diff,'click',{isTrusted:true});
  assert.equal(journal.length,count);
  assert.equal(doc.querySelector('[data-bbr-view]'),null);
  assert.equal(tab.getAttribute('aria-pressed'),'false');
  assert.equal(overview.getAttribute('aria-selected'),'true');
  assert.equal(overview.getAttribute('aria-current'),'page');
  assert.equal(overview.style.color,'blue');
  assert.equal(first.className,'active-tab');
  assert.equal(doc.querySelector('[data-bbr-muted]'),null);
  assert.equal(pane.inert,false);
  assert.deepEqual(doc.adoptedStyleSheets,[sheet]);
  assert.ok(native.isConnected);
  assert.equal(native.value,'unsubmitted text');
  // Bitbucket saves the draft on the native Diff tab while Changes is closed.
  drafts.push({id:83,version:0,state:'PENDING',author:{name:'reviewer'},text:'saved on native Diff',
    anchor:{path:'src/orders/service.py',fromHash:'base',toHash:'head-1',diffType:'EFFECTIVE',
      fileType:'TO',lineType:'ADDED',line:15}});
  const before=calls.length;
  fire(tab,'click',{isTrusted:true});
  await flush();
  const reopened=doc.querySelector('[data-bbr-view]').shadowRoot;
  assert.equal(reopened.querySelector('.review-control').textContent,'Ревью · 1');
  reopened.querySelector('[data-path="src/orders/service.py"]').click();
  await flush();
  assert.match(reopened.querySelector('[data-thread="83"]').textContent,/Черновик.*saved on native Diff/);
  assert.ok(calls.slice(before).every(({o})=>o.method==='GET'));
  fire(tab,'click',{isTrusted:true});
  tablist.remove();
  assert.equal(await msg('open'),true);
  assert.ok(doc.querySelector('[data-bbr-view]'));
  location.pathname='/projects/DEMO/repos/service/browse';
  events.dispatchEvent(new Event('popstate'));
  await flush();
  assert.equal(doc.querySelector('[data-bbr-view]'),null);
  assert.equal(await msg('open'),false);
  assert.equal(await msg('off'),true);
  assert.equal(listeners.size,0);
  assert.equal(globalThis.__bbrInstalled,false);
  // The worker has a one-shot request from an explicit click in My reviews.
  location=new URL(url);
  const send=chrome.runtime.sendMessage;
  chrome.runtime.sendMessage=async message=>message.action==='report-ready'?{open:url.replace('/overview','')}:send(message);
  await inject();
  await flush();
  assert.ok(doc.querySelector('[data-bbr-view]'));
  assert.equal(await msg('off'),true);
  assert.equal(listeners.size,0);
});
