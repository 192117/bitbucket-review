// Build a standalone offline UI fixture. No browser process, server or installation.
import {readFileSync,writeFileSync,mkdirSync} from 'node:fs';
import {readPackage,version} from './package.mjs';
import {Script} from 'node:vm';
import {url as overview} from './fixtures.mjs';
const project = new URL('../',import.meta.url);
const read = file=>readFileSync(new URL(file,project),'utf8');
const fixture = read('tests/fixtures.mjs').replace(/^export /gm,'');
const bundle = readPackage('changes.js');
const run = `
(() => {
  'use strict';
  ${read('src/diagnostics.js')}
  ${fixture}
  const params=new URLSearchParams(window.location?.search);
  const theme=params.get('theme')||'auto';
  document.documentElement.dataset.colorMode=theme;
  const location=new URL(url), records={serverOrigin:host,prefs:{theme,mode:params.get('mode')}};
  const commits=['Уточнить расчёт для пустой корзины','Добавить проверку скидки','Перейти на Decimal'].map((message,i)=>({
    message,id:blobId(45-i),parents:[{id:blobId(44-i)}],author,authorTimestamp:1782310200000-i*3600000
  }));
  const state={total:112,user:'anna',commits,reviewed:commits[1].id,drafts:[
    {id:34,text:'Добавим ещё тест с дробной скидкой?',author:reviewer,state:'PENDING',version:0},
    {id:36,text:'Можно проверить округление на границе двух копеек.',author:reviewer,state:'PENDING',version:1,
      anchor:{diffType:'EFFECTIVE',path:filenames[1],fileType:'TO',lineType:'ADDED',line:15,fromHash:'base',toHash:commits[0].id}}
  ]};
  const fetch=async (address,options)=>{
    if(options.method!=='GET'||new URL(address).origin!==host)throw Error('Offline fixture');
    await new Promise(resolve=>setTimeout(resolve,80));
    options.signal.throwIfAborted();
    return response(address,state);
  };
  let message, run;
  const chrome={
    runtime:{id:'local-preview',
      sendMessage:async msg=>{
        if(msg.action==='api-acquire')return {lease:1};
        if(msg.action==='api-release')return {accepted:true};
        if(msg.action==='report-stop'&&run){
          Reports.stop(run);
          return {stopped:true};
        }
        if(msg.action==='report-event' && Reports.active(run) && run.started===msg.started){
          Reports.add(run,msg.kind,msg.data);
          return {accepted:true};
        }
        return {};
      },
      onMessage:{addListener:fn=>{message=fn;},removeListener:()=>{message=null;}}},
    storage:{local:{
      get:async()=>structuredClone(records),
      set:async patch=>Object.assign(records,structuredClone(patch)),
      remove:async names=>{for(const key of [names].flat())delete records[key];}
    },onChanged:{addListener(){},removeListener(){}}}
  };
  document.addEventListener('click',e=>{
    if(e.composedPath().some(el=>el.tagName==='A'&&!el.download)) e.preventDefault();
  },true);
  const ready=${bundle}
  const show=async()=>{await ready;message({action:'open',ticket:Reports.active(run)?{started:run.started,until:run.until}:null},{},ok=>{
    if(!ok)document.getElementById('status').textContent='Ошибка запуска локального примера.';
  });};
  document.getElementById('open').onclick=show;
  const check=document.getElementById('check');
  check.onclick=()=>{
    if(!run) {
      run=Reports.start(0,Number(navigator.userAgent.match(/Chrom(?:e|ium)\\/(\\d+)/)?.[1])||0);
      check.textContent='Скачать JSON';
      show();
      return;
    }
    message({action:'record-off',started:run.started},{},()=>{});
    const result=Reports.exportRun(run,'${version}','preview');
    const blob=new Blob([JSON.stringify(result,null,2)],{type:'application/json'});
    const link=document.createElement('a');
    link.href=URL.createObjectURL(blob);
    link.download='BitbucketReview-${version}-preview.json';
    document.body.append(link);
    link.click();
    link.remove();
    setTimeout(()=>URL.revokeObjectURL(link.href),30000);
    run=null;
    check.textContent='Начать проверку';
    show();
  };
  document.getElementById('size').onchange=e=>{
    state.total=Number(e.target.value);
    const panel=document.querySelector('[data-bbr-view]');
    if(panel) window.dispatchEvent(new Event('pagehide'));
    show();
  };
  show();
})();
`;
new Script(run);
if (/<\/script/i.test(run)) throw Error('Unexpected script terminator');
const html=`<!doctype html>
<html lang="ru"><head>
<meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Bitbucket Review ${version} · Локальная проверка Changes</title>
<style>
:root{color-scheme:light dark;font:14px/1.45 system-ui,sans-serif}
body{margin:0;background:#fff;color:#172b4d}
header,nav{display:flex;align-items:center;gap:14px;padding:0 20px;flex-wrap:wrap}
header{padding-block:14px;background:#f7f8fa;border-bottom:1px solid #8794ab40}
header span{flex:1}
nav{border-bottom:1px solid #8794ab66;min-height:44px}
nav a{color:inherit;text-decoration:none}
main{max-width:660px;margin:42px auto;padding:16px}
textarea{display:block;width:90%;margin:12px 0;padding:10px;font:inherit}
button,select{font:inherit;border:1px solid #8e98ac;border-radius:6px;padding:5px 10px;cursor:pointer}
[data-color-mode=dark] body{color-scheme:dark;background:#1d2125;color:#dee4ea}
[data-color-mode=dark] header{background:#22272b}
@media(prefers-color-scheme:dark){[data-color-mode=auto] body{background:#1d2125;color:#dee4ea}[data-color-mode=auto] header{background:#22272b}}
[data-color-mode=light]{color-scheme:light}
</style></head>
<body>
<header><b>DEMO / service</b><span>Учитывать скидки при расчёте стоимости заказа · #17</span>
<label>Локальный пример <select id="size"><option value="3">3 файла</option><option value="16">16 файлов</option><option value="112" selected>112 файлов</option></select></label></header>
<nav role="tablist"><a role="tab" href="${overview}">Overview</a>
<a role="tab" href="${overview.replace('overview','diff')}">Diff</a>
<a role="tab" href="${overview.replace('overview','commits')}">Commits</a></nav>
<main><h2>Проверка вкладки Changes</h2>
<p id="status">Данные вымышлены. Этот пример запускает интерфейс собранного расширения без обращения к Bitbucket. Сетевые переходы отключены.</p>
<label>Пробный текст под вкладкой Changes<textarea rows="3" placeholder="Текст останется здесь после возврата"></textarea></label>
<button id="open" type="button">Открыть Changes</button>
<button id="check" type="button" title="Записать действия и замеры локального примера на 20 минут">Начать проверку</button></main>
<script>${run}</script></body></html>`;
mkdirSync(new URL('build/',project),{recursive:true});
writeFileSync(new URL('build/changes-preview.html',project),html);
console.log('Offline preview: build/changes-preview.html');

