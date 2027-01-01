(() => {
  'use strict';
  const {el,button,link}=BBR;
  const labels={APPROVED:'Одобрить',NEEDS_WORK:'Запросить правки'};
  const failures=(code,message)=>Object.assign(new Error(message),{code});
  function command(label,fn,cls='action'){
    const b=button(label,null,e=>{
      // Never let a dispatched page event submit a review.
      if(e.isTrusted!==false && b.isConnected && !b.disabled)fn();
    },cls);
    b.textContent=label;
    return b;
  }
  const locationOf=a=>a?.path?(a.path+(a.line?' · '+(a.fileType==='FROM'?'слева ':'справа ')+a.line:'')):'Весь PR';
  const draftTitle=(d,anchor=d.anchor)=>[
    d.severity==='BLOCKER'?'Задача':'',
    d.parentId?'Ответ · '+(d.replyTo||'#'+d.parentId):'',
    locationOf(anchor)
  ].filter(Boolean).join(' · ');

  class ReviewActions {
    constructor(app){
      this.app=app;
      this.control=command('Ревью',()=>this.open(),'review-control');
      this.reset();
    }
    reset(){
      this.editor?.remove();
      this.editor=null;
      this.drafts=[];
      this.draftsAvailable=null;
      this.retryDrafts=false;
      this.busy=false;
      this.locked=false;
      this.control.disabled=true;
      this.control.textContent='Ревью';
      this.control.hidden=false;
    }
    available(){
      const a=this.app;
      return !!a.pull && !a.commit && !this.locked && !a.stale && !a.paused && !a.verifying &&
        !a.destroyed && !a.operation.signal.aborted && a.client.canWrite(a.pull);
    }
    update(){
      const a=this.app;
      this.control.disabled=!!(this.busy||!a.pull||a.stale||a.paused||a.verifying||this.locked);
      this.control.hidden=!!a.commit;
      this.control.textContent=this.busy?'Проверка…':this.drafts.length?'Ревью · '+this.drafts.length:'Ревью';
      this.control.title=this.busy?'Дождитесь ответа Bitbucket':'Мои черновики и решение по PR';
    }
    // Project private drafts onto a copy of the public tree. Never turn a draft into a public reply.
    threads(published){
      if(!this.drafts.length)return published;
      const parents=new Map();
      const clone=t=>{
        const copy={...t,replies:t.replies.map(clone)};
        parents.set(t.id,copy);
        return copy;
      };
      const roots=published.map(clone);
      for(const d of this.drafts){
        if(parents.has(d.id))continue;
        const note={...d,draft:true,mine:true,login:d.author,replies:[],resolved:false};
        // The parent may be on an older /activities page. Keep the draft visible until it loads.
        const parent=parents.get(d.parentId);
        if(parent)parent.replies.push(note);
        else roots.push(note);
        parents.set(note.id,note);
      }
      return roots;
    }
    sync(result={}){
      const a=this.app;
      if(result.drafts){
        this.drafts=result.drafts;
        this.draftsAvailable=true;
      }
      if(result.history){
        a.published=result.history.threads;
        a.history=result.history.partial?'partial':'ready';
        a.moreHistory=!!result.history.more;
      }
      a.assignThreads();
      a.filterFiles();
      a.feed.redraw();
      this.update();
    }
    // Keep an unfinished message if the virtualized diff is removed or redrawn.
    dock(file){
      if(!this.editor||!file.body?.contains(this.editor))return;
      const active=this.app.root.activeElement;
      this.app.panel.append(this.editor);
      if(active&&this.editor.contains(active))active.focus({preventScroll:true});
    }
    leave(){
      if(this.busy){this.app.notify('Дождитесь ответа Bitbucket'); return false;}
      const input=this.editor?.querySelector('textarea');
      if(input&&input.value!==input.defaultValue&&input.value.trim()&&!confirm('Закрыть без сохранения введённого текста?'))return false;
      this.editor?.remove();
      this.editor=null;
      return true;
    }
    error(e){
      const a=this.app;
      if(e.name==='AbortError'||a.destroyed)return;
      if(['user','auth','stale','limit'].includes(e.code)){
        a.handle(e,'review');
        return;
      }
      const code=e.code||'other';
      BBR.trace?.('error',{stage:'review',code});
      if(code==='uncertain'||code==='conflict'){
        this.locked=true;
        a.feed.redraw();
      }
      a.feedback(e.code?e.message:'Не удалось проверить результат. Сверьте изменения в Bitbucket.',
        this.locked?()=>a.load():()=>a.feedback(''),this.locked?'Обновить PR':'Закрыть');
      a.notice.dataset.review='error';
    }
    async run(op,fn,success,status){
      const a=this.app, client=a.client, signal=a.operation.signal;
      if(this.busy||!this.available())return;
      this.busy=true;
      a.dismiss(false);
      this.update();
      const editor=this.editor;
      if(editor){
        editor.querySelector('textarea').readOnly=true;
        editor.refresh();
      }
      try {
        const result=await fn(client);
        signal.throwIfAborted();
        if(status)a.pull.status=status;
        if(op==='publish'||op==='decision')a.pull.lastReviewedCommit=a.pull.source;
        BBR.trace?.('review',{op,count:result?.drafts?.length});
        if(editor){editor.remove();this.editor=null;}
        if(op==='resolve'&&!result?.history){
          try { this.sync({history:await client.activities()}); }
          catch(e){
            if(!signal.aborted){
              this.locked=true;
              this.error(e);
              a.notify('Статус изменён. Обновите PR для сверки обсуждений.');
            }
            return;
          }
        }else this.sync(result);
        if(!signal.aborted){
          if(a.notice.dataset.review==='error')a.feedback('');
          a.notify(success);
        }
      }catch(e){
        if(!signal.aborted)this.error(e);
      }finally{
        if(client===a.client){
          this.busy=false;
          if(editor){
            editor.querySelector('textarea').readOnly=false;
            editor.refresh();
          }
          this.update();
        }
      }
    }
    async preloadDrafts(){
      const a=this.app, client=a.client, signal=a.operation.signal;
      this.retryDrafts=false;
      if(!client.canWrite(a.pull))return;
      try{
        const drafts=await client.drafts();
        // A later menu read or an explicit action takes precedence over this initial read.
        if(signal.aborted||this.draftsAvailable!==null||this.busy||this.locked)return;
        if(drafts.length)this.sync({drafts});
      }catch(e){
        if(signal.aborted)return;
        this.retryDrafts=e.code==='limit';
        if(a.handle(e,'review'))return;
        a.notify('Не удалось загрузить черновики. Откройте «Ревью», чтобы повторить.');
      }
    }
    open(){
      const a=this.app;
      if(a.opener===this.control){a.dismiss();return;}
      if(!this.leave())return;
      a.popup(this.control,'Ревью · #'+a.pull.id,(menu)=>{
        if(a.pull.state!=='OPEN')return menu.append(el('div','hint','PR закрыт. Доступен только просмотр.'));
        this.loadMenu(menu);
      },true);
    }
    async loadMenu(menu){
      const a=this.app, client=a.client, signal=a.operation.signal;
      const body=el('div','review-sheet',el('div','hint','Загрузка черновиков…'));
      menu.append(body);
      const current=()=>!signal.aborted&&a.menu===menu;
      try {
        if(!client.user)await client.identify();
        if(!current())return;
        if(!client.canWrite(a.pull))throw failures('access','Не удалось подтвердить возможность записи для этого PR.');
        const drafts=await client.drafts();
        if(!current())return;
        this.sync({drafts});
        body.replaceChildren();
        this.sheet(body,drafts);
      }catch(e){
        if(!current())return;
        if(['auth','user','stale','limit'].includes(e.code))return this.error(e);
        this.draftsAvailable=false;
        BBR.trace?.('error',{stage:'review',code:e.code||'other'});
        body.replaceChildren(el('div','hint',e.code?e.message:'Не удалось проверить черновики.'),
          link('Открыть в Bitbucket',a.route.web+'/overview'));
        if(this.available()){
          // /participants and direct comments can still be available if /review is denied.
          this.drafts=[];
          this.sync();
          this.sheet(body,[]);
        }
      }
    }
    preview(body,drafts,readonly=false){
      const a=this.app, roots=new Map();
      const index=(note,root)=>{
        roots.set(note.id,root);
        for(const reply of note.replies)index(reply,root);
      };
      for(const root of a.threads)index(root,root);
      const cards=drafts.map(d=>{
        const root=roots.get(d.id)||roots.get(d.parentId);
        const place=draftTitle(d,d.anchor||root?.anchor);
        const location=!readonly&&root?.file?command(place,()=>a.go(root.file,{thread:root})):el('span','review-context',place);
        const card=el('div','review-draft',location,el('div','review-text',d.text));
        if(!readonly&&(d.editable||d.deletable)){
          const buttons=el('div','review-buttons');
          if(d.editable)buttons.append(command('Изменить',()=>this.act('edit',d)));
          if(d.deletable)buttons.append(command('Удалить',()=>this.act('delete',d),'action review-delete'));
          card.append(buttons);
        }
        return card;
      });
      if(cards.length>1){
        const position=el('span','review-context','1 / '+cards.length);
        position.setAttribute('aria-live','polite');
        let current=0;
        cards[current].classList.add('current');
        const move=step=>{
          cards[current].classList.remove('current');
          current=(current+step+cards.length)%cards.length;
          cards[current].classList.add('current');
          position.textContent=(current+1)+' / '+cards.length;
          cards[current].scrollIntoView?.({block:'nearest'});
        };
        body.append(el('div','review-buttons review-nav',command('Предыдущий',()=>move(-1)),position,command('Следующий',()=>move(1))));
      }
      body.append(...cards);
    }
    sheet(body,drafts){
      const a=this.app;
      const context=el('div','review-context',a.client.user+' · '+a.route.repo+' · '+a.pull.source.slice(0,9));
      const decisionLabel=({APPROVED:'Одобрено',NEEDS_WORK:'Запрошены правки'})[a.pull.status];
      if(decisionLabel)context.append(' · '+decisionLabel);
      body.append(context,command('Комментарий к PR',()=>this.compose(null,null,null,null)));
      if(drafts.length){
        body.append(el('strong','review-subtitle','Черновики · '+drafts.length));
        this.preview(body,drafts);
        body.append(el('div','review-context','Bitbucket опубликует все ваши черновики в этом PR, включая созданные в других окнах и IDE. До отправки не меняйте их.'));
      }else body.append(el('div','review-context',this.draftsAvailable===false?
        'Список черновиков недоступен. Комментарий можно только опубликовать сразу.':'Сохранённых черновиков нет.'));
      const decision=a.client.canDecide(a.pull);
      if(!decision&&!drafts.length)return;
      const select=el('select','review-choice');
      select.setAttribute('aria-label','Решение по PR');
      for(const [key,text] of Object.entries({'':drafts.length?'Только комментарии':'Выбрать решение',...labels})){
        const item=el('option','',text);
        item.value=key;
        select.append(item);
      }
      if(decision)body.append(select);
      const send=command(drafts.length?'Опубликовать всё ('+drafts.length+')':'Отправить решение',()=>{
        const status=decision?select.value:'';
        if(!drafts.length&&!Object.hasOwn(labels,status))return;
        const summary=[drafts.length?'Опубликовать все черновики ('+drafts.length+')':'',labels[status]].filter(Boolean).join(' · ');
        this.confirm(summary,'Отправить',()=>this.run(drafts.length?'publish':'decision',
          c=>drafts.length?c.publish(a.pull,drafts,status):c.decision(a.pull,status),
          drafts.length?'Ревью опубликовано':'Решение отправлено',status),drafts);
      },'review-primary');
      select.onchange=()=>{send.disabled=!drafts.length&&!select.value;};
      select.onchange();
      body.append(send);
    }
    confirm(text,label,fn,drafts){
      const a=this.app;
      a.dismiss(false);
      a.popup(this.control,'Подтвердите действие',menu=>{
        const cancel=command('Отмена',()=>a.dismiss());
        const confirm=command(label,fn,'review-primary');
        const sheet=el('div','review-sheet',el('span','review-context',a.client.user+' · '+a.route.repo+' · #'+a.pull.id),
          el('div','review-text',text));
        if(drafts?.length)this.preview(sheet,drafts,true);
        sheet.append(el('div','review-buttons',cancel,confirm));
        menu.append(sheet);
      },true);
    }
    act(op,item,trigger,file){
      if(!this.available()||this.busy)return;
      const a=this.app;
      if(op==='comment')return this.compose(file,item,null,trigger);
      if(op==='reply')return this.compose(file,null,item,trigger);
      if(op==='edit'){
        const draft=this.drafts.find(d=>d.id===item.id&&d.version===item.version&&d.text===item.text);
        if(draft?.editable)return this.compose(file,null,null,trigger,draft);
        return;
      }
      if(!this.leave())return;
      if(op==='delete'){
        const draft=this.drafts.find(d=>d.id===item.id);
        if(draft?.deletable)this.confirm('Удалить черновик?\n'+draft.text,'Удалить',()=>this.run('deleteDraft',
          c=>c.deleteDraft(a.pull,draft),'Черновик удалён'));
      }else if((op==='resolve'||op==='reopen')&&item.transitionable){
        const resolving=op==='resolve', label=resolving?'Решить':'Открыть снова';
        this.confirm(label+' обсуждение?\n'+item.text,label,()=>this.run('resolve',
          c=>c.resolve(a.pull,item,resolving),resolving?'Обсуждение решено':'Обсуждение открыто'));
      }
    }
    compose(file,line,parent,trigger,editing){
      const a=this.app;
      if(!this.available()||!this.leave())return;
      const publicOnly=!editing&&this.draftsAvailable===false;
      const anchor=file&&!parent&&!editing?{from:a.snapshot.from,to:a.snapshot.to,path:file.path,
        ...(file.oldPath!==file.path?{srcPath:file.oldPath}:{}),
        line:line?.line??null,fileType:line?(line.side==='old'?'FROM':'TO'):'',lineType:line?.lineType||''}:null;
      const title=editing?'Черновик · '+draftTitle(editing):parent?'Ответ · '+parent.author+' · '+locationOf(parent.anchor):locationOf(anchor);
      const input=el('textarea','review-input');
      input.value=input.defaultValue=editing?.text||'';
      input.placeholder=parent?'Напишите ответ…':'Оставьте комментарий…';
      input.setAttribute('aria-label',title);
      input.rows=editing?Math.min(8,Math.max(3,editing.text.split('\n').length)):2;
      const send=draft=>{
        const text=editing?input.value:input.value.trim();
        if(!text.trim()||this.editor!==editor)return;
        if(editing)return this.run('editDraft',c=>c.editDraft(a.pull,editing,text),'Черновик обновлён');
        this.run('comment',async c=>{
          if(draft&&!this.draftsAvailable){
            // Do not create a pending reply if we cannot read back the current user's review.
            try { await c.drafts(); this.draftsAvailable=true; }
            catch(e){
              if(['denied','missing','data'].includes(e.code)){
                this.draftsAvailable=false;
                throw failures(e.code,'Черновики недоступны. Текст сохранён в поле ввода. Можно опубликовать его сразу.');
              }
              throw e;
            }
          }
          // PyCharm uses the server's line anchors. Pay for that check only on an explicit line submission.
          if(line){
            const diff=await c.diff(a.snapshot,file,a.operation.signal,file.context,true);
            if(!BBRApi.matchThread({anchor},a.snapshot,file,diff))
              throw failures('data','Bitbucket не подтвердил строку. Выберите строку в актуальном диффе или оставьте комментарий к файлу.');
          }
          return c.comment(a.pull,{text,draft,anchor,parent});
        },draft?'Черновик сохранён в Bitbucket':parent?'Ответ отправлен':'Комментарий опубликован');
      };
      const draft=command(editing?'Сохранить черновик':'В черновики',()=>send(true),'review-primary');
      const now=command('Опубликовать сразу',()=>send(false),publicOnly?'review-primary':'action');
      const cancel=command('Отмена',()=>{
        if(this.leave())trigger?.focus({preventScroll:true});
      });
      const buttons=el('div','review-buttons',cancel);
      if(!editing)buttons.append(now);
      if(!publicOnly)buttons.append(draft);
      const editor=this.editor=el('div','bb-editor',el('div','review-context',title+' · '+a.client.user),input,buttons);
      editor.refresh=()=>{
        now.disabled=!input.value.trim()||this.busy||!this.available();
        draft.disabled=now.disabled||this.draftsAvailable===false||input.value===input.defaultValue;
        cancel.disabled=this.busy;
      };
      editor.refresh();
      input.oninput=editor.refresh;
      draft.title='Сохранить в Bitbucket · ⌘/Ctrl + Enter';
      input.onkeydown=e=>{
        if(e.isTrusted===false||e.isComposing)return;
        if(e.key==='Enter'&&(e.metaKey||e.ctrlKey)&&!publicOnly){
          e.preventDefault();e.stopPropagation();
          if(!draft.disabled)send(true);
        }
      };
      const row=trigger?.closest('.bb-discussion,.bb-row,.bb-hunk,.bb-meta');
      a.dismiss(false);
      if(row?.isConnected)row.parentNode.insertBefore(editor,row.nextElementSibling);
      else a.panel.append(editor);
      input.focus({preventScroll:true});
      editor.scrollIntoView?.({block:'nearest'});
    }
  }
  BBR.ReviewActions=ReviewActions;
})();
