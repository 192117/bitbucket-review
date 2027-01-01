'use strict';
let server;
const el = id=>document.getElementById(id);
const show = text=>{el('state').textContent = text;};
const installed=chrome.runtime.getManifest().version;
el('version').textContent=installed;
el('check-update').onclick=async()=>{
  const button=el('check-update'), status=el('update-status'), link=el('release');
  if(button.disabled)return;
  button.disabled=true;
  status.textContent='Проверяем версию на GitHub Pages…';
  link.hidden=true;
  link.href='https://github.com/192117/bitbucket-review/releases';
  link.textContent='Все релизы';
  try {
    const response=await fetch('https://192117.github.io/bitbucket-review/browser.json',{
      credentials:'omit',referrerPolicy:'no-referrer',redirect:'error',cache:'no-store',signal:AbortSignal.timeout(8000)
    });
    if(!response.ok)throw Error();
    const {version}=await response.json();
    if(typeof version!=='string'||!/^(?:0|[1-9]\d{0,4})(?:\.(?:0|[1-9]\d{0,4})){2}$/.test(version))throw Error();
    const parts=version.split('.').map(Number), current=installed.split('.').map(Number);
    if(parts.some(n=>n>65535)||version==='0.0.0')throw Error();
    const order=parts.map((n,i)=>n-current[i]).find(n=>n!==0);
    if(order>0){
      status.textContent='Доступна версия '+version+'.';
      link.href+='/tag/browser-v'+version;
      link.textContent='Открыть релиз';
    } else status.textContent='Новых версий нет.';
  } catch {
    status.textContent='Не удалось проверить обновления.';
  } finally {
    button.disabled=false;
    link.hidden=false;
  }
};
let enabled=false,manual=false,artifact,timer;
async function tab() {
  const [current]=await chrome.tabs.query({active:true,currentWindow:true});
  if(server && current?.url?.startsWith(server.origin+'/')) return current;
}
function settings(on) {
  el('prefs').hidden=el('back').hidden=!on;
  el('settings').hidden=on;
  el('setup').hidden=enabled||on;
  el('inbox').hidden=el('refresh').hidden=!enabled||on;
  el('heading').textContent=on?'Настройки':enabled?'Мои ревью':'Bitbucket Review';
}
el('settings').onclick=()=>{settings(true);el('back').focus();};
el('back').onclick=()=>{settings(false);el('settings').focus();};
function appearance(){
  const theme=el('theme').value;
  document.body.dataset.theme=theme==='auto'?(globalThis.matchMedia?.('(prefers-color-scheme: dark)').matches?'dark':'light'):theme;
  el('list').classList.toggle('compact',el('compact').checked);
}
el('theme').onchange=async()=>{
  appearance();
  const {prefs}=await chrome.storage.local.get('prefs');
  await chrome.storage.local.set({prefs:{...prefs,theme:el('theme').value}});
};
el('compact').onchange=async()=>{
  appearance();
  await chrome.storage.local.set({compactInbox:el('compact').checked});
};
function display(on) {
  enabled=on;
  settings(false);
  el('server').textContent=server?.origin||'';
  el('enable').hidden=on;
  el('disable').hidden=!on;
  el('open').hidden=true;
  show(on?'':'Разрешите доступ к страницам этого сервера для просмотра PR и отправки ревью по вашей команде.');
}
async function connect(open,current,ticket) {
  current??=await tab();
  if (!current) {if(open)show('Перейдите на страницу PR на указанном сервере.');return;}
  try {
    await chrome.scripting.executeScript({target:{tabId:current.id},files:['changes.js']});
    if (!open) return;
    const ok=await chrome.tabs.sendMessage(current.id,{action:'open',ticket},{frameId:0});
    if (ok) window.close();
    else show('Откройте страницу pull request и повторите.');
  } catch {
    if(ticket)await report('failed',{started:ticket.started});
    failed();
  }
}
async function sync() {
  loading?.abort();
  clearList();
  el('find').value='';
  const result=await chrome.runtime.sendMessage({action:'sync'}).catch(()=>null);
  manual=!result||!!result.error;
  server=await selectedServer();
  const granted=!!server&&(manual||result.granted);
  display(granted);
  if(manual&&granted)show('Автоподключение недоступно. Запустите Changes из этого меню.');
  const {prefs,compactInbox}=await chrome.storage.local.get(['prefs','compactInbox']);
  el('theme').value=prefs?.theme||'auto';
  el('compact').checked=!!compactInbox;
  appearance();
  await updateStatus();
  if(granted) {
    const route=prRoute((await tab())?.url,server);
    el('open').hidden=!route&&!manual;
    if(route&&server.base!==route.base) {
      server.base=route.base;
      await chrome.storage.local.set({serverBase:route.base});
    }
    el('dashboard').href=server.base+'/dashboard';
    el('dashboard').textContent=server.base.slice('https://'.length);
    loadList();
  }
  return granted;
}
function failed(){show('Не удалось подключить Changes. Обновите страницу PR и проверьте доступ расширения.');}
el('enable').onclick=async()=>{
  const target=serverAccess(el('serverUrl').value.trim());
  if(!target)return show('Укажите HTTPS-адрес сервера без пути, логина и пароля.');
  el('enable').disabled=true;
  try {
    const allowed=await chrome.permissions.request({origins:target.origins});
    if(!allowed)return show('Разрешение не получено. Bitbucket продолжит работать в обычном режиме.');
    await chrome.storage.local.set({serverOrigin:target.origin});
    if(await sync())await connect(false);
  } catch {failed();}
  finally {el('enable').disabled=false;}
};
el('open').onclick=()=>connect(true).catch(failed);
el('disable').onclick=async()=>{
  try {
    await chrome.permissions.remove({origins:server.origins});
    await chrome.storage.local.remove(['serverOrigin','serverBase']);
    el('serverUrl').value='';
    await sync();
  } catch {failed();}
};
el('clear').onclick=async()=>{
  if (!confirm('Удалить все локальные отметки и позиции чтения?')) return;
  const keys=Object.keys(await chrome.storage.local.get(null)).filter(key=>/^(?:view|pos|visit):/.test(key));
  await chrome.storage.local.remove(keys);
  show('Локальные отметки удалены.');
};
async function report(type,args={}) {
  const response=await chrome.runtime.sendMessage({action:'report-'+type,...args});
  if(!response||response.error||response.unavailable)throw Error();
  return response;
}
function diagnosticError() {
  el('test').hidden=false;
  el('test-status').textContent='Журнал недоступен. Можно открыть Changes без записи.';
}
async function updateStatus() {
  try {
    const {status}=await report('status');
    el('test').hidden=!enabled&&!status;
    el('start').hidden=!enabled||!!status&&!status.active;
    el('start').checked=!!status?.active;
    el('record').hidden=!status?.active;
    if(timer)clearInterval(timer);
    if(status?.active) {
      const tick=()=>{
        const left=Math.max(0,Math.ceil((status.until-Date.now())/1000));
        el('clock').textContent=Math.floor(left/60)+':'+String(left%60).padStart(2,'0');
        if(!left)updateStatus();
      };
      timer=globalThis.setInterval?.(tick,1000);
      tick();
    }
    el('download').hidden=el('forget').hidden=!status;
    el('details').hidden=!!status;
    el('test-title').textContent=status&&!status.active?'Запись завершена':'Режим диагностики';
    el('download').textContent=status?.active?'Завершить и скачать JSON':'Скачать JSON';
    const checks={tab:'вкладка',diff:'код',navigation:'переход',display:'вид',threads:'треды',viewed:'Viewed',refresh:'обновление',review:'ревью'};
    const seen=Object.keys(checks).filter(key=>status?.checks[key]).map(key=>checks[key]);
    el('test-status').textContent=status?
      'Событий '+status.count+' · Предупреждений '+status.issues+(seen.length?'\nОтмечено в журнале — '+seen.join(', '):''):
      'Только в текущей вкладке с PR, до 20 минут.';
  } catch { diagnosticError(); }
}
el('stop').onclick=async()=>{
  try {await report('finish');await updateStatus();}
  catch {diagnosticError();}
};
el('start').onclick=async()=>{
  if(!el('record').hidden)return el('stop').onclick();
  el('start').checked=false;
  el('start').disabled=true;
  try {
    const current=await tab();
    if(!prRoute(current?.url,server))return show('Сначала откройте нужный PR на указанном сервере.');
    const chromium=Number(globalThis.navigator?.userAgent?.match(/Chrom(?:e|ium)\/(\d+)/)?.[1])||0;
    const {ticket,wrongTab}=await report('start',{tabId:current.id,chromium,manual});
    if(wrongTab)return show('Откройте PR и разрешите доступ к серверу.');
    await updateStatus();
    if(ticket) {
      await connect(true,current,ticket);
      await updateStatus();
    }
  } catch { diagnosticError(); }
  finally {el('start').disabled=false;}
};
el('download').onclick=async()=>{
  try {
    const {report:data}=await report('finish');
    if(!data)return updateStatus();
    const text=JSON.stringify(data,null,2);
    el('json').value=text;
    el('json').onclick=()=>el('json').select();
    el('fallback').hidden=false;
    await updateStatus();
    if(artifact)URL.revokeObjectURL(artifact);
    artifact=URL.createObjectURL(new Blob([text],{type:'application/json'}));
    const a=document.createElement('a');
    a.href=artifact;
    a.download='BitbucketReview-'+data.version+'-diagnostics.json';
    document.body.append(a);
    a.click();
    a.remove();
  } catch {diagnosticError();}
};
function clearExport(){
  if(artifact)URL.revokeObjectURL(artifact);
  artifact=null;
  el('json').value='';
  el('fallback').hidden=true;
}
el('reset').onclick=async()=>{
  if(!confirm('Закрыть Changes во всех вкладках и удалить адрес сервера, разрешения на сайты, настройки, отметки и журнал? Несохранённый текст будет потерян. Черновики в Bitbucket и скачанные файлы сохранятся.'))return;
  el('reset').disabled=true;
  try {
    const result=await chrome.runtime.sendMessage({action:'reset'});
    clearExport();
    el('serverUrl').value='';
    await sync();
    if(!result?.cleared)throw Error();
    show('Локальные данные расширения удалены. Укажите адрес Bitbucket для подключения.');
  } catch {
    show('Не удалось подтвердить полный сброс. Проверьте разрешения расширения в браузере.');
  } finally {el('reset').disabled=false;}
};
el('forget').onclick=async()=>{
  if(!confirm('Остановить запись и удалить локальный журнал? Ранее скачанный файл сохранится.'))return;
  try {
    await report('clear');
    clearExport();
    await updateStatus();
  } catch {diagnosticError();}
};

