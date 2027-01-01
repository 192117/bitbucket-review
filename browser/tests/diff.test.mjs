import test from 'node:test';
import assert from 'node:assert/strict';
import {installDOM, fire} from './dom.mjs';
import '../src/diff.js';

const same = (old,n,text) => ({old,new:n,text,type:'CONTEXT'});
const add = (n,text) => ({old:null,new:n,text,type:'ADDED'});
const del = (old,text) => ({old,new:null,text,type:'REMOVED'});
const mixed = [
  same(1,1,'def handle(value):'),
  del(2,'    return value or False'),
  add(2,'    return value or True'),
  add(3,''),
  same(3,4,'# <script>test</script>')
];

function fixture(extra = {}, lines = mixed) {
  const doc = installDOM();
  globalThis.BBR = {icon: () => doc.createElement('svg')};
  const container = doc.createElement('div');
  const log = [];
  const render = overrides => BBRDiff.render(container,{
    file:{path:'orders.py',oldPath:'orders.py'},
    diff:{hunks:[{header:'@@ -1,3 +1,4 @@',lines}]},
    split:false, wrap:true,
    onLine:(...args)=>log.push(args),
    onContext:()=>log.push('more'), onToggle:id=>log.push(id),
    url:'https://example.invalid/projects/DEMO/repos/review/pull-requests/4/overview',
    ...extra,...overrides
  });
  render();
  const all = selector => [...container.querySelectorAll(selector)];
  return {container, log, render, all};
}

test('inline text, numbering, word differences and selected lines survive a switch to split', () => {
  const {container, all, render} = fixture({selected:{side:'new',line:3}});
  const sources = () => all('.bb-source').map(el => el.textContent);
  assert.deepEqual(sources(),mixed.map(row=>row.text));
  assert.equal(all('.bb-selected').length,1);
  assert.equal(all('.bb-number').length,7);
  assert.deepEqual(all('.bb-word').map(el => el.textContent),['False','True']);
  assert.ok(all('.bb-t-kw').length > 1);
  assert.equal(container.querySelector('script'),null);
  const coords = () => all('.bb-row').map(el=>[+el.dataset.old||null,+el.dataset.new||null]);
  assert.deepEqual(coords(),[[1,1],[2,null],[null,2],[null,3],[3,4]]);
  render({split:true});
  assert.deepEqual(coords(),[[1,1],[2,2],[null,3],[3,4]]);
  assert.equal(all('.bb-selected').length,1);
  assert.equal(all('.bb-blank').length,1);
  assert.equal(all('.bb-number').length,7);
  for (const side of ['old','new']) {
    assert.deepEqual(all('.bb-source').filter(el=>el.dataset.side===side).map(el=>el.textContent),
      mixed.filter(l=>l[side]).map(l=>l.text));
  }
});

test('new guard clause leaves placeholders before the old lines in split view', () => {
  const patch = [
    del(13, '    prices = [item.price for item in items]'), del(14, '    return sum(prices)'),
    add(13, '    if not items:'), add(14, '        return 0'),
    add(15, '    prices = (price_for(item, currency) for item in items)'),
    add(16, '    return sum(prices, 0)')
  ];
  const {all,render} = fixture({split:true},patch);
  const coords = all('.bb-row').map(el=>[+el.dataset.old||null,+el.dataset.new||null]);
  assert.deepEqual(coords,[[null,13],[null,14],[13,15],[14,16]]);
  render({split:false});
  assert.deepEqual(all('.bb-source').map(el=>el.textContent),patch.map(l=>l.text));
});

test('same-row conversations, hidden comments, resolved replies and file remarks stay separate', () => {
  const threads = [
    {id:1,author:'Иван',text:'Файл',match:'file'},
    {id:2,author:'Вера',text:'До',match:{side:'old',line:2}},
    {id:3,author:'Вера',text:'После',match:{side:'new',line:2}, replies:[{author:'Иван',text:'Верно'}]},
    {id:4,author:'Михаил',text:'Версия',match:{side:'new',line:2}, resolved:true},
    {id:5,author:'Вера',text:'Старое',match:null}
  ];
  const {all,render,container} = fixture({split:true,threads});
  assert.deepEqual(all('.bb-discussion').map(el=>+el.dataset.thread),[1,2,3,4]);
  assert.equal(all('.bb-reply').length,1);
  assert.equal(all('.bb-summary').length,1);
  assert.equal(container.textContent.includes('Старое'),false);
  render({hideComments:true});
  assert.equal(all('.bb-comment-text').length,0);
  assert.equal(all('.bb-discussion').length,4);
  render({hideComments:true,expanded:new Set([3])});
  assert.equal(all('.bb-comment-text').length,2);
  render({expanded:new Set([2,4])});
  assert.equal(all('.bb-summary')[0].textContent,'До');
});

