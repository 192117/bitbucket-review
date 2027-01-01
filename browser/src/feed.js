(() => {
  'use strict';
  const {el,icon,button,link}=BBR;
  const MiB=1024*1024;
  const generated=/(^|\/)(node_modules\/|(?:package-lock\.json|yarn\.lock|pnpm-lock\.yaml|poetry\.lock|uv\.lock|Cargo\.lock|composer\.lock)$)|(\.min\.(?:css|js)|\.map|\.pb\.go)$/i;
  const lineSelector=(s,n)=>'.bb-row[data-'+(s==='old'?'old':'new')+'="'+Number(n)+'"]';
  const literal=query=>new RegExp(query.replace(/[.*+?^${}()|[\]\\]/g,'\\$&'),'iu');
  function name(file) {
    const path=file.path, last=path.lastIndexOf('/')+1;
    const label=el('div','path');
    if(file.path!==file.oldPath) label.append(el('span','original',file.oldPath),icon('next',14));
    if(last) label.append(el('span','dir',path.slice(0,last)));
    label.append(el('span','filename',path.slice(last)));
    label.title=file.path===file.oldPath?file.path:file.oldPath+' → '+file.path;
    return label;
  }

  class Feed {
    constructor(app, viewport) {
      this.app=app;
      this.viewport=viewport;
      this.files=[];
      this.mounted=new Set();
      this.pending=new Map();
      // Keep the compact patch blocks when decoded diffs leave the viewport's LRU.
      this.blocks=new Map();
      this.cache=new Map();
      this.expanded=new Set();
      this.active=null;
      this.frame=0;
      const moved=()=>{this.app.interacted=true;this.target=this.pinned=null;this.jumping=false;};
      viewport.addEventListener('wheel',moved,{passive:true});
      viewport.addEventListener('touchstart',moved,{passive:true});
      viewport.addEventListener('pointerdown',moved);
      viewport.addEventListener('keydown',e=>{
        if(['ArrowDown','ArrowUp','PageDown','PageUp','Home','End',' '].includes(e.key))moved();
      });
      viewport.addEventListener('scroll',()=>{
        if(this.app.interacted&&!this.pinned&&!this.target){
          clearTimeout(this.scrolling);
          this.scrolling=setTimeout(()=>{this.scrolling=null;this.schedule();},140);
        }
        this.schedule();
      },{passive:true});
      this.sizing=new ResizeObserver(()=>this.schedule());
      this.sizing.observe(viewport);
    }
    reset() {
      clearTimeout(this.scrolling);
      this.scrolling=null;
      this.clearSearch();
      this.target=this.pinned=null;
      this.timing=null;
      this.jumping=false;
      this.active=null;
      for(const ctrl of this.pending.values()) ctrl.abort();
      for(const f of this.mounted) f.paint?.abort();
      this.pending.clear();
      this.mounted.clear();
      this.blocks.clear();
      this.cache.clear();
      this.expanded.clear();
      this.files=[];
      cancelAnimationFrame(this.frame);
      this.frame=0;
      this.viewport.replaceChildren();
    }
    destroy(){this.sizing.disconnect();this.reset();}
    receive(file,block) {
      if(block) this.blocks.set(file.path,block);
      else {
        // A later duplicate invalidates even a preview already shown from the stream.
        this.blocks.delete(file.path);
        const f=this.app.files.find(entry=>entry.path===file.path);
        if(f) {
          this.cache.delete(f);
          f.complete=false;
          f.stats=f.error=null;
          this.updateHeader(f);
          if(this.mounted.has(f))this.paint(f);
        }
      }
      this.schedule();
    }
    newFile(raw) {
      return {...raw, viewed:false, folded:generated.test(raw.path), count:null, threads:[], selected:null};
    }
    header(f) {
      if(f.viewed && this.app.prefs.collapseViewed!==false) f.folded=true;
      const body=f.body=el('div','body');
      const more=button('Действия с файлом','more',()=>this.app.fileMenu(more,f));
      const fold=button('Свернуть файл',null,()=>this.fold(f,!f.folded));
      f.fold=fold;
      const fileName=name(f);
      fileName.onclick=()=>this.fold(f,!f.folded);
      const copy=button('Скопировать путь','copy',()=>this.app.copy(f.path),'tool small copy');
      const stat=f.stat=el('span','counts');
      const threads=f.chat=button('Обсуждения файла','comment',()=>this.app.threadMenu(threads,f),'tool compact');
      const box=f.check=el('input');
      box.type='checkbox';
      box.onchange=()=>this.app.setViewed(f,box.checked);
      const viewed=el('label','viewed',box,el('span','', 'Просмотрено'));
      viewed.title='Просмотрено в этом браузере (V)';
      const top=f.header=el('div','file-head',fold,fileName,copy);
      const state=({ADD:'Новый',DELETE:'Удалён',MOVE:'Перенос',COPY:'Копия',SUBMODULE:'Подмодуль'})[f.type];
      if(state) top.append(el('span','file-tag type-'+f.type,state));
      top.append(el('span','spacer'),stat,threads,viewed,more);
      const section=f.node=el('section','file',top,body);
      section.dataset.path=f.path;
      section.setAttribute('aria-label',f.path);
      this.updateHeader(f);
    }
    updateHeader(f) {
      if(!f.node) return;
      const hidden=f.folded;
      f.node.classList.toggle('folded',hidden);
      f.body.hidden=hidden;
      f.fold.replaceChildren(icon(hidden?'chevronRight':'chevronDown'));
      f.fold.title=hidden?'Развернуть файл':'Свернуть файл';
      f.fold.setAttribute('aria-label',f.fold.title);
      f.fold.setAttribute('aria-expanded',String(!hidden));
      f.check.checked=f.viewed;
      f.check.disabled=this.app.verifying||!f.viewed&&(!f.key||!f.complete);
      f.stat.replaceChildren();
      if(f.truncated) f.stat.append(el('span','warn-text','Часть диффа'));
      else if(f.stats) f.stat.append(el('span','plus','+'+f.stats.added),el('span','minus','−'+f.stats.removed));
      else if(hidden&&!f.viewed&&generated.test(f.path)) f.stat.append(el('span','generated','Сгенерирован'));
      else if(!f.complete) f.stat.append('—');
      f.chat.hidden=!f.threads.length;
      f.chat.replaceChildren(icon('comment',14),String(f.threads.length));
    }
    show(files) {
      const prev=this.files;
      const anchor=this.anchor();
      const keep=new Set(files);
      for(const f of prev) if(!keep.has(f)) {
        this.unmount(f);
        this.pending.get(f)?.abort();
        f.node.remove();
      }
      this.files=files;
      let next=this.viewport.firstElementChild;
      for(const f of files) {
        if(!f.node) this.header(f);
        if(next!==f.node) this.viewport.insertBefore(f.node,next);
        next=f.node.nextElementSibling;
      }
      if(this.target&&!keep.has(this.target.file)) this.target=null;
      if(!keep.has(this.pinned)) this.pinned=null;
      this.restore(anchor);
      if(!keep.has(this.active)) this.activate(files[0]);
      this.schedule();
    }
    anchor() {
      const f=this.active;
      if(!f?.node?.isConnected) return null;
      const top=this.viewport.getBoundingClientRect().top;
      const edge=top+f.header.offsetHeight;
      const rows=f.body.querySelectorAll('.bb-row');
      let lo=0, hi=rows.length;
      while(lo<hi){
        const mid=(lo+hi)>>1;
        if(rows[mid].getBoundingClientRect().bottom<=edge) lo=mid+1; else hi=mid;
      }
      let row=rows[lo], side=row?.dataset.new?'new':'old';
      if(f.selected) {
        const chosen=f.body.querySelector(lineSelector(f.selected.side,f.selected.line));
        const rect=chosen?.getBoundingClientRect();
        if(rect && rect.bottom>edge && rect.top<top+this.viewport.clientHeight) {
          row=chosen;
          side=f.selected.side;
        }
      }
      const offset=(row||f.node).getBoundingClientRect().top-top;
      return {file:f,path:f.path,side,line:row?Number(row.dataset[side]):null,offset};
    }
    restore(a) {
      const f=a?.file;
      if(!f?.node?.isConnected) return;
      const row=a.line?f.body.querySelector(lineSelector(a.side,a.line)):f.node;
      if(row) this.viewport.scrollTop+=row.getBoundingClientRect().top-this.viewport.getBoundingClientRect().top-a.offset;
      else if(f.chunking && f===this.active && !this.target) this.target=a;
    }
    fold(f,folded) {
      if(f.folded===folded)return;
      if(folded) {
        if(this.target?.file===f)this.target=null;
        this.pending.get(f)?.abort();
        this.unmount(f);
      }
      f.folded=folded;
      this.updateHeader(f);
      if(folded && f===this.active) this.viewport.scrollTop=f.node.offsetTop;
      this.schedule();
    }
    collapseViewed(on) {
      const anchor=this.anchor();
      for(const f of this.app.files) if(f.viewed) this.fold(f,on);
      this.restore(anchor);
    }
    all(folded,except) {
      const current=except||this.active;
      for(const f of this.files) {
        if(f===except||(!folded&&f.error?.code==='large')) continue;
        this.fold(f,folded);
      }
      if(current) this.go(current,{keep:true});
    }
    activate(f) {
      if(this.active===f) return;
      this.active=f;
      this.app.tree.activate(f?.path);
    }
    go(file,opts={}) {
      if(!file?.node?.isConnected) return;
      this.target=null;
      this.activate(file);
      this.pinned=file;
      if(opts.search && this.blocks.has(file.path) && file.error?.code==='large') file.error=null;
      if(!opts.keep && file.folded) this.fold(file,false);
      this.viewport.scrollTop=file.node.offsetTop;
      if(opts.line || opts.thread) {
        this.clearSearch();
        this.target={...opts,file};
        if(opts.search)this.search=this.target;
        if(opts.thread) {
          const t=opts.thread;
          if(this.app.prefs.hideComments||t.resolved) this.expanded.add(t.id);
          else this.expanded.delete(t.id);
          if(this.mounted.has(file)) this.paint(file);
        }
      }
      this.jumping=true;
      this.schedule();
    }
    locate() {
      const a=this.target;
      if(!a || !a.file.node.isConnected) return;
      const f=a.file;
      if(f.error) {this.target=null;return;}
      if(!this.cache.has(f)||!this.mounted.has(f)) return;
      // Avoid rescanning every previous chunk while rendering a distant match.
      if(f.chunking && !a.thread && a.line>f.lastLine[a.side])return;
      const row=a.thread?f.body.querySelector('[data-thread="'+Number(a.thread.id)+'"]'):f.body.querySelector(lineSelector(a.side,a.line));
      if(row) {
        if(a.search) this.highlight(row,a);
        else if(a.line && !a.thread && !Number.isFinite(a.offset)) this.select(f,a.side,a.line);
        const offset=Number.isFinite(a.offset)?a.offset:f.header.offsetHeight+(a.search?64:24);
        const target=a.search && this.hit?.mark || row;
        this.viewport.scrollTop+=target.getBoundingClientRect().top-this.viewport.getBoundingClientRect().top-offset;
        if(a.thread) {
          row.classList.remove('jumped');
          row.classList.add('jumped');
        }
        this.target=null;
      } else if(a.thread && !f.matches.some(t=>t.id===a.thread.id)) {
        this.target=null;
        this.app.threadMenu(this.app.comments,f,a.thread.id);
      } else if(!f.chunking) this.target=null;
    }
    select(f,side,line) {
      f.selected={side,line};
      const row=f.body.querySelector(lineSelector(side,line));
      const num=row?.querySelector('.bb-number[data-side="'+side+'"]');
      if(!num)return;
      f.body.querySelector('.bb-selected')?.classList.remove('bb-selected');
      for(const prev of f.body.querySelectorAll('.bb-number[aria-current],.bb-number[tabindex="0"]')) {
        prev.removeAttribute('aria-current');
        prev.tabIndex=-1;
      }
      row.classList.add('bb-selected');
      num.tabIndex=0;
      num.setAttribute('aria-current','true');
    }
    highlight(row,{side,search}) {
      const source=row.querySelector('.bb-number[data-side="'+side+'"]')?.parentElement.querySelector('.bb-source');
      if(!source)return;
      const text=source.textContent;
      const hit=literal(search).exec(text);
      if(!hit)return;
      const mark=el('mark','bb-hit',hit[0]);
      this.hit={source,mark,original:[...source.childNodes]};
      source.replaceChildren(text.slice(0,hit.index),mark,text.slice(hit.index+hit[0].length));
      source.classList.add('bb-hit-line');
      const scroller=this.app.split ? source : row.closest('.bb-diff');
      const bounds=scroller.getBoundingClientRect(), pos=mark.getBoundingClientRect();
      if(pos.left<bounds.left||pos.right>bounds.right)scroller.scrollLeft+=pos.left-bounds.left-32;
    }
    clearSearch() {
      if(this.target?.search) this.target=null;
      this.search=null;
      if(!this.hit)return;
      const {source,original}=this.hit;
      source.classList.remove('bb-hit-line');
      source.replaceChildren(...original);
      this.hit=null;
    }
    schedule(){
      if(this.frame || this.app.destroyed)return;
      const start=BBR.recording?performance.now():null;
      this.frame=requestAnimationFrame(()=>{
        this.frame=0;
        if(start!==null&&BBR.recording){
          const elapsed=performance.now()-start;
          const t=this.timing??={maxFrame:0,slow:0,frames:0};
          t.frames++;
          t.maxFrame=Math.max(t.maxFrame,elapsed);
          if(elapsed>33)t.slow++;
        }
        try {this.update();}
        catch(e) {BBR.trace?.('error',{stage:'render',code:'other'});throw e;}
      });
    }
    reportScroll(){
      if(BBR.recording && this.timing && this.active) {
        BBR.trace('scroll',{...this.timing,index:this.app.files.indexOf(this.active)+1,
          mounted:this.mounted.size,pending:this.pending.size,cached:this.cache.size});
        this.app.measure();
      }
      this.timing=null;
    }
    indexAt(y) {
      let lo=0,hi=this.files.length;
      while(lo<hi){
        const mid=(lo+hi)>>1;
        if(this.files[mid].node.offsetTop<=y) lo=mid+1; else hi=mid;
      }
      return Math.max(0,lo-1);
    }
    update() {
      const v=this.viewport;
      if(!this.files.length || document.hidden || !v.isConnected || !v.clientHeight) return;
      const y=v.scrollTop, h=v.clientHeight;
      const first=this.indexAt(y+3), last=this.indexAt(y+h-1);
      const low=this.indexAt(y-h*2), high=this.indexAt(y+h*3);
      // At the bottom the browser clamps scrollTop. Keep the chosen file while it is visible.
      if(this.pinned && !this.jumping && !this.target &&
         (this.pinned.node.offsetTop>=y+h || this.pinned.node.offsetTop+this.pinned.node.offsetHeight<=y))this.pinned=null;
      if(!this.target&&!this.jumping&&!this.pinned)this.activate(this.files[y>0&&y+h>=v.scrollHeight-2 ? this.files.length-1:first]);
      const near=new Set(this.files.slice(low,high+1));
      const focus=this.app.root.activeElement;
      const selection=this.app.root.getSelection?.();
      for(const f of this.mounted) {
        if(near.has(f)||f.body.contains(focus)||(!selection?.isCollapsed&&selection?.rangeCount&&selection.getRangeAt(0).intersectsNode(f.body))) continue;
        this.unmount(f);
      }
      const visible=this.files.slice(first,last+1);
      const wanted=[this.target?.file,this.pinned,this.jumping?this.active:null,...visible];
      const queue=[...new Set(wanted.filter(f=>f && !f.folded))];
      this.jumping=false;
      for(const [f,ctrl] of this.pending) {
        if(!queue.includes(f) && !this.cache.has(f)) ctrl.abort();
      }
      if(!this.app.restoring) {
        const needed=queue.filter(f=>!this.cache.has(f)&&!f.error&&!this.pending.has(f));
        const local=needed.find(f=>this.blocks.has(f.path));
        if(local)this.request(local);
        else if(needed.length&&!this.pending.size&&(!this.scrolling||this.pinned||this.target))this.request(needed[0]);
      }
      for(const f of near) {
        if(f.folded||this.mounted.has(f)) continue;
        if(this.cache.has(f)||f.error||queue.includes(f)) this.paint(f);
      }
      this.locate();
      this.prune();
    }
    unmount(f){
      if(!this.mounted.delete(f)) return;
      if(this.search?.file===f)this.hit=null;
      this.app.actions.dock(f);
      f.paint?.abort();
      f.chunking=false;
      const height=f.body.offsetHeight;
      f.body.style.minHeight='';
      if(height) f.body.style.height=height+'px';
      f.body.replaceChildren();
    }
    prune() {
      let bytes=0;
      for(const diff of this.cache.values()) bytes+=diff.bytes;
      for(const [f,diff] of this.cache) {
        if(this.cache.size<=24 && bytes<=24*MiB) break;
        if(this.mounted.has(f)||this.pending.has(f)) continue;
        this.cache.delete(f);
        bytes-=diff.bytes;
      }
    }
    remember(f,d) {
      this.cache.delete(f);
      this.cache.set(f,d);
      f.lastReport=null;
      f.complete=!d.truncated;
      f.truncated=d.truncated;
      if(f.truncated&&f.viewed) this.app.progress.set(f,false);
      f.stats=d.empty?null:{added:d.added,removed:d.removed};
    }
    async searchFile(f,query,signal,limit=500) {
      signal?.throwIfAborted();
      const matches=[];
      if(!query)return {matches,partial:false};
      const {app}=this, snapshot=app.snapshot;
      const block=this.blocks.get(f.path);
      let d=this.cache.get(f) || (block && BBRPatch.parse(block,f));
      if(!d) {
        if(app.stale||app.destroyed||app.verifying||app.paused||document.hidden||!snapshot)
          return {matches,partial:true};
        const pending=this.pending.get(f)?.diff;
        try {
          d=await (pending || app.client.diff(snapshot,f,signal,f.context,f.large));
        } catch(error) {
          signal?.throwIfAborted();
          if(error.code==='large'||pending&&error.name==='AbortError')return {matches,partial:true};
          throw error;
        }
        signal?.throwIfAborted();
        if(app.snapshot!==snapshot||app.stale||app.destroyed)return {matches,partial:true};
        if(!pending && !this.cache.has(f) && !this.pending.has(f)) {
          this.remember(f,d);
          f.error=null;
          this.updateHeader(f);
          if(this.mounted.has(f))this.paint(f);
          this.prune();
        }
      }
      const pattern=literal(query);
      for(const hunk of d.hunks) for(const row of hunk.lines) {
        if(!pattern.test(row.text))continue;
        if(matches.length>=limit)return {matches,partial:true};
        matches.push(row.new ? {side:'new',line:row.new} : {side:'old',line:row.old});
      }
      return {matches,partial:!!d.truncated};
    }
    async request(f,context) {
      if(this.pending.has(f)||this.app.stale||this.app.destroyed||document.hidden) return;
      const block=!context&&this.blocks.get(f.path);
      if(!block&&(this.app.verifying||this.app.paused))return;
      if(!block&&this.pending.size) {
        const [victim,ctrl]=this.pending.entries().next().value;
        this.pending.delete(victim);
        ctrl.abort();
        if(this.mounted.has(victim)&&this.cache.has(victim))this.paint(victim);
      }
      if(context) BBR.trace?.('context',{index:this.app.files.indexOf(f)+1});
      const ctrl=new AbortController();
      this.pending.set(f,ctrl);
      f.error=null;
      f.contextError='';
      if(!block) this.paint(f);
      try {
        let d=block&&BBRPatch.parse(block,f);
        if(d){
          if(!f.large&&(d.count>1500||d.bytes>MiB)) {
            // Opening a search hit in an already downloaded patch needs no API request.
            if(this.target?.file===f && this.target.search)f.large=true;
            else throw Object.assign(new Error('Большой файл. Загрузить изменения отдельно?'),{code:'large'});
          }
          f.context=undefined;
        }else{
          if(block)this.blocks.delete(f.path);
          if(this.app.verifying||this.app.paused)return;
          ctrl.diff=this.app.client.diff(this.app.snapshot,f,ctrl.signal,context||f.context,f.large);
          d=await ctrl.diff;
        }
        if(ctrl.signal.aborted) return;
        if(context && !d.truncated && this.cache.get(f)?.hunks.map(h=>h.header).join()===d.hunks.map(h=>h.header).join()) {
          f.contextUnavailable=true;
          f.contextError='Нет дополнительного контекста для этого файла.';
        } else if(context && d.truncated) {
          f.contextError='Новый фрагмент обрезан сервером. Сохранён исходный дифф.';
        } else {
          f.context=context||f.context;
          this.remember(f,d);
        }
      } catch(error) {
        if(ctrl.signal.aborted) return;
        if(this.app.handle(error,'file')) return;
        if(error.code==='missing'||error.code==='denied') this.app.check();
        if(context) f.contextError=error.code?error.message:'Не удалось расширить контекст.';
        else f.error=error;
      } finally {
        if(this.pending.get(f)===ctrl) {
          this.pending.delete(f);
          if((!ctrl.signal.aborted||this.cache.has(f)) && !this.app.destroyed && f.node?.isConnected) {
            this.updateHeader(f);
            if(!f.folded) this.paint(f);
          }
          this.schedule();
        }
      }
    }
    redraw() {
      const a=this.anchor();
      for(const f of this.mounted) if(this.cache.has(f)) this.paint(f,false);
      this.restore(a);
      this.schedule();
    }
    paint(f,hold=true) {
      const a=hold && f.node.offsetTop<=this.viewport.scrollTop ? this.anchor():null;
      this.mounted.add(f);
      this.app.actions.dock(f);
      f.paint?.abort();
      const d=this.cache.get(f), body=f.body;
      if(this.search?.file===f)this.hit=null;
      const url=this.app.route.web+'/diff#'+f.path.split('/').map(encodeURIComponent).join('/');
      const hasContext=Boolean(d&&f.contextError);
      f.chunking=false;
      const height=body.offsetHeight;
      body.style.minHeight='';
      body.style.height='';
      if(!d) {
        if(this.app.paused&&!this.blocks.has(f.path)) {
          body.replaceChildren(el('div','load-block','Дифф пока не загружен'));
        } else if(this.app.stale) {
          body.replaceChildren(el('div','info','Обновите PR для загрузки файла.',link('Bitbucket',url)));
        } else if(f.error) {
          const large=f.error.code==='large';
          const retry=button(large?'Раскрыть файл':'Повторить',null,()=>{
            if(large) f.large=true;
            this.request(f);
          },'action');
          retry.textContent=retry.title;
          body.replaceChildren(el('div','info',f.error.code?f.error.message:'Не удалось загрузить дифф.',retry,link('Bitbucket',url)));
        } else {
          body.replaceChildren(el('div','load-block',el('span','spinner'),'Загрузка изменений…'));
        }
      } else {
        this.cache.delete(f);
        this.cache.set(f,d);
        f.paint=new AbortController();
        const code=el('div','patch');
        body.replaceChildren();
        if(d.truncated||hasContext) body.append(el('div','info warn',icon('warning'),hasContext?f.contextError:
          'Bitbucket вернул только часть изменений.',link('Открыть в Bitbucket',url)));
        else if(this.pending.has(f)) body.append(el('div','info',el('span','spinner'),'Загрузка контекста…'));
        body.append(code);
        f.matches=[];
        for(const t of f.threads) {
          const match=BBRApi.matchThread(t,this.app.snapshot,f,d);
          if(match) f.matches.push({...t,match});
        }
        const {wrap,hideComments,ignoreWhitespace,syntax}=this.app.prefs;
        const restoreHit=()=>{
          const a=this.search;
          if(a?.file!==f||this.target===a||this.hit)return;
          const row=body.querySelector(lineSelector(a.side,a.line));
          if(row)this.highlight(row,a);
        };
        let above;
        BBRDiff.render(code,{
          onChunked:lastLine=>{f.chunking=true;f.lastLine=lastLine;},
          beforeChunk:()=>{
            above=f!==this.active&&f.node.offsetTop<this.viewport.scrollTop?this.anchor():null;
          },
          afterChunk:done=>{
            if(done) {
              f.chunking=false;
              body.style.minHeight='';
              restoreHit();
            }
            if(above)this.restore(above);
            if(this.target?.file===f)this.locate();
            this.schedule();
          },
          route:this.app.route,repoId:this.app.pull?.repoId,
          onAttachment:(id,signal)=>this.app.attachment(id,signal),
          onReview:this.app.actions.available()?(op,item,trigger)=>this.app.actions.act(op,item,trigger,f):null,
          file:f,diff:d,split:this.app.split,wrap,threads:f.matches,expanded:this.expanded,hideComments,ignoreWhitespace,syntax,
          selected:f.selected,signal:f.paint.signal,url,
          onCopyLine:(side,line)=>this.app.copyLine(f,side,line),
          onCopyThread:id=>this.app.copyThread(id),
          onLine:(side,line)=>this.select(f,side,line),
          onToggle:id=>{
            const t=f.matches.find(t=>t.id===id);
            BBR.trace?.('thread',{opened:(hideComments||t?.resolved)!==this.expanded.has(id)});
            if(this.expanded.has(id)) this.expanded.delete(id);
            else this.expanded.add(id);
            this.paint(f);
            body.querySelector('[data-thread="'+Number(id)+'"]')?.querySelector('.bb-comment-toggle')?.focus({preventScroll:true});
          },
          onContext:this.app.verifying||this.app.paused||f.contextUnavailable||d.truncated||this.app.stale||this.pending.has(f)||(f.context||0)>=200?null:
            ()=>this.request(f,Math.min(200,(f.context??10)+20))
        });
        if(f.chunking) body.style.minHeight=height+'px';
        else restoreHit();
        if(BBR.recording && f.lastReport!==f.matches.length) {
          f.lastReport=f.matches.length;
          if(f.threads.length>f.matches.length)BBR.trace('lineMatch',{index:this.app.files.indexOf(f)+1,
            matched:f.matches.length,outside:f.threads.length-f.matches.length,truncated:d.truncated});
          BBR.trace('draw',{index:this.app.files.indexOf(f)+1,rows:d.hunks.reduce((n,h)=>n+h.lines.length,0),
            threads:f.matches.length,ms:performance.now()-this.app.loadTime,first:this.app.firstPaint,
            truncated:d.truncated,binary:d.binary,split:this.app.split});
          this.app.firstPaint=false;
          this.app.measure();
        }
      }
      if(a) this.restore(a);
    }
  }
  BBR.Feed=Feed;
})();
