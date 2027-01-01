'use strict';
// A one-shot navigation initiated by a popup click, never by a page or a URL fragment.
const opening=new Map();
async function openPR(web) {
  const server=await selectedServer();
  const route=prRoute(web,server);
  if(!route || route.web!==web || route.base!==server.base)return {};
  const tab=await chrome.tabs.create({url:web+'/overview'});
  const now=Date.now();
  for(const [id,p] of opening)if(p.until<=now)opening.delete(id);
  opening.set(tab.id,{web,until:now+30000});
  return {opened:true};
}
async function ready(sender) {
  const result=await diagnostics({action:'report-ready'},sender,false);
  if(!sender.tab?.id || sender.frameId!==0)return result;
  const server=await selectedServer();
  const route=prRoute(sender.url,server);
  if(!route)return result;
  if(route.base!==server.base)await chrome.storage.local.set({serverBase:route.base});
  const entry=opening.get(sender.tab.id);
  opening.delete(sender.tab.id);
  if(entry?.web===route.web && entry.until>Date.now())result.open=route.web;
  return result;
}

async function allowedPage(url) {
  const server=await selectedServer();
  return server && url?.startsWith(server.origin+'/');
}
async function syncAccess(reset=false) {
  const server=await selectedServer();
  const ids=['changes'];
  const [registered]=await chrome.scripting.getRegisteredContentScripts({ids});
  const keep=server && registered?.matches?.length===1 && registered.matches[0]===server.origins[0];
  if(registered && !keep)await chrome.scripting.unregisterContentScripts({ids});
  if(server && !keep)await chrome.scripting.registerContentScripts([
    {id:'changes',matches:server.origins,js:['changes.js'],runAt:'document_idle'}
  ]);
  if (!server) {
    opening.clear();
    if(!reset && chrome.storage?.session)await finishReport(false);
    const tabs=await chrome.tabs.query({});
    await Promise.all(tabs.filter(tab=>tab.id).map(tab=>
      chrome.tabs.sendMessage(tab.id,{action:'off',reset}).catch(()=>{})));
  }
  return !!server;
}
async function resetLocalData() {
  // Stop open reviews before clearing storage so closing a tab cannot restore its last position.
  await chrome.storage.local.remove('serverOrigin');
  await syncAccess(true);
  await chrome.storage.local.clear();
  await chrome.storage.session?.clear();
  const {origins=[]}=await chrome.permissions.getAll();
  const hosts=origins.filter(pattern=>pattern.startsWith('https://'));
  if(hosts.length && !await chrome.permissions.remove({origins:hosts}))return {cleared:false};
  return {cleared:true};
}
let pending = Promise.resolve();
function enqueue(work) {
  pending = pending.catch(()=>{}).then(work);
  return pending;
}
function sync(){return enqueue(()=>syncAccess());}
chrome.runtime.onInstalled.addListener(sync);
chrome.runtime.onStartup.addListener(sync);
chrome.permissions.onRemoved.addListener(sync);
chrome.permissions.onAdded.addListener(sync);
// Only extension contexts can read session storage. The exported report omits tab IDs and wall-clock times.
const store=()=>chrome.storage.session;
const read=async()=> (await store().get('run')).run;
const save=run=>store().set({run});
const ticket=run=>({started:run.started,until:run.until,marks:run.marks});
async function finishReport(discard) {
  const run=await read();
  if(!run)return {};
  if(discard)await store().remove('run');
  else if(run.duration==null) {
    Reports.stop(run);
    await save(run);
  }
  chrome.tabs.sendMessage(run.tabId,{action:'record-off',started:run.started},{frameId:0}).catch(()=>{});
  return discard?{}:{report:Reports.exportRun(run,chrome.runtime.getManifest().version)};
}
async function diagnostics(msg,sender,popup) {
  if(!store())return {unavailable:true};
  if(popup && msg.action==='report-finish')return finishReport(false);
  if(popup && msg.action==='report-clear')return finishReport(true);
  const run=await read();
  if(popup && msg.action==='report-status')return {status:Reports.status(run)};
  if(popup && msg.action==='report-start') {
    if(run)return {exists:true};
    const [tab]=await chrome.tabs.query({active:true,currentWindow:true});
    if(tab?.id!==msg.tabId || !await allowedPage(tab?.url))return {wrongTab:true};
    const fresh=Reports.start(tab.id,msg.chromium);
    if(msg.manual)Reports.add(fresh,'error',{stage:'registration',code:'other'});
    await save(fresh);
    return {ticket:ticket(fresh)};
  }
  if(!Reports.active(run))return {};
  if(popup) {
    if(msg.action!=='report-failed'||msg.started!==run.started)return {};
    Reports.add(run,'error',{stage:'inject',code:'other'});
  } else {
    if(sender.tab?.id!==run.tabId || sender.frameId!==0 || !await allowedPage(sender.url))return {};
    if(msg.action==='report-ready')return {ticket:ticket(run)};
    if(msg.action==='report-stop'&&msg.started===run.started){
      await finishReport(false);
      return {stopped:true};
    }
    if(msg.action!=='report-event'||msg.started!==run.started)return {};
    Reports.add(run,msg.kind,msg.data);
  }
  await save(run);
  return {accepted:true};
}
// Share the selected server’s request budget between tabs.
async function pace(msg,sender,inbox=false) {
  if(inbox){
    if(!msg.base || (await selectedServer())?.base!==msg.base)return {};
  }else if(!sender.tab?.id || sender.frameId!==0 || !await allowedPage(sender.url))return {};
  const owner=inbox?'popup':sender.tab.id;
  const storage=chrome.storage.session||chrome.storage.local;
  const {traffic={}}=await storage.get('traffic');
  const now=Date.now();
  if(msg.action.endsWith('-release')){
    // A suspended document may disappear without releasing. Ignore a late release of another slot.
    if(traffic.lease===msg.lease && traffic.owner===owner){
      delete traffic.lease;
      delete traffic.owner;
      if(Number.isFinite(msg.retryAfter)&&msg.retryAfter>0)
        traffic.blockedUntil=Math.max(traffic.blockedUntil||0,now+msg.retryAfter);
      await storage.set({traffic});
    }
    return {accepted:true};
  }
  if(traffic.blockedUntil>now)return {retryAfter:traffic.blockedUntil-now};
  if(traffic.next>now)return {delay:traffic.next-now};
  const expiry=traffic.owner==='popup'?10000:25000;
  if(traffic.lease && now<traffic.lease+expiry)return {delay:500};
  await storage.set({traffic:{lease:now,owner,next:now+1000}});
  return {lease:now};
}
chrome.runtime.onMessage.addListener((message,sender,reply)=>{
  const popup=sender.url===chrome.runtime.getURL('popup.html') && !sender.tab;
  let task;
  if(message.action==='sync' && popup)task=sync().then(granted=>({granted}));
  else if(message.action==='reset' && popup)task=enqueue(resetLocalData);
  else if(message.action==='inbox-open' && popup)task=enqueue(()=>openPR(message.web));
  else if(popup && ['inbox-acquire','inbox-release'].includes(message.action))task=enqueue(()=>pace(message,sender,true));
  else if(message.action==='report-ready' && !popup)task=enqueue(()=>ready(sender));
  else if(message.action==='api-acquire'||message.action==='api-release')task=enqueue(()=>pace(message,sender));
  else if(message.action?.startsWith('report-'))task=enqueue(()=>diagnostics(message,sender,popup));
  else return;
  task.then(reply,()=>reply({error:true}));
  return true;
});