test('long diffs yield to the browser and pending frames stop after rerender', () => {
  const frames = [];
  globalThis.requestAnimationFrame = fn => frames.push(fn);
  try {
    const lines = Array.from({length:1601}, (_,i)=>add(i+1, 'a'));
    const calls = [];
    const {all, render} = fixture({beforeChunk:()=>calls.push('start'),afterChunk:done=>calls.push(done)}, lines);
    assert.equal(all('.bb-row').length,200);
    assert.equal(calls.length,0);
    assert.equal(frames.length,1);
    while (frames.length) frames.shift()();
    assert.deepEqual(calls, [...Array(7).fill(['start',false]).flat(),'start',true]);
    assert.equal(all('.bb-row').length,lines.length);
    calls.length = 0;
    render({diff:{hunks:[{header:'',lines:lines.slice(0,1600)}]}});
    while (frames.length) frames.shift()();
    assert.deepEqual(calls, [...Array(6).fill(['start',false]).flat(),'start',true]);
    calls.length = 0;
    render({});
    render({diff:{binary:true,hunks:[]}});
    while (frames.length) frames.shift()();
    assert.equal(calls.length,0);
    assert.equal(all('.bb-row').length,0);
    assert.match(all('.bb-meta')[0].textContent,/Двоичный/);
  } finally { delete globalThis.requestAnimationFrame; }
});

test('keyboard and pointer use real coordinates, context button is optional', () => {
  const {container, all, render, log} = fixture({split:true});
  const first = all('.bb-number')[0];
  fire(first,'keydown',{key:'ArrowRight'});
  fire(container.activeElement,'keydown',{key:'ArrowDown'});
  container.activeElement.click();
  all('.bb-expand')[0].click();
  assert.deepEqual(log,[['new',2],'more']);
  render({onContext:null});
  assert.equal(all('button.bb-expand').length,0);
});

test('split keeps the selected side across long lines, empty cells and discussions', () => {
  const lines = [
    del(12539,'\t' + 'x'.repeat(5000) + '  '), add(12,'y'),
    add(13,'guard'), same(12540,14,'ok')
  ];
  const {container,all,render,log} = fixture({
    split:true,wrap:false,selected:{side:'old',line:12539},
    threads:[{id:2,author:'Вера',text:'После',match:{side:'new',line:12}}]
  },lines);
  for (const wrap of [false,true]) {
    render({wrap});
    const pane = all('.bb-diff')[0];
    assert.equal(pane.classList.contains('bb-wrap'),wrap);
    assert.equal(pane.style['--bb-gutter'],'calc(5ch + 18px)');
    assert.ok(all('.bb-row').every(row=>row.children.length===2));
    const current = all('.bb-number[aria-current]');
    assert.equal(current.length,1);
    assert.equal(current[0].parentElement.querySelector('.bb-source').textContent,lines[0].text);
    assert.equal(all('.bb-number').filter(n=>n.tabIndex===0).length,1);
    fire(current[0],'keydown',{key:'ArrowDown'});
    container.activeElement.click();
    fire(container.activeElement,'keydown',{key:'ArrowUp'});
    container.activeElement.click();
  }
  assert.deepEqual(log,[['old',12540],['old',12539],['old',12540],['old',12539]]);
});

test('split copy clips edge selections and skips numbers, threads and the other side', () => {
  const {container,all} = fixture({
    split:true,file:{path:'orders.txt'},
    threads:[{id:2,author:'Вера',text:'Замечание',match:{side:'old',line:1}}]
  },[same(1,1,'first'),del(2,'gone'),add(2,'second'),add(3,''),same(3,4,'last')]);
  const right = all('.bb-source').filter(source=>source.dataset.side==='new');
  const range = {
    startContainer:right[0].firstChild,startOffset:1,
    endContainer:right.at(-1).firstChild,endOffset:2,
    intersectsNode:()=>true
  };
  container.getSelection = () => ({
    rangeCount:1,anchorNode:range.endContainer,focusNode:range.startContainer,getRangeAt:()=>range
  });
  document.createRange = () => ({
    selectNodeContents(node){this.node=node;},
    setStart(node,index){this.start=index;},
    setEnd(node,index){this.end=index;},
    toString(){return this.node.textContent.slice(this.start,this.end);}
  });
  let copied;
  const result = fire(right[0],'copy',{clipboardData:{setData:(...args)=>{copied=args;}}});
  assert.ok(result.defaultPrevented);
  assert.deepEqual(copied,['text/plain','irst\nsecond\n\nla']);
});