// The dashboard uses the signed-in browser session. Keep PRs and account identity in this popup only.
const filters={waiting:'&role=REVIEWER&participantStatus=UNAPPROVED',author:'&role=AUTHOR',member:''};
const entries=new Map();
let view='waiting',loading,next,account,loadError;
function clearList(){
  entries.clear();
  account=next=undefined;
  el('list').replaceChildren();
  el('scroll').scrollTop=0;
  el('count').textContent='';
  el('stamp').textContent=el('list-state').textContent='';
  el('more').hidden=true;
}
function item(data,login,userId){
  const repo=data?.toRef?.repository,project=repo?.project?.key,slug=repo?.slug;
  if(data?.state!=='OPEN'||typeof data.title!=='string'||!Number.isSafeInteger(data.id)||data.id<1||
      ![project,slug].every(s=>typeof s==='string' && /^[\p{L}\p{N}~_.-]+$/u.test(s) && s!=='.' && s!=='..'))return;
  const web=server.base+'/projects/'+encodeURIComponent(project)+'/repos/'+encodeURIComponent(slug)+'/pull-requests/'+data.id;
  const me=p=>p?.user && (userId&&p.user.id!=null?String(p.user.id)===userId:
    !!login&&[p.user.name,p.user.slug].some(s=>typeof s==='string'&&s.toLowerCase()===login.toLowerCase()));
  const reviewers=Array.isArray(data.reviewers)?data.reviewers:[];
  const reviewer=reviewers.find(me);
  if(view==='waiting' && (data.draft || reviewer?.approved || reviewer?.status && reviewer.status!=='UNAPPROVED' || me(data.author)))return;
  if(view==='author' && login && data.author?.user?.name && !me(data.author))return;
  const people=[...reviewers,...(Array.isArray(data.participants)?data.participants:[]),data.author];
  const sha=s=>typeof s==='string'&&/^(?:[\da-f]{40}|[\da-f]{64})$/i.test(s);
  const last=people.find(p=>me(p)&&sha(p.lastReviewedCommit))?.lastReviewedCommit;
  const head=data.fromRef?.latestCommit;
  const changed=!!last&&sha(head)&&head.toLowerCase()!==last.toLowerCase();
  const user=data.author?.user;
  const author=[user?.displayName,user?.name].find(s=>typeof s==='string'&&s.trim())||'Без имени';
  const label=slug+' · #'+data.id,title=data.title.slice(0,512);
  return {web,author,label,title,changed,updated:data.updatedDate,
    search:[label,project+'/'+slug,author,title].join(' ').toLowerCase()};
}
function relative(time){
  if(!Number.isSafeInteger(time)||time<=0)return '';
  const minutes=Math.floor((Date.now()-time)/60000);
  if(minutes<1)return 'сейчас';
  if(minutes<60)return minutes+' мин назад';
  if(minutes<1440)return Math.floor(minutes/60)+' ч назад';
  return Math.floor(minutes/1440)+' дн. назад';
}
function span(name,text){
  const node=document.createElement('span');
  node.className=name;
  node.textContent=text;
  return node;
}
function row(entry){
  const {web,label,author,title,changed,updated}=entry;
  const button=document.createElement('button');
  button.className='pr';
  button.title='Открыть Changes · '+title;
  button.setAttribute('aria-label','Открыть Changes · '+label+' · '+title+' · '+author+(changed?' · Обновлён после ревью':''));
  const initials=author.trim().split(/\s+/).slice(0,2).map(s=>[...s][0]).join('').toUpperCase();
  const color=['','mint','apricot','purple'][author.codePointAt(0)%4];
  const avatar=span('face '+color,initials);
  avatar.setAttribute('aria-hidden','true');
  const text=span('text'),meta=span('meta'),details=span('details');
  meta.append(span('',label));
  if(changed)meta.append(span('again','Новый коммит'));
  details.append(span('',author),span('',relative(updated)));
  text.append(meta,span('subject',title),details);
  button.append(avatar,text);
  button.onclick=async()=>{
    button.disabled=true;
    const result=await chrome.runtime.sendMessage({action:'inbox-open',web}).catch(()=>null);
    if(!result?.opened)show('Не удалось открыть PR. Проверьте доступ к серверу и обновите список.');
    button.disabled=false;
  };
  return button;
}
function render(){
  const query=el('find').value.trim().toLowerCase();
  const shown=Array.from(entries.values()).filter(e=>e.search.includes(query));
  el('list').replaceChildren(...shown.map(row));
  el('count').hidden=view!=='waiting'||!!loading||!!loadError;
  el('more').hidden=!next||!!loading||!!loadError;
  el('retry').hidden=!loadError;
  el('clear-find').hidden=!query||!!shown.length||!!loading||!!loadError;
  el('list-state').textContent=loading?'Загружаем ревью…':loadError||(
    shown.length?'':query?'Среди загруженных PR совпадений нет.':
    next?'На этой странице подходящих PR нет.':view==='waiting'?'Сейчас ни один PR не ждёт вашего ревью.':'Открытых PR нет.');
}
const signIn='Войдите в Bitbucket на этом сервере и обновите список.';
const limit='Bitbucket ограничил частоту запросов. Повторите позже.';
const malformed='Не удалось прочитать список. Проверьте вход в Bitbucket и адрес сервера.';
async function pageJSON(response){
  const reader=response.body?.getReader();
  if(!reader)throw malformed;
  const decoder=new TextDecoder();
  let json='',size=0;
  while(true){
    const {value,done}=await reader.read();
    if(done)break;
    size+=value.length;
    if(size>5*1024*1024){
      await reader.cancel();
      throw 'Слишком большой ответ Bitbucket. Откройте список на сервере.';
    }
    json+=decoder.decode(value,{stream:true});
  }
  try {return JSON.parse(json+decoder.decode());}
  catch {throw malformed;}
}
async function dashboard(start,signal){
  const base=server.base;
  let lease,retryAfter=0;
  try {
    while(!lease){
      signal.throwIfAborted();
      const p=await chrome.runtime.sendMessage({action:'inbox-acquire',base});
      if(p?.retryAfter>0)throw limit;
      if(p?.lease)lease=p.lease;
      else if(p?.delay>0)await new Promise(resolve=>setTimeout(resolve,p.delay));
      else throw 'Проверьте доступ расширения к серверу и откройте меню снова.';
    }
    signal.throwIfAborted();
    const url=base+'/rest/api/1.0/dashboard/pull-requests?state=OPEN'+filters[view]+'&start='+start+'&limit=25';
    const response=await fetch(url,{headers:{Accept:'application/json'},credentials:'include',referrerPolicy:'no-referrer',
      cache:'no-store',redirect:'manual',signal:AbortSignal.any([signal,AbortSignal.timeout(8000)])});
    if(response.status===429){
      const value=response.headers.get('Retry-After');
      const ms=/^\d+$/.test(value)?Number(value)*1000:Date.parse(value)-Date.now();
      retryAfter=Number.isFinite(ms)?Math.max(ms,1000):30000;
      throw limit;
    }
    const login=response.headers.get('X-AUSERNAME')?.trim()||'';
    const userId=response.headers.get('X-AUSERID')?.trim()||'';
    if(response.type==='opaqueredirect'||[401,403].includes(response.status)||
      /html/i.test(response.headers.get('Content-Type'))||[login,userId].some(s=>/^(?:anonymous|anonymoususer|<anonymous>)$/i.test(s)))throw signIn;
    if(response.status!==200||response.headers.has('Content-Range'))throw malformed;
    const page=await pageJSON(response);
    if(!Array.isArray(page?.values)||page.values.length>25||page.start!=null&&page.start!==start||
      page.isLastPage!==true&&(!Number.isSafeInteger(page.nextPageStart)||page.nextPageStart<=start))throw malformed;
    return {page,login,userId};
  } finally {
    if(lease)await chrome.runtime.sendMessage({action:'inbox-release',base,lease,retryAfter}).catch(()=>{});
  }
}
async function loadList(start=0){
  if(!enabled)return;
  loading?.abort();
  if(!start)clearList();
  loadError='';
  loading=new AbortController();
  const request=loading;
  el('refresh').disabled=true;
  render();
  try {
    const {page,login,userId}=await dashboard(start,request.signal);
    if(request.signal.aborted)return;
    const identity=JSON.stringify([login,userId]);
    if(start&&account!==identity){
      clearList();
      throw 'Аккаунт Bitbucket изменился. Обновите список.';
    }
    account=identity;
    for(const data of page.values){
      const pr=item(data,login,userId);
      if(pr)entries.set(pr.web,pr);
    }
    next=page.isLastPage===true?undefined:page.nextPageStart;
    if(view==='waiting')el('count').textContent=entries.size+(next?'+':'');
    el('stamp').textContent='Обновлено сейчас';
    loading=null;
    render();
  } catch(error) {
    if(request.signal.aborted)return;
    loading=null;
    if(error===signIn)clearList();
    loadError=typeof error==='string'?error:'Нет ответа от Bitbucket. Проверьте соединение и обновите список.';
    render();
  } finally {
    if(!request.signal.aborted)el('refresh').disabled=false;
  }
}
for(const key of Object.keys(filters))el(key).onchange=()=>{
  view=key;
  el('find').value='';
  return loadList();
};
el('find').oninput=()=>{el('scroll').scrollTop=0;render();};
el('retry').onclick=()=>loadList(next);
el('clear-find').onclick=()=>{el('find').value='';el('find').focus();render();};
el('more').onclick=()=>next&&loadList(next);
el('refresh').onclick=()=>loadList();
sync().catch(failed);
