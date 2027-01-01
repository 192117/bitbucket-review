(() => {
  'use strict';
  const {el,theme}=BBR;
  const {parseRoute}=BBRApi;
  let current, tab, mount, slot, tabs, reference, review, host, back, frame, lastAddress;
  let generation=0, opening=false;
  const lifetime=new AbortController();
  const signal=lifetime.signal;
  let ticket,expiry, retry, attempt=0;
  let navInfo={tabs:0,links:0};
  const visible=node=>!!node?.isConnected && !!node.getClientRects?.().length;
  function setRecording(next){
    clearTimeout(expiry);
    ticket=next;
    BBR.recording=!!ticket;
    BBR.markCount=ticket?.marks||0;
    BBR.recordingUntil=ticket?.until;
    review?.updateRecording();
    if(!ticket)return;
    expiry=setTimeout(()=>setRecording(),Math.max(0,next.until-Date.now()));
    tracePage();
    if(review) {
      traceOpen();
      // Recording may start halfway through a review. Describe only what is already on screen.
      const {files,feed}=review;
      if(review.snapshot)BBR.trace('list',{files:files.length,partial:!review.completeList,persistent:!!review.progress?.writable});
      if(review.snapshot&&!review.verifying&&!review.commit)BBR.trace('patch',{files:files.length,matched:feed.blocks.size,missing:files.length-feed.blocks.size});
      if(review.historyStats&&!review.commit)BBR.trace('history',review.historyStats);
      const f=feed.active,d=feed.cache.get(f);
      if(d&&feed.mounted.has(f))BBR.trace('draw',{index:files.indexOf(f)+1,rows:f.body.querySelectorAll('.bb-row').length,
        threads:f.matches?.length||0,truncated:d.truncated,binary:d.binary,split:review.split});
      review.measure();
    }
  }
  BBR.stopRecording=async()=>{
    const started=ticket?.started;
    if(!started)return;
    try {
      const answer=await chrome.runtime.sendMessage({action:'report-stop',started});
      if(ticket?.started===started){
        if(answer?.stopped)setRecording();
        else review?.notify('Остановите диагностику через значок расширения');
      }
    }catch{review?.notify('Остановите диагностику через значок расширения');}
  };
  BBR.trace=(kind,data={})=>{
    if(!ticket)return;
    const run=ticket;
    if(Date.now()>=run.until){setRecording();return;}
    const end=()=>{if(ticket===run)setRecording();};
    try {
      chrome.runtime.sendMessage({action:'report-event',started:run.started,kind,data})
        .then(answer=>{if(!answer?.accepted)end();},end);
    }catch{end();}
  };
  function traceOpen(){
    if(ticket)BBR.trace('open',{attached:visible(mount),width:globalThis.innerWidth,height:innerHeight,
      top:parseInt(host.style.top),dark:host.dataset.theme==='dark',scale:(globalThis.devicePixelRatio||1)*100});
  }
  function tracePage(){
    if(ticket)BBR.trace('page',{route:!!current,attached:visible(mount),...navInfo});
  }
  const sheet=new CSSStyleSheet();
  sheet.replaceSync(BBR.styles);

  function rootFor(node){
    const root=node.attachShadow({mode:node===host?'closed':'open'});
    root.adoptedStyleSheets=[sheet];
    theme(root);
    return root;
  }
  function locate(route){
    const valid=a=>{
      const parsed=parseRoute(a.href);
      return parsed?.web===route.web &&
        /^\/(diff|commits|overview)(?:[?#/]|$)/.test(a.href.slice(parsed.web.length)) &&
        !a.closest('article, .comment-content, [contenteditable=true]');
    };
    const links=[...document.querySelectorAll('a[href*="/pull-requests/"],a[href^="./"],[role=tablist] a[href],.tabs-menu a[href],.pull-request-tabs a[href],#pull-request-tabs a[href]')]
      .filter(a=>valid(a)&&a.getClientRects().length);
    const buttons=[...document.querySelectorAll('[role=tab],.aui-tabs .tabs-menu a,[data-testid*="tab"] button')];
    navInfo={links:links.length,tabs:buttons.filter(visible).length};
    const byName=items=>items.find(e=>e.getClientRects().length&&/^(diff|изменения|различия)(?:\s|$)/i.test(e.textContent.trim()));
    const diff=links.find(a=>a.href.slice(route.web.length).startsWith('/diff')&&
      (a.closest('[role=tablist],nav,.tabs-menu,.pull-request-tabs,#pull-request-tabs')||byName([a])))||byName(buttons.filter(b=>!b.href||valid(b)));
    const ref=diff||links.find(a=>a.closest('[role=tablist],nav,.tabs-menu'));
    if(!ref||!ref.getClientRects().length)return null;
    const bar=ref.closest('[role=tablist],ul,nav,.tabs-menu,.pull-request-tabs,#pull-request-tabs')||ref.parentElement;
    if(!bar||bar===document.body||bar===ref)return null;
    let item=ref;
    while(item.parentElement && item.parentElement!==bar && item.parentElement.querySelectorAll('a,button,[role=tab]').length<=1) {
      item=item.parentElement;
    }
    return {bar,ref,item};
  }

  // Keep the text baseline of the neighbouring Bitbucket tab even when its label is nested.
  function labelCenter(node){
    const walker=document.createTreeWalker(node,NodeFilter.SHOW_TEXT);
    for(let text=walker.nextNode();text;text=walker.nextNode()){
      if(!text.data.trim())continue;
      const range=document.createRange();
      range.selectNodeContents(text);
      const box=range.getBoundingClientRect();
      if(box.height)return box.top+box.height/2;
    }
  }
  function alignTab(){
    if(!visible(reference)||!visible(mount))return;
    const rect=reference.getBoundingClientRect(),bar=tabs.getBoundingClientRect();
    const style=getComputedStyle(reference);
    for(const prop of ['fontFamily','fontSize','fontWeight','lineHeight','letterSpacing'])tab.style[prop]=style[prop];
    tab.style.paddingInline=Math.max(8,parseFloat(style.paddingLeft)||0)+'px '+Math.max(8,parseFloat(style.paddingRight)||0)+'px';
    const singleRow=bar.height>=rect.height && bar.height<=64;
    mount.style.height=rect.height+'px';
    tab.style.height=(singleRow?bar.height:rect.height)+'px';
    tab.style.top=(singleRow?bar.top:rect.top)-mount.getBoundingClientRect().top+'px';
    tab.style.paddingTop=tab.style.paddingBottom='0px';
    const offset=labelCenter(reference)-labelCenter(tab);
    if(Number.isFinite(offset)&&Math.abs(offset)<12)
      tab.style[offset>0?'paddingTop':'paddingBottom']=Math.abs(2*offset)+'px';
  }

  // The host can paint the selection on the link, its list item or a pseudo-element.
  // Keep native classes, links, event handlers and inline styles intact.
  const muted=new CSSStyleSheet();
  let restoreSelection;
  function selectedTab(){
    return tabs?.querySelector('[aria-selected=true],[aria-current=page],[aria-current=true],.active-tab,.aui-nav-selected,.active,.selected')||
      [...(tabs?.querySelectorAll('a[href]')||[])].find(a=>a.href.split(/[?#]/)[0]===location.origin+location.pathname);
  }
  function selectTab(){
    tab?.setAttribute('aria-pressed','true');
    const selected=selectedTab();
    if(!selected)return;
    const controls=tabs.querySelector('[aria-selected=true][aria-controls]');
    const pane=controls&&document.getElementById(controls.getAttribute('aria-controls'));
    const makeInert=pane&&!pane.inert&&!pane.contains(tabs)&&!pane.contains(host)&&pane.getAttribute('role')==='tabpanel';
    const link=selected.querySelector('[role=tab],a,button')||selected;
    const parent=link.closest('li');
    const nodes=new Set([selected,link]);
    if(parent&&tabs.contains(parent))nodes.add(parent);
    const changed=[];
    for(const node of nodes){
      for(const attr of ['aria-selected','aria-current']){
        const old=node.getAttribute(attr);
        if(!old||old==='false')continue;
        changed.push([node,attr,old]);
      }
    }
    const idle=tab.style.getPropertyValue('--tab-color')||'inherit';
    muted.replaceSync(`
      [data-bbr-muted] {color:${idle}!important;box-shadow:none!important;border-color:transparent!important;background:transparent!important}
      [data-bbr-muted]::before,[data-bbr-muted]::after {opacity:0!important}
    `);
    document.adoptedStyleSheets=[...document.adoptedStyleSheets,muted];
    restoreSelection=()=>{
      document.adoptedStyleSheets=document.adoptedStyleSheets.filter(s=>s!==muted);
      if(makeInert)pane.inert=false;
      for(const node of nodes)node.removeAttribute('data-bbr-muted');
      for(const [node,attr,old] of changed)if(node.getAttribute(attr)==='false')node.setAttribute(attr,old);
      restoreSelection=null;
    };
    if(makeInert)pane.inert=true;
    for(const node of nodes)node.setAttribute('data-bbr-muted','');
    for(const [node,attr] of changed)node.setAttribute(attr,'false');
  }

  // The tab strip is usually inset from the edge of the repository sidebar.
  function leftEdge(bar,top){
    const limit=Math.min(innerWidth*.4,450,bar?.left>=32?bar.left+1:96);
    const y=Math.min(innerHeight-1,Math.max(top+24,innerHeight/2));
    for(const node of document.elementsFromPoint(8,y)){
      const r=node.getBoundingClientRect();
      if(r.left<=8 && r.right>=32 && r.right<=limit && r.height>=innerHeight*.4)return Math.ceil(r.right);
    }
    let left=bar?.left||0;
    for(let node=tabs?.parentElement;node&&node!==document.body;node=node.parentElement){
      const r=node.getBoundingClientRect();
      if(r.left>=32&&r.left<=left&&r.right>=innerWidth*.7)left=r.left;
    }
    return left>=32&&left<=limit?Math.ceil(left):0;
  }
  function place(){
    if(!host)return;
    const rect=tabs?.getBoundingClientRect();
    const top=rect&&rect.bottom>0&&rect.bottom<=innerHeight*.44?Math.ceil(rect.bottom):0;
    host.style.top=top+'px';
    host.style.left=leftEdge(rect,top)+'px';
    host.style.setProperty('--top',top+'px');
    if(review)BBR.theme(review.root,review.prefs.theme);
  }
  function close(focus=true){
    if(focus && review && !review.actions.leave())return;
    generation++;
    opening=false;
    const previous=review;
    if(previous)BBR.trace('close');
    review=null;
    try{previous?.destroy();}
    finally{
      host?.remove();
      host=null;
      restoreSelection?.();
      tab?.setAttribute('aria-pressed','false');
      if(focus && back?.isConnected)back.focus({preventScroll:true});
      back=null;
    }
  }
  async function open(){
    const route=parseRoute(location.href);
    if(!route||!chrome.runtime.id)return false;
    if(review||opening)return true;
    opening=true;
    const version=++generation;
    try {
      const {prefs}=await chrome.storage.local.get('prefs').catch(()=>({}));
      if(signal.aborted||version!==generation||parseRoute(location.href)?.web!==route.web)return false;
      back=tab||document.activeElement;
      host=el('div','');
      host.setAttribute('data-bbr-view','');
      host.style.cssText='all:initial;position:fixed;inset:0;display:block;z-index:2147482000;isolation:isolate;';
      const root=rootFor(host);
      if(prefs?.theme)theme(root,prefs.theme);
      document.body.append(host);
      place();
      selectTab();
      traceOpen();
      review=new BBR.Review(root,route,()=>close(),prefs);
      return true;
    } catch(e) {
      BBR.trace('error',{stage:'open',code:'other',reason:e?.name});
      close();
      return false;
    } finally { if(version===generation)opening=false; }
  }
  const resize=new ResizeObserver(()=>{alignTab();place();});
  function detach(){
    restoreSelection?.();
    if(tabs)resize.unobserve(tabs);
    if(reference)resize.unobserve(reference);
    slot?.remove();
    reference=tabs=mount=tab=slot=null;
  }
  function attach(route){
    const target=locate(route);
    if(!target)return;
    detach();
    tabs=target.bar;
    reference=target.ref;
    mount=el('span','');
    mount.style.cssText='display:inline-flex;align-self:stretch;vertical-align:top;flex-shrink:0;';
    mount.setAttribute('data-bbr-tab','');
    const shadow=rootFor(mount);
    tab=el('button','changes-tab','Changes');
    const active=selectedTab();
    const idle=active?.contains(reference)?[...tabs.querySelectorAll('a,[role=tab]')].find(a=>!active.contains(a)&&visible(a)):reference;
    if(idle)tab.style.setProperty('--tab-color',getComputedStyle(idle).color);
    if(active)tab.style.setProperty('--tab-active',getComputedStyle(active.querySelector('a,[role=tab]')||active).color);
    tab.type='button';
    tab.title='Все файлы PR одной лентой';
    tab.setAttribute('aria-pressed',String(!!review));
    tab.onclick=e=>{
      e.stopPropagation();
      if(!e.isTrusted)return;
      if(review||opening)close();
      else open();
    };
    shadow.append(tab);
    if(target.item.tagName==='LI'){
      slot=el('li','',mount);
      slot.style.cssText='display:inline-flex;align-self:stretch;vertical-align:top;flex:none;list-style:none;padding:0;margin:0;';
    }else slot=mount;
    target.item.after(slot);
    resize.observe(tabs);
    resize.observe(reference);
    alignTab();
    if(review) selectTab();
    tracePage();
    place();
  }

  function sync(){
    frame=0;
    if(!chrome.runtime.id){shutdown();return;}
    const route=parseRoute(location.href);
    if(current?.web!==route?.web||lastAddress!==location.pathname) {
      close(false);
      detach();
      clearTimeout(retry);
      retry=null;
      attempt=0;
      current=route;
      lastAddress=location.pathname;
    }
    if(!route)return;
    if(host&&!host.isConnected)close(false);
    if(!visible(mount)||!reference?.isConnected||!tabs?.isConnected){
      try {attach(route);}
      catch {BBR.trace('error',{stage:'attach',code:'other'});detach();}
      if(!visible(mount)&&!retry&&attempt<3) {
        retry=setTimeout(()=>{retry=null;schedule();},[250,900,2400][attempt++]);
      }
    }
    if(mount)theme(mount.shadowRoot);
    place();
  }
  function schedule(){
    if(!frame)frame=requestAnimationFrame(sync);
  }
  const observer=new MutationObserver(()=>{
    if(lastAddress!==location.pathname||current&&(!mount?.isConnected||!reference?.isConnected||host&&!host.isConnected))schedule();
  });
  const appearance=new MutationObserver(schedule);
  function message(msg,_sender,reply){
    if(msg.action==='off'){
      const progress=msg.reset && review?.progress;
      if(progress)progress.writable=false;
      shutdown();
      if(progress){
        progress.writes.then(()=>reply(true),()=>reply(false));
        return true;
      }
      reply(true);
      return;
    }
    if(msg.action==='record-off'){
      if(ticket?.started===msg.started)setRecording();
      reply(true);return;
    }
    if(msg.action==='open'){
      sync();
      if(msg.ticket && ticket?.started!==msg.ticket.started)setRecording(msg.ticket);
      open().then(reply);
      return true;
    }
  }
  function shutdown(){
    observer.disconnect();
    appearance.disconnect();
    resize.disconnect();
    lifetime.abort();
    clearTimeout(retry);
    setRecording();
    cancelAnimationFrame(frame);
    close(false);
    detach();
    try{chrome.runtime.onMessage.removeListener(message);}catch{}
    globalThis.__bbrInstalled=false;
  }
  chrome.runtime.onMessage.addListener(message);
  globalThis.__bbrInstalled=true;
  window.addEventListener('error',e=>{
    if(ticket&&chrome.runtime.getURL && e.filename===chrome.runtime.getURL('changes.js'))
      BBR.trace('error',{stage:'script',code:'other',reason:e.error?.name,scriptLine:e.lineno});
  },{signal});
  window.addEventListener('popstate',schedule,{signal});
  window.addEventListener('hashchange',schedule,{signal});
  window.addEventListener('pageshow',schedule,{signal});
  window.addEventListener('beforeunload',event=>{
    if(review?.actions.busy||review?.actions.editor?.querySelector('textarea').value.trim()){
      event.preventDefault();
      event.returnValue=true;
    }
  },{signal});
  window.addEventListener('pagehide',()=>close(false),{signal});
  window.addEventListener('resize',schedule,{signal});
  window.addEventListener('scroll',place,{passive:true,signal});
  window.navigation?.addEventListener('currententrychange',schedule,{signal});
  document.addEventListener('visibilitychange',schedule,{signal});
  document.addEventListener('click',e=>{
    if((review||opening)&&e.isTrusted&&!e.composedPath().includes(mount)&&!e.composedPath().includes(host)){
      if(review&&!review.actions.leave()){
        e.preventDefault();
        e.stopImmediatePropagation();
        return;
      }
      close(false);
    }
  },{capture:true,signal});
  observer.observe(document.body,{subtree:true,childList:true});
  for(const node of [document.documentElement,document.body])appearance.observe(node,{attributes:true,attributeFilter:['class','data-color-mode','data-theme']});
  sync();
  if(chrome.runtime.sendMessage) {
    chrome.runtime.sendMessage({action:'report-ready'}).then(answer=>{
      if(!signal.aborted&&!ticket && answer?.ticket)setRecording(answer.ticket);
      if(!signal.aborted && answer?.open && parseRoute(location.href)?.web===answer.open)open();
    }).catch(()=>{});
  }
})();