test('gaps before deletion-only hunks use original line numbers in both views', () => {
  const {all,render} = fixture({diff:{hunks:[
    {header:'@@ -6,1 +5,0 @@',lines:[del(6,'gone')]},
    {header:'@@ -12,1 +11,1 @@',lines:[same(12,11,'stay')]}
  ]}});
  for (const split of [true,false]) {
    render({split});
    assert.ok(all('.bb-range').every(bar=>bar.textContent.endsWith('Пропущено строк: 5')));
  }
});

test('all supported tokenizers preserve exact source bytes', () => {
  const src = [
    '    # <em>comment</em>',
    'print("Привет!") # test',
    "select value, 'hello' from orders where id = 42 -- comment",
    '{"a-b":true,"__proto__": []}',
    'export const id = () => true // ? <>',
    '# Heading **strong**',
    'version: 2',
    '🚀 a\tb `token`',
    'a'.repeat(3500)
  ];
  const {all,render} = fixture({},src.map((s,i)=>same(i+1,i+1,s)));
  for (const ext of ['py','js','ts','sql','json','md','yaml','yml','toml','java','kt','c','cpp','cs','go','rs','sh','rb','txt','constructor']) {
    render({file:{path:'path.'+ext}});
    assert.deepEqual(all('.bb-source').map(el=>el.textContent),src);
    assert.deepEqual(all('em'),[]);
  }
});

test('syntax is optional and HTML and comment markers inside strings stay literal',()=>{
  const text='fun read() = "<img src=x>//" // comment';
  const {all,render}=fixture({file:{path:'Read.kt'}},[same(3,3,text)]);
  assert.equal(all('.bb-t-kw')[0].textContent,'fun');
  assert.equal(all('.bb-t-note')[0].textContent,'// comment');
  assert.equal(all('img').length,0);
  render({syntax:false});
  assert.equal(all('.bb-t-kw,.bb-t-note').length,0);
  assert.equal(all('.bb-source')[0].textContent,text);
});

test('ignoring whitespace keeps original text, line types and discussion anchors on both sides',()=>{
  const lines=[del(30,'  run(a, b)'),add(34,'\trun(a,b) '),same(31,35,''),
    del(32,'end()'),{...add(36,'end() '),noNewline:true}];
  const calls=[];
  const {all,render}=fixture({threads:[
    {id:1,text:'before',match:{side:'old',line:30}},
    {id:2,text:'after',match:{side:'new',line:34}}
  ],onReview:(op,pos)=>calls.push([op,pos])},lines);
  assert.equal(all('.bb-space').length,0);
  for(const split of [false,true]) {
    render({ignoreWhitespace:true,split});
    const cells=all('.bb-space');
    assert.deepEqual(cells.map(c=>c.querySelector('.bb-source').textContent),['  run(a, b)','\trun(a,b) ']);
    assert.equal(all('.bb-del,.bb-add').length,2);
    assert.deepEqual(all('.bb-comment-text').map(c=>c.textContent),['before','after']);
    for (const cell of cells) cell.querySelector('.bb-comment-line').click();
    assert.deepEqual(calls.splice(0),[
      ['comment',{side:'old',line:30,lineType:'REMOVED'}],
      ['comment',{side:'new',line:34,lineType:'ADDED'}]
    ]);
  }
});

test('one link button follows the chosen side without taking over line selection or comments',()=>{
  const copied=[];
  const {all,render,log}=fixture({onCopyLine:(...args)=>copied.push(args)});
  for(const split of [false,true]) {
    render({split});
    for(const n of all('.bb-number')) {
      for(const type of ['pointerover','focusin']) {
        fire(n,type);
        const [copy]=all('.bb-copy-line');
        assert.equal(all('.bb-copy-line').length,1);
        assert.equal(copy.parentElement,n.parentElement);
        copy.click();
        assert.deepEqual(copied.pop(),[n.dataset.side,Number(n.textContent)]);
      }
    }
    assert.deepEqual(log,[]);
  }
});

