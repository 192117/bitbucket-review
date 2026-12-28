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
let enabled=false,manual=false,artifact;
async function tab() {
  const [current]=await chrome.tabs.query({active:true,currentWindow:true});
  if(server && current?.url?.startsWith(server.origin+'/')) return current;
}
function display(on) {
  enabled=on;
  el('server').textContent=server?.origin||'';
  el('setup').hidden=el('enable').hidden=on;
  el('disable').hidden=el('open').hidden=!on;
  show(on?'':'Разрешите доступ к страницам этого сервера для просмотра PR и отправки ревью по вашей команде.');
}
async function connect(open,current,ticket) {
  current??=await tab();
  if (!current) return show('Перейдите на страницу PR на указанном сервере.');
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
  const result=await chrome.runtime.sendMessage({action:'sync'}).catch(()=>null);
  manual=!result||!!result.error;
  server=await selectedServer();
  const granted=!!server&&(manual||result.granted);
  display(granted);
  if(manual&&granted)show('Автоподключение недоступно. Запустите Changes из этого меню.');
  await updateStatus();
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
    await chrome.storage.local.remove('serverOrigin');
    el('serverUrl').value='';
    await sync();
  } catch {failed();}
};
el('clear').onclick=async()=>{
  if (!confirm('Удалить все локальные отметки и позиции чтения?')) return;
  const keys=Object.keys(await chrome.storage.local.get(null)).filter(key=>key.startsWith('view:')||key.startsWith('pos:'));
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
    el('test').classList.toggle('active',!!status?.active);
    el('start').hidden=!enabled||!!status;
    el('download').hidden=el('forget').hidden=!status;
    el('details').hidden=!!status;
    el('test-title').textContent=status?(status.active?'Идёт запись':'Проверка завершена'):'Диагностика';
    el('download').textContent=status?.active?'Завершить и скачать JSON':'Скачать JSON';
    const checks={tab:'вкладка',diff:'код',navigation:'переход',display:'вид',threads:'треды',viewed:'Viewed',refresh:'обновление',review:'ревью'};
    const seen=Object.keys(checks).filter(key=>status?.checks[key]).map(key=>checks[key]);
    el('test-status').textContent=status?
      'Событий '+status.count+' · Предупреждений '+status.issues+(seen.length?'\nОтмечено в журнале — '+seen.join(', '):''):
      'Запись в этой вкладке до 20 минут.';
  } catch { diagnosticError(); }
}
el('start').onclick=async()=>{
  el('start').disabled=true;
  try {
    const current=await tab();
    if(!current)return show('Сначала откройте нужный PR на указанном сервере.');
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
sync().catch(failed);
el('clear').hidden=false;
