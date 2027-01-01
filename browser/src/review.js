(() => {
  'use strict';
  const {el,icon,button,link}=BBR;
  const extension=f=>f.path.split('/').pop().match(/\.([^.]+)$/)?.[1]?.toLowerCase() || 'Без расширения';
  const fatal=error=>['auth','user'].includes(error.code);
  const threadFilters=[['involved','Мои обсуждения'],['hasDraft','Мои черновики'],['newReply','Новые ответы']];
  const rangeKey=c=>c?.mode?[c.mode,c.parent,c.id].join(':'):c?.id;
  function action(label,fn,cls='action') {
    const b=button(label,null,fn,cls);
    b.textContent=label;
    return b;
  }
  class Review {
    constructor(root,route,close,prefs) {
      this.root=root;
      this.close=close;
      this.route=route;
      this.prefs={mode:'inline',theme:'auto',width:280,wrap:false,hideComments:false,shortcuts:true,...prefs};
      this.alive=new AbortController();
      this.files=[];
      this.threads=[];
      this.published=[];
      this.actions=new BBR.ReviewActions(this);
      this.filter={};
      this.treePanel=el('aside','navigator');
      this.tree=BBRTree.create(this.treePanel,{
        onSelect:path=>{
          const f=this.files.find(x=>x.path===path);
          if(f){
            this.go(f);
            if(this.narrow) this.toggleTree(false);
          }
        },
        onClose:()=>this.toggleTree(false),
        onReset:()=>this.resetFilters()
      });
      this.viewport=el('div','viewport');
      this.viewport.tabIndex=0;
      this.viewport.setAttribute('aria-label','Диффы файлов');
      this.feed=new BBR.Feed(this,this.viewport);
      this.search=new BBR.DiffSearch(this);
      this.notice=el('div','notice');
      this.notice.setAttribute('role','status');
      this.notice.hidden=true;
      this.empty=el('div','empty');
      this.toast=el('div','toast');
      this.toast.hidden=true;
      this.toast.setAttribute('role','status');
      this.panel=el('section','workspace',this.toolbar(),this.diagnostics,this.search.bar,this.notice,
        this.content=el('div','layout',this.treePanel,this.resizeHandle(),
          el('div','main',this.viewport,this.empty)),this.toast);
      this.panel.tabIndex=-1;
      this.panel.setAttribute('aria-label','Изменения PR #'+route.id);
      root.append(this.panel);
      this.observe();
      this.layout();
      this.panel.focus({preventScroll:true});
      this.load();
    }

    toolbar() {
      this.nav=button('Показать дерево (Shift + F)','panel',()=>this.toggleTree(!this.openTree));
      this.caption=el('strong','caption','Все изменения PR');
      this.range=button('Выбрать изменения','branch',()=>this.commits(),'tool range');
      this.range.append(this.caption,icon('chevronDown'));
      this.readOnly=el('span','readonly','Только чтение');
      this.readOnly.hidden=true;
      this.range.disabled=true;
      this.total=el('span','total');
      this.record=action('Поставить метку',()=>{
        const f=this.feed.active;
        const number=++BBR.markCount;
        BBR.trace('mark',{number,index:this.files.indexOf(f)+1,split:this.split,loaded:this.feed.cache.has(f)});
        this.measure();
        this.notify('Метка № '+number+' в журнале');
      },'record');
      this.record.title='Добавить метку к скриншоту. Скачать журнал можно через значок расширения.';
      this.record.setAttribute('aria-label',this.record.title);
      this.time=el('span','diagnostic-time');
      this.diagnostics=el('div','diagnostics',this.time,this.record,
        action('Остановить',e=>{if(e.isTrusted!==false)BBR.stopRecording();}));
      this.updateRecording();
      this.counter=el('span','progress');
      this.countLabel=el('span','progress-label');
      this.comments=button('Обсуждения','comment',()=>this.threadMenu(this.comments),'tool compact discussions');
      this.filterButton=button('Фильтры','filter',()=>this.filters());
      this.inline=button('Inline · в одну колонку','inline',()=>this.change({mode:'inline'}));
      this.two=button('Side-by-side · рядом','split',()=>this.change({mode:'split'}));
      this.refresh=button('Обновить PR','refresh',()=>this.load());
      this.options=button('Настройки просмотра','settings',()=>this.settings());
      const back=button('Вернуться в Bitbucket','close',this.close);
      return el('div','toolbar',this.nav,this.range,this.total,this.readOnly,el('div','spacer'),
        el('div','reviewed',this.counter,this.countLabel),this.comments,el('span','divider'),
        this.search.toggle,this.filterButton,el('div','segment',this.inline,this.two),
        this.refresh,this.options,this.actions.control,back);
    }
    updateRecording(){
      clearTimeout(this.recordTimer);
      const seconds=Math.ceil((BBR.recordingUntil-Date.now())/1000);
      this.diagnostics.hidden=this.record.hidden=!BBR.recording||seconds<=0;
      if(this.record.hidden)return;
      this.time.textContent='Диагностика · '+Math.floor(seconds/60)+':'+String(seconds%60).padStart(2,'0');
      this.recordTimer=setTimeout(()=>this.updateRecording(),1000);
    }
    resizeHandle(){
      const r=el('div','resizer');
      r.tabIndex=0;
      r.setAttribute('role','separator');
      r.setAttribute('aria-label','Ширина дерева');
      r.setAttribute('aria-orientation','vertical');
      r.setAttribute('aria-valuemin','220');
      r.setAttribute('aria-valuemax','420');
      const set=n=>{
        this.prefs.width=Math.min(420,Math.max(220,n));
        this.layout();
      };
      r.onpointerdown=e=>{if(e.button===0)r.setPointerCapture(e.pointerId);};
      r.onpointermove=e=>{if(r.hasPointerCapture(e.pointerId))set(e.clientX-this.panel.getBoundingClientRect().left);};
      r.onlostpointercapture=()=>this.savePrefs();
      r.ondblclick=()=>{set(280);this.savePrefs();};
      r.onkeydown=e=>{
        if(e.key==='ArrowRight'||e.key==='ArrowLeft'){
          e.preventDefault();
          set(this.prefs.width+(e.key==='ArrowRight'?12:-12));
          this.savePrefs();
        }
      };
      this.resizer=r;
      return r;
    }
    layout(){
      BBR.theme(this.root,this.prefs.theme);
      const width=this.panel.clientWidth||innerWidth;
      const narrow=width<900;
      if(this.narrow!==narrow) {
        this.narrow=narrow;
        this.openTree=width>=1200&&!this.prefs.treeHidden;
      }
      this.panel.classList.toggle('narrow',narrow);
      this.panel.classList.toggle('tree-on',this.openTree);
      this.panel.style.setProperty('--tree-width',this.prefs.width+'px');
      this.resizer.setAttribute('aria-valuenow',this.prefs.width);
      this.nav.setAttribute('aria-pressed',String(this.openTree));
      this.nav.title=this.openTree?'Скрыть дерево (Shift + F)':'Показать дерево (Shift + F)';
      this.nav.setAttribute('aria-label',this.nav.title);
      const space=width-(!narrow&&this.openTree?this.prefs.width:0);
      const was=this.split;
      this.split=this.prefs.mode==='split' && space>=680;
      this.two.disabled=space<680;
      this.two.title=this.two.disabled?'Расширьте окно для двух колонок':'Side-by-side · рядом';
      this.inline.setAttribute('aria-pressed',String(!this.split));
      this.two.setAttribute('aria-pressed',String(this.split));
      if(this.split!==was) this.feed.redraw();
      this.measure();
    }
    measure(){
      if(!BBR.recording||this.destroyed)return;
      clearTimeout(this.measureTimer);
      this.measureTimer=setTimeout(()=>{
        const overflow=node=>!!node&&node.scrollWidth>node.clientWidth+1;
        BBR.trace('layout',{width:this.panel.clientWidth,height:this.panel.clientHeight,
          top:this.panel.getBoundingClientRect().top,nav:this.openTree,split:this.split,wrap:this.prefs.wrap,
          toolbarOverflow:overflow(this.panel.firstElementChild),fileOverflow:overflow(this.feed.active?.header),
          treeOverflow:this.openTree&&overflow(this.treePanel.querySelector('.bt-body')),bodyOverflow:overflow(this.viewport)});
      },220);
    }
    toggleTree(visible){
      BBR.trace?.('tree',{visible});
      this.openTree=visible;
      if(!this.narrow) this.change({treeHidden:!visible});
      else this.layout();
      if(visible) this.tree.focus();
      else this.nav.focus({preventScroll:true});
    }
    savePrefs(){
      chrome.storage.local.set({prefs:this.prefs}).catch(()=>this.notify('Настройки действуют до закрытия страницы'));
    }
    change(patch){
      this.dismiss();
      Object.assign(this.prefs,patch);
      this.savePrefs();
      if('hideComments' in patch) this.feed.expanded.clear();
      this.layout();
      if('collapseViewed' in patch)this.feed.collapseViewed(patch.collapseViewed);
      if('wrap' in patch||'hideComments' in patch||'syntax' in patch||'ignoreWhitespace' in patch)this.feed.redraw();
      if(!('treeHidden' in patch))BBR.trace?.('mode',{split:this.split,wrap:this.prefs.wrap,
        hidden:this.prefs.hideComments,dark:this.root.host.dataset.theme==='dark'});
    }
    observe(){
      const {signal}=this.alive;
      this.resize=new ResizeObserver(()=>this.layout());
      this.resize.observe(this.panel);
      for(const type of ['keydown','keyup','keypress']){
        this.root.addEventListener(type,e=>{
          if(type==='keydown')this.key(e);
          // Bitbucket sees the shadow host as the target, even while typing in the path filter.
          if(e.target.matches('input,textarea,select')||e.target.isContentEditable)e.stopPropagation();
        },{signal});
      }
      this.root.addEventListener('pointerdown',e=>{
        if(!this.menu?.contains(e.target)&&!this.opener?.contains(e.target)) this.dismiss(false);
        if(this.openTree&&this.narrow&&this.viewport.contains(e.target))this.toggleTree(false);
      },{signal});
      this.viewport.addEventListener('scroll',()=>{
        if(this.opener!==this.actions.control)this.dismiss(false);
        clearTimeout(this.saveTimer);
        this.saveTimer=setTimeout(()=>this.remember(),450);
      },{signal});
      const resume=()=>{
        if(document.hidden||Date.now()-this.lastCheck<3000||this.actions.editor||this.menu)return;
        this.check();
      };
      window.addEventListener?.('focus',resume,{signal});
      document.addEventListener('visibilitychange',()=>{
        if(document.hidden) {
          for(const [f,c] of this.feed.pending) if(f!==this.feed.active) c.abort();
        } else {
          resume();
          this.feed.schedule();
        }
      },{signal});
      this.onStorage=(changes,area)=>{
        if(area!=='local')return;
        const theme=changes.prefs?.newValue?.theme;
        if(theme&&theme!==this.prefs.theme){
          this.prefs.theme=theme;
          BBR.theme(this.root,theme);
        }
        const p=this.progress;
        if(!p?.writable)return;
        let dirty=false;
        for(const [key,change] of Object.entries(changes)){
          const f=p.keys.get(key);
          if(!f) continue;
          const value=p.fresh(change.newValue);
          if(value) p.records[key]=change.newValue;
          else {delete p.records[key];p.temporary.delete(key);}
          if(value!==f.viewed && !f.truncated) {
            f.viewed=value;
            if(f.node&&(!value||this.prefs.collapseViewed!==false))this.feed.fold(f,value);
            this.feed.updateHeader(f);
            dirty=true;
          }
        }
        if(dirty) this.filterFiles();
      };
      chrome.storage.onChanged.addListener(this.onStorage);
    }
    remember(){
      this.feed.reportScroll();
      const a=this.feed.anchor();
      if(a&&!this.destroyed&&!this.stale&&!this.verifying) this.progress?.save(a.file,a);
    }
    destroy(){
      this.remember();
      clearTimeout(this.measureTimer);
      clearTimeout(this.recordTimer);
      this.search.close(false);
      this.destroyed=true;
      this.dismiss(false);
      this.operation?.abort();
      this.alive.abort();
      clearTimeout(this.retryTimer);
      this.resize.disconnect();
      this.feed.destroy();
      this.tree.destroy();
      chrome.storage.onChanged.removeListener(this.onStorage);
      clearTimeout(this.saveTimer);
      clearTimeout(this.toastTimer);
      this.panel.remove();
    }
    feedback(text,fn,label='Повторить'){
      delete this.notice.dataset.review;
      this.notice.replaceChildren();
      this.notice.hidden=!text;
      if(text) this.notice.append(icon('warning'),el('span','',text));
      if(fn) this.notice.append(action(label,fn));
    }
    notify(message, undo){
      clearTimeout(this.toastTimer);
      this.toast.hidden=false;
      this.toast.replaceChildren(message);
      if(undo) this.toast.append(action('Отменить',()=>{this.toast.hidden=true;undo();}));
      this.toastTimer=setTimeout(()=>{this.toast.hidden=true;},5000);
    }
    copy(value,message='Путь скопирован'){
      Promise.resolve().then(()=>navigator.clipboard.writeText(value)).then(()=>this.notify(message),
        ()=>this.notify('Браузер запретил копирование'));
    }
    copyThread(id){
      this.copy(this.route.web+'/overview?commentId='+id+'#comment-'+id,'Ссылка на обсуждение скопирована');
    }
    copyLine(file,side,line){
      if(!this.snapshot||!this.files.includes(file)||!Number.isSafeInteger(line)||line<1)return;
      const old=side==='old';
      const path=old?file.oldPath:file.path;
      const ref=old?this.snapshot.from:this.snapshot.to;
      const source=!old||!!this.commit;
      const fork=source&&this.pull.sourceProject&&this.pull.sourceRepo;
      const project=fork?this.pull.sourceProject:this.route.project;
      const repo=fork?this.pull.sourceRepo:this.route.repo;
      if([project,repo].some(x=>x==='.'||x==='..'))return this.notify('Не удалось определить репозиторий');
      const url=this.route.base+'/projects/'+encodeURIComponent(project)+'/repos/'+encodeURIComponent(repo)+
        '/browse/'+path.split('/').map(encodeURIComponent).join('/')+'?at='+encodeURIComponent(ref)+'#'+line;
      this.copy(url,'Ссылка на строку скопирована');
    }
    pauseForLimit(e,scope) {
      this.retryMain ||= scope==='main';
      this.retryCheck ||= !scope;
      if(this.history==='loading')this.history='paused';
      this.retryAt=Math.max(this.retryAt||0,Date.now()+e.retryAfter);
      if(this.paused)return;
      this.paused=this.refresh.disabled=true;
      this.search.close(false);
      this.actions.update();
      if(!this.files.length)this.panel.classList.add('no-files');
      this.dismiss(false);
      for(const ctrl of this.feed.pending.values())ctrl.abort();
      for(const f of this.feed.mounted)if(!this.feed.cache.has(f))this.feed.paint(f);
      const resume=action('Повторить',()=>{
        if(!this.paused || Date.now()<this.retryAt)return;
        this.paused=this.refresh.disabled=false;
        this.actions.update();
        this.actions.editor?.refresh();
        this.feedback('');
        if(this.retryMain||!this.files.length)return this.load();
        if(this.retryCheck)this.check();
        this.retryCheck=false;
        this.feed.redraw();
        if(this.history==='paused')this.getThreads(this.client,this.operation.signal);
        if(this.actions.retryDrafts)this.actions.preloadDrafts();
      },'resume');
      this.feedback('');
      const stage=({pull:'Данные PR',changes:'Список файлов',raw:'Общий дифф',diff:'Дифф',context:'Контекст',activities:'Обсуждения',review:'Черновики'})[e.op];
      const detail=stage?'HTTP 429 · '+stage+' · запрос № '+e.number:'Пауза после HTTP 429 · запрос не отправлен';
      if(this.files.length) {
        this.notice.hidden=false;
        this.notice.append(icon('warning'),el('span','','Загрузка приостановлена. '+detail),resume);
      } else {
        this.empty.hidden=false;
        const panel=el('div','rate-panel',icon('warning',20),el('div','rate-message',
          el('strong','','Bitbucket ограничил частоту запросов'),
          el('span','',detail)),resume);
        panel.setAttribute('role','status');
        this.empty.replaceChildren(panel);
      }
      const countdown=()=>{
        const ms=this.retryAt-Date.now();
        resume.disabled=ms>0;
        resume.textContent=ms>0?'Повторить через '+Math.ceil(ms/1000)+' с':this.files.length?'Продолжить':'Повторить';
        resume.setAttribute('aria-label',resume.textContent);
        resume.title=resume.textContent;
        if(ms>0)this.retryTimer=setTimeout(countdown,Math.min(ms,1000));
      };
      countdown();
    }
    handle(e,scope) {
      if(e.name==='AbortError'||this.destroyed) return true;
      BBR.trace?.('error',{stage:scope||'check',code:e.code||'other',reason:e.name});
      if(e.code==='stale') {
        this.search.close(false);
        this.stale=true;
        this.actions.update();
        this.actions.editor?.refresh();
        this.operation.abort();
        if(this.verifying){
          this.feed.reset();
          this.files=[];
          this.tree.update([],null,0);
          this.panel.classList.add('no-files');
          this.empty.hidden=false;
        }
        this.feedback(e.newCommits?'PR изменился. Есть новые коммиты. Открыта предыдущая версия.':
          this.files.length?'PR изменился. Открыта предыдущая версия.':'PR изменился во время загрузки.',()=>this.load(null),'Обновить');
        if(!this.files.length) this.empty.replaceChildren('Обновите PR, чтобы загрузить актуальные изменения.');
        for(const f of this.feed.mounted) if(!this.feed.cache.has(f)&&!f.error) this.feed.paint(f);
        return true;
      }
      if(e.code==='limit') {
        this.pauseForLimit(e,scope);
        return true;
      }
      if(fatal(e) || scope==='main') {
        this.search.close(false);
        this.panel.classList.add('no-files');
        this.feedback('');
        this.operation.abort();
        this.feed.reset();
        this.files=[]; this.threads=[]; this.published=[]; this.progress=null;
        this.actions.reset();
        this.pull=this.snapshot=null;
        this.toast.hidden=true;
        this.toast.replaceChildren();
        this.history='error';
        this.dismiss();
        this.tree.update([],null,0);
        this.caption.textContent='Все изменения PR';
        this.caption.title='';
        this.total.textContent=this.countLabel.textContent='';
        this.comments.replaceChildren(icon('comment'));
        this.counter.style.setProperty('--pct','0%');
        this.empty.hidden=false;
        this.empty.replaceChildren(icon('warning',24),el('strong','',e.code?e.message:'Не удалось загрузить PR.'),
          action('Повторить',()=>this.load()),link('Открыть в Bitbucket',this.route.web+'/overview'));
        return true;
      }
      return false;
    }
    async check(){
      const client=this.client, signal=this.operation.signal;
      const {actions,published}=this,drafts=actions.drafts;
      const busy=()=>signal.aborted||this.paused||this.stale||actions.busy||actions.editor||actions.locked||
        this.menu||published!==this.published||drafts!==actions.drafts||this.history==='loading';
      if(!this.pull||busy()||this.checking||this.refresh.disabled)return;
      this.checking=true;
      this.lastCheck=Date.now();
      try {
        const p=await client.pull();
        if(busy())return;
        if(p.source!==this.pull.source||p.target!==this.pull.target||p.state!==this.pull.state)
          return this.handle({code:'stale',newCommits:p.source!==this.pull.source});
        this.pull=p;
        if(this.commit)return;
        const changes={};
        const read=async(key,request)=>{
          try{changes[key]=await request();}
          catch(e){
            if(signal.aborted||this.handle(e,'history'))return;
            this.notify('Не удалось обновить '+(key==='history'?'обсуждения':'черновики')+'. Обновите PR.');
          }
        };
        await read('history',()=>client.activities(true,true));
        if(!busy()&&client.canWrite(p))await read('drafts',()=>client.drafts());
        if(!busy()&&(changes.history||changes.drafts))actions.sync(changes);
      } catch(e) {
        if(!signal.aborted) {
          if(['denied','missing'].includes(e.code))this.handle(e,'main');
          else if(!this.handle(e))this.feedback('Не удалось проверить актуальность PR.',()=>this.check());
        }
      } finally { this.checking=false; }
    }
    commits(){
      const client=this.client, signal=this.operation.signal;
      this.popup(this.range,'Сравнение',(menu,option)=>{
        option('Все изменения PR',()=>this.load(null),!this.commit);
        if(this.stale)return;
        const list=el('div','hint','Загрузка коммитов…');
        menu.append(list);
        const show=commits=>{
          if(this.menu!==menu||signal.aborted)return;
          list.remove();
          if(!commits.length)return menu.append(el('div','hint','Нет доступных коммитов'));
          const head=this.pull.source;
          const ids=new Set(commits.map(c=>c.id));
          const compare=(parent,id,mode,label)=>{
            this.dismiss();
            this.load({parent,id,mode,label,message:parent.slice(0,9)+' → '+id.slice(0,9)});
          };
          for(const [mode,label,base,missing] of [
            ['review','С моего ревью',this.pull.lastReviewedCommit,'Нет отметки Bitbucket'],
            ['visit','С последнего посещения',this.previousVisit?.head,'Нет предыдущего посещения']
          ]){
            const reason=!base?missing:base===head?'Нет новых коммитов':
              !ids.has(base)&&!commits.some(c=>c.parent===base)?'Коммита уже нет в PR':'';
            const b=option(label,()=>compare(base,head,mode,label),this.commit?.mode===mode,!!reason);
            b.replaceChildren(el('span','',label,el('small','commit-detail',reason||base.slice(0,9)+' → '+head.slice(0,9))),b.lastElementChild);
            b.title=reason||label;
          }
          if(commits.length>1){
            const select=(title,initial)=>{
              const s=el('select','review-choice');
              s.setAttribute('aria-label',title);
              for(const c of commits){
                const item=el('option','',c.id.slice(0,9)+' · '+c.message.split('\n')[0]);
                item.value=c.id;
                s.append(item);
              }
              s.value=initial;
              return s;
            };
            const chosen=this.commit?.mode==='range'?this.commit:null;
            const from=select('Начальный коммит',chosen?.parent||commits.findLast(c=>c.id!==head).id);
            const to=select('Конечный коммит',chosen?.id||head);
            const apply=action('Сравнить',()=>{
              if(from.value!==to.value&&ids.has(from.value)&&ids.has(to.value))
                compare(from.value,to.value,'range',from.value.slice(0,7)+' → '+to.value.slice(0,7));
            },'review-primary');
            from.onchange=to.onchange=()=>{apply.disabled=from.value===to.value;};
            from.onchange();
            const pair=el('div','commit-range',el('label','','От',from),el('label','','До',to),apply);
            pair.hidden=true;
            const toggle=action('Диапазон коммитов',()=>{
              pair.hidden=!pair.hidden;
              toggle.setAttribute('aria-expanded',String(!pair.hidden));
            },'option');
            toggle.append(icon('chevronDown'));
            toggle.setAttribute('aria-expanded','false');
            menu.append(toggle,pair);
          }
          menu.append(el('div','group','Коммиты · сравнение с первым родителем'),
            el('div','hint','Все сравнения коммитов доступны только для чтения.'));
          for(const commit of commits) {
            const item=option(commit.id.slice(0,9)+' · '+commit.message.split('\n')[0],
              ()=>this.load(commit),!this.commit?.mode&&this.commit?.id===commit.id,!commit.parent);
            item.title=commit.parent?commit.message:'Нет родительского коммита';
            item.classList.add('commit-choice');
            const date=commit.date&&new Date(commit.date).toLocaleDateString('ru-RU');
            const info=[commit.author,date].filter(Boolean).join(' · ');
            if(info)item.replaceChildren(el('span','',item.firstChild.textContent,el('small','commit-detail',info)),item.lastElementChild);
          }
        };
        if(!this.pull||this.stale){list.remove();return;}
        if(this.commitList)return show(this.commitList);
        this.commitRequest??=client.commits(this.pull);
        this.commitRequest.then(commits=>{
          if(signal.aborted)return;
          this.commitList=commits;
          show(commits);
        }).catch(e=>{
          if(signal.aborted)return;
          this.commitRequest=null;
          if(!this.handle(e,'history'))list.textContent=e.code?e.message:'Коммиты недоступны.';
        });
      },true);
    }
    async load(commit=this.commit){
      if(this.paused||this.refresh.disabled||this.destroyed||!this.actions.leave())return;
      const sameRange=rangeKey(this.commit)===rangeKey(commit);
      this.search.close(false);
      this.actions.reset();
      this.range.disabled=true;
      this.commitRequest=this.commitList=null;
      this.commit=commit;
      this.range.setAttribute('aria-pressed',String(!!commit));
      this.readOnly.hidden=!commit;
      this.range.title=commit?'Выбрать сравнение или вернуться ко всем изменениям':'Выбрать изменения';
      this.retryMain=this.retryCheck=this.moreHistory=this.restoring=false;
      this.refresh.disabled=true;
      this.panel.classList.add('no-files');
      clearTimeout(this.saveTimer);
      clearTimeout(this.toastTimer);
      this.toast.hidden=true;
      this.toast.replaceChildren();
      this.loadTime=performance.now();
      this.firstPaint=true;
      BBR.trace?.('load',{refresh:!!this.operation});
      this.interacted=false;
      this.threadCursor=null;
      const previous=sameRange?this.feed.anchor():null, before=this.pull, oldProgress=this.progress;
      const sameSession=this.client?.user;
      this.dismiss(false);
      this.operation?.abort();
      this.operation=new AbortController();
      const {signal}=this.operation;
      this.stale=false;
      this.verifying=true;
      this.caption.textContent='Загрузка PR…';
      this.completeList=false;
      this.pull=this.snapshot=null;
      this.progress=null;
      this.files=[];this.threads=[];this.published=[];
      this.historyStats=null;
      this.history='loading';
      this.filter={};
      this.discussionFilter='';
      this.feedback('');
      this.feed.reset();
      this.tree.update([],null,0);
      this.empty.hidden=false;
      this.empty.replaceChildren(el('span','spinner'),'Загрузка изменений…');
      this.refresh.classList.add('spinning');
      const client=this.client=new BBRApi.Client(this.route,signal);
      try {
        if(commit)client.selectCommit(commit);
        const pull=await client.pull(commit?before:undefined);
        signal.throwIfAborted();
        if(commit&&before&&sameSession!==client.user)throw Object.assign(new Error('Аккаунт Bitbucket изменился.'),{code:'user'});
        this.pull=pull;
        this.caption.title=[pull.title,pull.sourceBranch+' → '+pull.targetBranch].join(' · ');
        const progress=this.progress=new BBR.Progress(this.route,client.user,()=>{
          if(!signal.aborted) {
            BBR.trace?.('error',{stage:'storage',code:'other'});
            this.notify('Отметки сохраняются только до закрытия вкладки');
          }
        },rangeKey(commit));
        if(oldProgress) await oldProgress.writes;
        await progress.init();
        signal.throwIfAborted();
        if(!commit&&(this.visitScope!==progress.visit||before&&before.source!==pull.source)){
          this.visitScope=progress.visit;
          this.previousVisit=progress.previous;
          this.replyCursor=progress.previous?.latest;
        }
        if(!client.user && before && !sameSession) progress.temporary=oldProgress?.temporary||new Set();
        this.restoring=Boolean(previous || progress.records[progress.position]);
        let position, pages=0;
        const prepared=[];
        const result=await client.changes(pull,snap=>{
          signal.throwIfAborted();
          pages++;
          this.snapshot=snap;
          const batch=snap.files.slice(this.files.length).map(f=>this.feed.newFile(f));
          this.files.push(...batch);
          if(!this.files.length) return;
          this.caption.textContent='Загрузка диффа…';
          this.filterFiles();
          prepared.push(progress.attach(batch,snap).then(pos=>{
            if(signal.aborted)return;
            for(const f of batch) {
              if(f.viewed && !f.folded&&this.prefs.collapseViewed!==false)this.feed.fold(f,true);
              else this.feed.updateHeader(f);
            }
            if(pos) position=pos;
            this.filterFiles();
          }));
        },(file,block)=>{
          signal.throwIfAborted();
          this.feed.receive(file,block);
        });
        await Promise.all(prepared);
        signal.throwIfAborted();
        this.verifying=false;
        const matched=this.feed.blocks.size, missing=this.files.length-matched;
        this.actions.update();
        this.range.disabled=false;
        this.caption.textContent='Все изменения PR';
        if(commit){
          this.caption.textContent=commit.label||commit.id.slice(0,9);
          this.caption.title=commit.message;
        }else if(missing)this.caption.title+=' · Отдельная загрузка при открытии для '+missing+' из '+this.files.length+' файлов';
        this.range.setAttribute('aria-label','Выбрать изменения · '+this.caption.textContent);
        if(!commit)BBR.trace?.('patch',{files:this.files.length,matched,missing});
        this.completeList=!result.partial;
        this.snapshot=result;
        const old=!commit&&this.previousVisit?.head!==pull.source&&this.previousVisit?.versions;
        if(old){
          for(const f of this.files){
            if(!old[f.pathId])f.updated='Новый файл после посещения';
            else if(old[f.pathId]!==f.key.slice(-16))f.updated='Изменён после посещения';
          }
        }
        BBR.trace?.('list',{files:this.files.length,pages,partial:!!result.partial,persistent:progress.writable,
          ms:performance.now()-this.loadTime});
        this.measure();
        if(commit)this.history='ready';
        else this.getThreads(client,signal);
        this.comments.hidden=!!commit;
        this.assignThreads();
        this.filterFiles();
        this.feed.redraw();
        if(result.partial) this.feedback('Список изменений неполный. Получено файлов: '+this.files.length,()=>this.load());
        const a=previous && sameSession===client.user ? previous : position;
        if(a && !this.interacted) {
          const f=this.feed.files.find(file=>file.path===a.path);
          if(f){
            const same=previous===a ? previous.file.key===f.key : true;
            this.feed.go(f,same&&!f.folded?a:{keep:true});
            BBR.trace?.('restore',{index:this.files.indexOf(f)+1,exact:same});
            if(!same)this.notify('Содержимое файла обновилось');
          } else this.notify('Файл недоступен. Показано начало списка.');
        }
        if(!commit)await this.actions.preloadDrafts();
      } catch(e) {
        if(!signal.aborted){
          this.caption.textContent='Все изменения PR';
          this.handle(e,'main');
        }
      } finally {
        if(this.client===client) {
          this.range.disabled=!this.pull&&!commit;
          this.refresh.classList.remove('spinning');
          this.refresh.disabled=!!this.paused;
          this.restoring=false;
          if(!signal.aborted)this.feed.schedule();
        }
      }
    }
    async getThreads(client,signal){
      if(this.paused||signal.aborted)return;
      const start=performance.now();
      this.history='loading';
      try{
        const result=await client.activities(true);
        if(signal.aborted)return;
        this.moreHistory=!!result.more;
        this.published=result.threads;
        this.history=result.partial?'partial':'ready';
      } catch(e) {
        if(signal.aborted||this.handle(e,'history')) return;
        this.history='error';
      }
      this.assignThreads();
      BBR.trace?.('history',{...this.historyStats,ms:performance.now()-start});
      this.filterFiles();
      this.feed.redraw();
      if(this.opener===this.comments) {
        this.dismiss(false);
        this.threadMenu(this.comments);
      }
    }
    assignThreads(){
      this.threads=this.actions.threads(this.published);
      const stats=this.historyStats={threads:this.published.length,matched:0,resolved:0,
        general:0,stale:0,revision:0,noPath:0,ambiguous:0,partial:this.history!=='ready'};
      const index=new Map(), old=new Map();
      let latest=0;
      for(const f of this.files) {
        index.set(f.path,f);
        old.set(f.oldPath,old.has(f.oldPath)?null:f);
        f.threads=[];
      }
      for(const t of this.threads) {
        let mine=Infinity,otherReply=0;
        const visit=note=>{
          if(note.draft)t.hasDraft=true;
          else if(!note.deleted){
            latest=Math.max(latest,note.id);
            if(note.mine)mine=Math.min(mine,note.id);
            else if(note!==t&&note.login)otherReply=Math.max(otherReply,note.id);
          }
          for(const reply of note.replies)visit(reply);
        };
        t.hasDraft=false;
        visit(t);
        t.involved=t.hasDraft||mine!==Infinity;
        t.newReply=otherReply>mine&&otherReply>this.replyCursor;
        const a=t.anchor;
        const src=a?.fileType==='FROM'&&old.get(a.path);
        const f=a&&(index.get(a.path)||(src&&src.type!=='COPY'&&src));
        const reason=!a?'general':a.stale?'stale':
          (a.from||a.to)&&(a.from!==this.snapshot.from||a.to!==this.snapshot.to)?'revision':
          f?'matched':src===null||src?.type==='COPY'?'ambiguous':'noPath';
        t.file=reason==='matched'?f:null;
        if(!t.draft){ stats[reason]++; if(t.resolved)stats.resolved++; }
        if(t.file) f.threads.push(t);
      }
      if(!this.commit&&this.completeList&&this.pull){
        const historyLoaded=this.history==='ready'||this.history==='partial'&&this.moreHistory;
        if(historyLoaded)this.replyCursor??=latest;
        this.progress.rememberVisit(this.pull.source,this.files,historyLoaded?latest:undefined);
      }
      for(const f of this.files) {
        f.count=this.history==='ready'?f.threads.filter(t=>!t.resolved).length:null;
        this.feed.updateHeader(f);
      }
    }
    resetFilters(){
      this.filter={};this.filterFiles();
    }
    filterFiles(){
      const {hidden,comments,ext,discussion,updated}=this.filter;
      const available=this.files.filter(f=>(!hidden||!f.viewed)&&(!comments||f.count>0)&&(!ext||extension(f)===ext)&&
        (!updated||f.updated)&&(!discussion||f.threads.some(t=>t[discussion])));
      const total=this.files.length;
      if(!total&&this.paused)return;
      this.panel.classList.toggle('no-files',!total&&!this.completeList);
      const viewed=this.files.filter(f=>f.viewed).length;
      const incomplete=!this.completeList;
      const all=total+(incomplete?'+':'');
      const signature=[!!hidden,!!comments,ext||''].join('|');
      if(signature!==this.lastFilter) {
        if(this.lastFilter)BBR.trace?.('filter',{files:available.length,hidden:!!hidden,comments:!!comments,extension:!!ext});
        this.lastFilter=signature;
      }
      this.filterButton.setAttribute('aria-pressed',String(!!(hidden||comments||ext||discussion||updated)));
      this.total.textContent=available.length===total?all:available.length+' / '+all;
      this.total.title='Показано файлов / всего';
      this.countLabel.textContent=viewed+' / '+all;
      this.counter.style.setProperty('--pct',(incomplete||!total?0:100*viewed/total)+'%');
      this.countLabel.parentElement.title='Просмотрено '+viewed+' из '+all+(this.progress?.writable?' · в этом браузере':' · только на странице');
      const status=({loading:'…',paused:'…',partial:'≥'+this.threads.length,error:'!'})[this.history];
      this.comments.replaceChildren(icon('comment'),String(status??this.threads.length));
      const replies=this.threads.filter(t=>t.newReply).length;
      this.comments.classList.toggle('has-replies',!!replies);
      this.comments.title=this.history==='error'?'Обсуждения недоступны':'Обсуждения ('+this.threads.length+')'+
        (replies?' · Новые ответы в обсуждениях ('+replies+')':'');
      this.feed.show(available);
      this.tree.update(available,this.feed.active?.path,total);
      this.empty.hidden=!!available.length;
      this.empty.replaceChildren();
      if(!available.length){
        if(!total) this.empty.append(incomplete?'Пока нет доступных файлов':'В этом PR нет изменений');
        else this.empty.append(el('strong','',!incomplete&&viewed===total?'Все файлы просмотрены':'Нет файлов по выбранным фильтрам'),
          action('Показать все файлы',()=>this.resetFilters()));
      }
    }
    go(file,opts={}){
      this.interacted=true;
      this.dismiss(false);
      if(!this.feed.files.includes(file)) this.resetFilters();
      BBR.trace?.('move',{index:this.files.indexOf(file)+1,cached:this.feed.cache.has(file)});
      this.feed.go(file,opts);
      this.viewport.focus({preventScroll:true});
    }
    move(by) {
      const f=this.feed.files[this.feed.files.indexOf(this.feed.active)+by];
      if(f) this.go(f);
    }
    setViewed(f,value,undo=false) {
      if(this.verifying||!f?.key || value&&!f.complete) return;
      const visible=this.feed.files;
      const next=visible[visible.indexOf(f)+1];
      BBR.trace?.('view',{index:this.files.indexOf(f)+1,checked:value});
      this.progress.set(f,value);
      if(!value||this.prefs.collapseViewed!==false)this.feed.fold(f,value);
      this.filterFiles();
      if(value&&next&&(this.prefs.collapseViewed!==false||this.filter.hidden))this.go(next,{keep:true});
      else if(!value) this.go(f);
      if(value&&!undo) this.notify(this.progress.writable?'Файл просмотрен':'Просмотрено до закрытия Changes',()=>{
        if(this.files.includes(f))this.setViewed(f,false,true);
      });
    }
    dismiss(focus=true){
      if(!this.menu) return;
      this.menuAbort.abort();
      this.menu.remove();
      this.menu=null;
      this.opener?.setAttribute('aria-expanded','false');
      if(focus) this.opener?.focus({preventScroll:true});
      this.opener=null;
    }
    popup(opener,title,build,wide=false){
      const same=this.opener===opener && this.menu;
      this.dismiss(false);
      if(same)return;
      this.menuAbort=new AbortController();
      this.opener=opener;
      opener.setAttribute('aria-expanded','true');
      const close=button('Закрыть','close',()=>this.dismiss(),'tool small');
      const menu=this.menu=el('section','popup'+(wide?' wide':''),
        el('div','pop-title',el('strong','',title),close));
      menu.setAttribute('aria-label',title);
      menu.setAttribute('role','dialog');
      const option=(text,fn,checked,disabled=false)=>{
        const item=action(text,()=>{this.dismiss();fn();},'option');
        if(checked!==undefined) {
          item.setAttribute('aria-pressed',String(checked));
          item.append(checked?icon('check'):el('span','unchecked'));
        }
        item.disabled=disabled;
        menu.append(item);
        return item;
      };
      build(menu,option);
      this.panel.append(menu);
      const rect=opener.getBoundingClientRect(),box=this.panel.getBoundingClientRect();
      const left=(opener===this.range?rect.left:rect.right-menu.offsetWidth)-box.left;
      menu.style.left=Math.max(6,Math.min(left,box.width-menu.offsetWidth-6))+'px';
      const top=Math.max(6,Math.min(rect.bottom-box.top+4,box.height-menu.offsetHeight-6));
      menu.style.top=top+'px';
      menu.style.maxHeight='calc(100% - '+(top+6)+'px)';
      close.focus({preventScroll:true});
    }
    fileMenu(opener,f){
      this.popup(opener,'Действия с файлом',(menu,option)=>{
        if(this.actions.available() && f.type!=='SUBMODULE' && !f.truncated)
          option('Комментировать файл',()=>this.actions.compose(f,null,null,null));
        option('Скопировать путь',()=>this.copy(f.path));
        option('Свернуть остальные',()=>this.feed.all(true,f));
        option('Раскрыть все',()=>this.feed.all(false));
        menu.append(link('Открыть в Bitbucket',this.route.web+'/diff#'+f.path.split('/').map(encodeURIComponent).join('/')));
      });
    }
    filters(){
      this.popup(this.filterButton,'Фильтры',(menu,option)=>{
        const toggle=key=>{this.filter[key]=!this.filter[key];this.filterFiles();};
        option('Скрыть просмотренные',()=>toggle('hidden'),!!this.filter.hidden);
        if(!this.commit){
          const updated=this.files.filter(f=>f.updated).length;
          if(updated)option('Новые и изменённые · '+updated,()=>toggle('updated'),!!this.filter.updated);
          option('С открытыми обсуждениями',()=>toggle('comments'),!!this.filter.comments,this.history!=='ready');
          for(const [key,label] of threadFilters)option(label,()=>{
            this.filter.discussion=this.filter.discussion===key?'':key;
            this.filterFiles();
          },this.filter.discussion===key,!this.client.user);
        }
        menu.append(el('div','group','Расширение файла'));
        const ext=[...new Set(this.files.map(extension))].sort();
        for(const x of ext) option(x,()=>{
          this.filter.ext=this.filter.ext===x?'':x;
          this.filterFiles();
        },this.filter.ext===x);
        option('Сбросить фильтры',()=>this.resetFilters());
      });
    }
    settings(){
      const p=this.prefs;
      this.popup(this.options,'Настройки просмотра',(menu,option)=>{
        option('Переносить строки',()=>this.change({wrap:!p.wrap}),p.wrap);
        option('Подсветка синтаксиса',()=>this.change({syntax:p.syntax===false}),p.syntax!==false);
        option('Игнорировать пробелы',()=>this.change({ignoreWhitespace:!p.ignoreWhitespace}),!!p.ignoreWhitespace);
        option('Сворачивать просмотренные',()=>this.change({collapseViewed:p.collapseViewed===false}),p.collapseViewed!==false);
        if(!this.commit)option('Скрыть обсуждения',()=>this.change({hideComments:!p.hideComments}),p.hideComments);
        option('Горячие клавиши',()=>this.change({shortcuts:!p.shortcuts}),p.shortcuts);
        menu.append(el('div','group','Тема'));
        for(const [key,label] of [['auto','Как в Bitbucket'],['light','Светлая'],['dark','Тёмная']])
          option(label,()=>this.change({theme:key}),p.theme===key);
        menu.append(el('div','group','Файлы'));
        option('Свернуть все',()=>this.feed.all(true));
        option('Раскрыть все',()=>this.feed.all(false));
        menu.append(el('div','hint','J / K · файлы    N / P · треды    V · Viewed'),
          el('div','hint','Shift + F · дерево    Shift + D · вид диффа'),
          el('div','hint','Ctrl / ⌘ + F · поиск по диффу. '+(this.progress?.writable?'Viewed сохраняется локально.':'Viewed действует только на странице.')));
      });
    }
    threadMenu(opener,file,selected) {
      const all=file?.threads||this.threads;
      if(selected)this.discussionFilter='';
      this.popup(opener,'Обсуждения'+(file?' файла':''),(menu,option)=>{
        const tabs=el('div','thread-tabs');
        for(const [key,label] of [['','Все'],...threadFilters]){
          const count=key?all.filter(t=>t[key]).length:all.length;
          const tab=action(label,()=>{
            this.discussionFilter=key;
            this.dismiss(false);
            this.threadMenu(opener,file);
          },'thread-tab');
          tab.append(el('span','',String(count)));
          tab.setAttribute('aria-pressed',String(this.discussionFilter===key));
          tab.disabled=!!key&&!this.client.user;
          tabs.append(tab);
        }
        menu.append(tabs);
        const items=this.discussionFilter?all.filter(t=>t[this.discussionFilter]):all;
        if(this.history==='paused')menu.append(el('div','hint','Загрузка обсуждений приостановлена'));
        if(this.history==='loading') menu.append(el('div','hint','Загрузка обсуждений…'));
        if(this.history==='partial'||this.history==='error') {
          menu.append(el('div','hint',this.history==='error'?'Не удалось загрузить обсуждения':this.moreHistory?'Показаны последние события':'Часть обсуждений недоступна'));
          if(!this.paused)option(this.moreHistory?'Загрузить ещё':'Загрузить снова',()=>this.getThreads(this.client,this.operation.signal));
        }
        if(!items.length&&this.history==='ready') menu.append(el('div','hint','Нет обсуждений'));
        const comment=text=>BBRDiff.body(text,{route:this.route,repoId:this.pull?.repoId,
          signal:this.menuAbort.signal,onAttachment:(id,signal)=>this.attachment(id,signal)});
        for(const t of items) {
          const f=t.file;
          const unmapped=!f||f.error||this.feed.cache.has(f)&&!f.matches?.some(m=>m.id===t.id);
          const title=t.anchor?.path?(t.anchor.path+(t.anchor.line?':'+t.anchor.line:'')):'Весь PR';
          const summary=el('div','thread-entry',el('div','group',t.draft?'Черновик':t.resolved?'Решено':!t.anchor?'Общий комментарий':unmapped?'Вне текущего диффа':'Открыто'),
            el('strong','',t.author),comment(t.text));
          if(t.newReply)summary.firstElementChild.append(el('span','new-reply','Новый ответ'));
          if(!t.draft&&!t.deleted)summary.firstElementChild.append(button('Скопировать ссылку на обсуждение','copy',
            e=>{if(e.isTrusted!==false)this.copyThread(t.id);},'tool small'));
          if(selected===t.id)summary.classList.add('current');
          if(unmapped||t.hasDraft||t.newReply){
            const showReplies=parent=>{
              for(const reply of parent.replies||[]) {
                summary.append(el('strong','',reply.author),comment(reply.text));
                if(reply.draft){
                  summary.append(el('span','review-context','Черновик'));
                  if(reply.editable&&this.actions.available())summary.append(action('Изменить черновик',()=>this.actions.act('edit',reply,null,f)));
                  if(reply.deletable&&this.actions.available())summary.append(action('Удалить черновик',()=>this.actions.act('delete',reply)));
                }
                showReplies(reply);
              }
            }
            showReplies(t);
          }
          if(unmapped){
            summary.append(el('span','hint',title),link('В Bitbucket',this.route.web+'/overview'));
          }else{
            const go=action(title,()=>this.go(f,{thread:t}));
            go.title=title;
            summary.append(go);
          }
          if(this.actions.available()&&!t.deleted){
            const controls=el('div','review-buttons');
            const add=(name,op)=>controls.append(action(name,()=>this.actions.act(op,t,null,f)));
            if(t.draft){
              if(t.editable)add('Изменить черновик','edit');
              if(t.deletable)add('Удалить черновик','delete');
            }
            else {
              if(!t.resolved)add('Ответить','reply');
              if(t.transitionable)add(t.resolved?'Открыть снова':'Решить',t.resolved?'reopen':'resolve');
            }
            if(controls.children.length)summary.append(controls);
          }
          menu.append(summary);
        }
      },true);
      if(selected) this.menu?.querySelector('.current')?.scrollIntoView({block:'nearest'});
    }
    async attachment(id,signal){
      try{return await this.client.attachment(id,signal);}
      catch(e){
        if(!signal.aborted && !this.destroyed)this.handle(e,'attachment');
        throw e;
      }
    }
    threadStep(by) {
      const filter=this.filter.discussion||this.discussionFilter;
      const threads=this.feed.files.flatMap(f=>f.threads.filter(t=>filter?t[filter]:!t.resolved)).sort((a,b)=>
        a.file===b.file?(a.anchor?.line||0)-(b.anchor?.line||0):0);
      if(!threads.length)return this.notify('Нет открытых обсуждений в этих файлах');
      let index=threads.findIndex(t=>t.id===this.threadCursor);
      if(index<0) index=by>0?-1:0;
      const thread=threads[(index+by+threads.length)%threads.length];
      this.threadCursor=thread.id;
      this.go(thread.file,{thread});
    }
    key(e){
      if(e.defaultPrevented||e.altKey||e.isComposing)return;
      const key=e.key.toLowerCase();
      if(e.metaKey||e.ctrlKey){
        if(!this.prefs.shortcuts||key!=='f'||e.shiftKey||this.menu||this.verifying||
          e.target.matches('input,textarea,select')||e.target.isContentEditable)return;
        this.search.open();
      }else if(key==='escape'){
        if(this.menu)this.dismiss();
        else if(!this.search.bar.hidden)this.search.close();
        else if(this.actions.editor)this.actions.leave();
        else if(this.narrow&&this.openTree)this.toggleTree(false);
        else if(e.target.matches('input,textarea,select'))this.viewport.focus();
        else this.close();
      }else if(!this.prefs.shortcuts||this.menu||e.target.matches('input,textarea,select')||e.target.isContentEditable)return;
      else if(e.shiftKey && key==='d') this.change({mode:this.split?'inline':'split'});
      else if(e.shiftKey && key==='f') this.toggleTree(!this.openTree);
      else if(e.shiftKey)return;
      else if(key==='j'||key===']')this.move(1);
      else if(key==='k'||key==='[')this.move(-1);
      else if(key==='v')this.setViewed(this.feed.active,!this.feed.active?.viewed);
      else if(key==='n'||key==='p')this.threadStep(key==='n'?1:-1);
      else return;
      e.stopPropagation();
      e.preventDefault();
    }
  }
  BBR.Review=Review;
})();