test('draft edit only appears for editable, non-deleted notes and replies',()=>{
  const calls=[];
  const draft={draft:true,editable:true,match:'file',text:'Note'};
  const {all}=fixture({onReview:(op,note)=>calls.push([op,note.id]),threads:[
    {...draft,id:1},{...draft,id:2,deleted:true},{...draft,id:3,editable:false},
    {id:4,match:'file',text:'Root',replies:[{...draft,id:5}]}
  ]});
  for(const button of all('.bb-review-edit'))button.click();
  assert.deepEqual(calls,[['edit',1],['edit',5]]);
});

test('only same-repository attachments turn into explicit links, no external images load',()=>{
  installDOM();
  const route={base:'https://example.invalid/stash',project:'DEMO',repo:'orders'};
  const rendered=BBRDiff.body([
    '![A](attachment:21/123)',
    '[B](/stash/projects/DEMO/repos/orders/attachments/456/image.png)',
    '![C](https://other.invalid/stash/projects/DEMO/repos/orders/attachments/123)',
    '[D](attachment:22/321)',
    '[E](javascript:alert())',
    '<img src=x>'
  ].join('\n'),{route,repoId:21});
  assert.equal(rendered.querySelectorAll('img').length,0);
  assert.deepEqual(rendered.querySelectorAll('a').map(a=>a.href),
    ['123','456'].map(id=>route.base+'/rest/api/1.0/projects/DEMO/repos/orders/attachments/'+id));
});

test('root-hosted Bitbucket attachment links retain the repository boundary',()=>{
  installDOM();
  const route={base:'https://example.invalid',project:'DEMO',repo:'orders'};
  const rendered=BBRDiff.body([
    '[image](/projects/DEMO/repos/orders/attachments/5/image.png)',
    '[file](/rest/api/latest/projects/DEMO/repos/orders/attachments/6)',
    '[other](/projects/DEMO/repos/other/attachments/7)',
    '[external](//example.invalid/projects/DEMO/repos/orders/attachments/8)'
  ].join('\n'),{route});
  assert.deepEqual(rendered.querySelectorAll('a').map(a=>a.href),
    ['5','6'].map(id=>route.base+'/rest/api/1.0/projects/DEMO/repos/orders/attachments/'+id));
});

test('comments follow actual old/new numbers, even on context lines and replacement runs',()=>{
  const calls=[];
  const {render,log,all}=fixture();
  assert.equal(all('.bb-comment-line,.bb-comment-file').length,0);
  const onReview=(name,pos,trigger)=>calls.push([name,pos,trigger]);
  for (const split of [false,true]) {
    render({split,onReview});
    const file=all('.bb-comment-file')[0];
    file.click();
    assert.deepEqual(calls.pop(),['comment',null,file]);
    assert.equal(all('.bb-comment-line').length,7);
    for (const num of all('.bb-number')) {
      const {side}=num.dataset;
      const add=num.parentElement.querySelector('.bb-comment-line[data-side="'+side+'"]');
      const line=Number(num.textContent), lineType=mixed.find(l=>l[side]===line).type;
      fire(num,'focusin');
      assert.equal(add.tabIndex,0);
      assert.equal(all('.bb-comment-line').filter(b=>b.tabIndex===0).length,1);
      add.click();
      assert.deepEqual(calls.pop(),['comment',{side,line,lineType},add]);
      assert.ok(fire(num,'keydown',{key:'Enter',shiftKey:true}).defaultPrevented);
      assert.deepEqual(calls.pop(),['comment',{side,line,lineType},add]);
    }
    assert.deepEqual(log,[]);
  }
  render({onReview,diff:{truncated:true,hunks:[{header:'@@',lines:mixed}]}});
  assert.equal(all('.bb-comment-line,.bb-comment-file').length,0);
  render({onReview,file:{path:'orders.py',type:'DELETE'},diff:{hunks:[{header:'@@',lines:[del(300,'gone')]}]}});
  assert.equal(all('.bb-comment-line').length,1);
  all('.bb-comment-line')[0].click();
  assert.deepEqual(calls.pop()[1],{side:'old',line:300,lineType:'REMOVED'});
  render({onReview,diff:{hunks:[],binary:true}});
  assert.equal(all('.bb-comment-line').length,0);
  assert.equal(all('.bb-comment-file').length,1);
});