// Exercise the actual popup with a local substitute for extension APIs and dashboard responses.
const popupRun=`
(() => {
  const theme=new URLSearchParams(location.search).get('theme')||'auto';
  const records={serverOrigin:'https://bitbucket.example.org',prefs:{theme}};
  const chrome={
    permissions:{contains:async()=>true},
    runtime:{getManifest:()=>({version:'${version}'}),sendMessage:async msg=>{
      if(msg.action==='sync')return {granted:true};
      if(msg.action==='inbox-acquire')return {lease:1};
      if(msg.action==='inbox-open'){
        if(msg.web.endsWith('/pull-requests/17'))location.href='changes-preview.html?theme='+theme;
        else show('В локальном примере доступны изменения только для PR #17.');
        return {opened:true};
      }
      return {};
    }},
    tabs:{query:async()=>[]},
    storage:{local:{get:async()=>structuredClone(records),set:async values=>Object.assign(records,values)}}
  };
  document.addEventListener('click',e=>{if(e.target.closest('a'))e.preventDefault();},true);
  const fetch=async address=>{
    const url=new URL(address);
    if(url.origin!==records.serverOrigin || url.pathname!=='/rest/api/1.0/dashboard/pull-requests')throw Error('Offline fixture');
    const role=url.searchParams.get('role');
    const data=[
      [17,'service','Учитывать скидки при расчёте стоимости заказа','Михаил Орлов',8],
      [86,'payments','Повторная отправка уведомлений об оплате','Ирина Соколова',27],
      [41,'web-client','Добавить выбор валюты в корзине','Виктор Смирнов',90],
      [12,'infra','Обновить конфигурацию тестового стенда','Павел Козлов',180],
      [53,'service','Проверить округление цены в отчётах','Анна Волкова',240]
    ];
    const values=data.filter(([id])=>role==='AUTHOR'?id===53:role!=='REVIEWER'||id!==53)
      .map(([id,slug,title,displayName,minutes])=>({
        id,title,state:'OPEN',updatedDate:Date.now()-minutes*60000,
        author:{user:{name:id===53?'anna':'author-'+id,displayName}},
        toRef:{repository:{slug,project:{key:'DEMO'}}},fromRef:{latestCommit:'a'.repeat(40)},
        reviewers:[{user:{name:'anna'},status:'UNAPPROVED',lastReviewedCommit:id===17?'b'.repeat(40):''}]
      }));
    return Response.json({values,isLastPage:true},{headers:{'X-AUSERNAME':'anna'}});
  };
  ${readPackage('popup.js')}
})();
`;
new Script(popupRun);
if(/<\/script/i.test(popupRun))throw Error('Unexpected popup script terminator');
const popup=readPackage('popup.html')
  .replace('<head>','<head><meta http-equiv="Content-Security-Policy" content="default-src \'none\'; script-src \'unsafe-inline\'; style-src \'unsafe-inline\'; base-uri \'none\'; form-action \'none\'">')
  .replace('<script src="popup.js"></script>',()=>'<script>'+popupRun+'</script>');
writeFileSync(new URL('build/popup-preview.html',project),popup);
console.log('Offline preview: build/popup-preview.html');
