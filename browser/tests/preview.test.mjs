import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInThisContext} from 'node:vm';
import {setTimeout as wait} from 'node:timers/promises';
import {installDOM} from './dom.mjs';
import {url} from './fixtures.mjs';

test('standalone preview uses the packaged interface, simulated GETs and its own downloadable report',async t=>{
  const html=readFileSync(new URL('../build/changes-preview.html',import.meta.url),'utf8');
  assert.ok(html.includes(readFileSync(new URL('../dist/BitbucketReview-0.3.1/changes.js',import.meta.url),'utf8')));
  const doc=installDOM(), events=new EventTarget();
  doc.createTreeWalker=()=>({nextNode:()=>null});
  doc.elementsFromPoint=()=>[];
  let exported,unexpected=false;
  const original=globalThis.setTimeout;
  Object.assign(globalThis,{
    NodeFilter:{SHOW_TEXT:4},top:globalThis,innerHeight:900,innerWidth:1400,
    fetch(){unexpected=true;throw Error('Network access unexpected');},
    addEventListener:events.addEventListener.bind(events),
    getComputedStyle:()=>({backgroundColor:'rgb(255,255,255)'}),
    CSSStyleSheet:class {replaceSync(){}},
    MutationObserver:class {observe(){} disconnect(){}},
    ResizeObserver:class {observe(){} unobserve(){} disconnect(){}},
    requestAnimationFrame:fn=>setImmediate(fn),cancelAnimationFrame:clearImmediate,
    setTimeout:(fn,ms,...args)=>original(fn,ms,...args).unref()
  });
  t.after(()=>{globalThis.setTimeout=original;});
  Element.prototype.getClientRects=function(){return [this.getBoundingClientRect()];};
  Element.prototype.after=function(el){this.parentElement.insertBefore(el,this.nextElementSibling);};
  const controls={};
  for(const name of ['open','size','status','check']){
    const b=controls[name]=doc.createElement('button');
    doc.body.append(b);
  }
  doc.getElementById=name=>controls[name];
  const nav=doc.createElement('nav'),diff=doc.createElement('a');
  nav.setAttribute('role','tablist');
  diff.setAttribute('role','tab');
  diff.textContent='Diff';
  diff.href=url.replace('overview','diff');
  nav.append(diff);
  doc.body.append(nav);
  const create=doc.createElement;
  doc.createElement=tag=>{
    const node=create(tag);
    if(tag==='a')node.onclick=()=>{exported=node.download;};
    return node;
  };
  let blob;
  const makeURL=URL.createObjectURL;
  URL.createObjectURL=value=>{blob=value;return 'blob:fixture';};
  t.after(()=>{URL.createObjectURL=makeURL;});
  runInThisContext(html.match(/<script>([\s\S]+?)<\/script>/)[1]);
  await wait(5);
  controls.check.click();
  const view=()=>doc.querySelector('[data-bbr-view]')?.shadowRoot;
  for(let n=0;n<100;n++){
    if(view()?.querySelector('.bb-row') && view().querySelectorAll('.file').length===112 && !view().querySelector('.spinning'))break;
    await wait(20);
  }
  assert.ok(view()?.querySelector('.bb-row'));
  assert.equal(view().querySelectorAll('.file').length,112);
  view().querySelector('.record').click();
  controls.check.click();
  assert.equal(exported,'BitbucketReview-0.3.1-preview.json');
  const data=JSON.parse(await blob.text());
  assert.equal(data.version,'0.3.1');
  assert.equal(data.source,'preview');
  assert.equal(data.marks,1);
  assert.ok(data.checks.diff);
  const reads=data.events.filter(e=>e.kind==='http');
  assert.equal(reads.filter(e=>e.op==='raw'&&e.status===200).length,1);
  assert.equal(reads.filter(e=>e.op==='diff').length,0);
  assert.equal(unexpected,false);
  assert.doesNotMatch(JSON.stringify(data),/DEMO|orders|price|service|Волкова|example\.invalid|reviewer/);
  events.dispatchEvent(new Event('pagehide'));
});