test('thread actions respect deleted, resolved, draft and permission flags',()=>{
  const calls=[];
  const draft={id:70,text:'pending',author:'User',draft:true};
  const threads=[
    {id:1,text:'root',match:'file',transitionable:true,replies:[draft]},
    {id:2,text:'resolved',match:'file',transitionable:true,resolved:true},
    {id:3,text:'removed',match:'file',deleted:true,transitionable:true},
    {id:4,text:'pending',match:'file',draft:true},
    {id:5,text:'read',match:'file',transitionable:false},
    {id:6,text:'no permission',match:'file',draft:true,deletable:false}
  ];
  const {render,all}=fixture({threads,expanded:new Set([2])});
  assert.equal(all('.bb-draft-badge').length,3);
  assert.equal(all('.bb-review-action').length,0);
  const onReview=(name,note,trigger)=>calls.push([name,note.id,trigger.closest('.bb-discussion').dataset.thread]);
  render({onReview});
  for (const button of all('.bb-discussion').flatMap(section=>Array.from(section.querySelectorAll('.bb-review-action'))))
    button.click();
  assert.deepEqual(calls,[['delete',70,'1'],['reply',1,'1'],['resolve',1,'1'],['reopen',2,'2'],['delete',4,'4'],['reply',5,'5']]);
  render({onReview,hideComments:true,expanded:new Set()});
  assert.match(all('.bb-discussion')[0].textContent,/Есть черновик/);
});

test('attachment preview loads only on demand, from numeric repository IDs, and reuses decoded pixels',async t=>{
  const doc=installDOM();
  const route={base:'https://example.invalid/stash',project:'DEMO',repo:'orders'};
  const image=Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=','base64');
  const ctrl=new AbortController();
  let fetches=0, draws=0, closes=0;
  const create=doc.createElement;
  doc.createElement=tag=>{
    const el=create(tag);
    if(tag==='canvas') el.getContext=()=>({drawImage:()=>draws++});
    return el;
  };
  const saved=globalThis.createImageBitmap;
  t.after(()=>{if(saved)globalThis.createImageBitmap=saved;else delete globalThis.createImageBitmap;});
  globalThis.createImageBitmap=async blob=>{
    assert.equal(blob.type,'image/png');
    return {width:1,height:1,close(){closes++;}};
  };
  const options={route,repoId:21,signal:ctrl.signal,onAttachment:async (id,signal)=>{
    assert.equal(id,'123');
    assert.equal(signal,ctrl.signal);
    fetches++;
    return new Blob([image],{type:'application/octet-stream'});
  }};
  const rendered=BBRDiff.body([
    '![Photo](attachment:21/123)',
    '[invalid](/stash/projects/DEMO/repos/orders/attachments/456/%2e%2e)',
    '[external](https://other.invalid/stash/projects/DEMO/repos/orders/attachments/123)',
    '[other](attachment:22/321)'
  ].join('\n'),options);
  assert.equal(fetches,0);
  assert.equal(rendered.querySelectorAll('.bb-preview-toggle').length,1);
  const toggle=rendered.querySelector('.bb-preview-toggle');
  fire(toggle,'click',{isTrusted:false});
  assert.equal(fetches,0);
  const task=toggle.onclick();
  assert.ok(toggle.disabled);
  toggle.click();
  await task;
  assert.equal(rendered.querySelector('canvas').getAttribute('aria-label'),'Photo');
  assert.equal(closes,1);
  assert.equal(draws,1);
  rendered.querySelector('.bb-preview-fit').click();
  assert.ok(rendered.querySelector('.bb-preview-full'));
  toggle.click();
  assert.equal(rendered.querySelector('.bb-preview-view').hidden,true);
  toggle.click();
  assert.equal(fetches,1);
  const huge=Buffer.from(image);
  huge.writeUInt32BE(5000,16);
  huge.writeUInt32BE(5000,20);
  for (const blob of [
    new Blob(['<svg onload="alert(1)"></svg>'],{type:'image/png'}),
    new Blob([huge],{type:'image/png'}),
    new Blob([image],{type:'image/svg+xml'})
  ]) {
    const bad=BBRDiff.body('![A](attachment:21/123)',{...options,onAttachment:async()=>blob});
    await bad.querySelector('.bb-preview-toggle').onclick();
    assert.match(bad.textContent,/недоступен/);
    assert.equal(bad.querySelector('canvas'),null);
  }
  ctrl.abort();
  await BBRDiff.body('![A](attachment:21/123)',options).querySelector('.bb-preview-toggle').onclick();
  assert.equal(fetches,1);
  assert.equal(draws,1);
});
