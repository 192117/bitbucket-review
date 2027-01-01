(() => {
  'use strict';
  const {el,button}=BBR;
  const limit=500;

  // The DOM contains only a few screens. Search verified patches in file order instead.
  class DiffSearch {
    constructor(app){
      this.app=app;
      this.toggle=button('Поиск по диффу (Ctrl / ⌘ + F)','search',()=>this.bar.hidden?this.open():this.close());
      const input=this.input=el('input','search-query');
      input.type='search';
      input.autocomplete='off';
      input.spellcheck=false;
      input.maxLength=256;
      input.placeholder='Найти в диффе';
      input.setAttribute('aria-label','Найти в диффе');
      input.oninput=()=>this.reset();
      input.onkeydown=e=>{
        if(e.key!=='Enter'||e.isComposing)return;
        e.preventDefault();
        this.run(e.shiftKey?-1:1);
      };
      this.status=el('span','search-status');
      this.status.setAttribute('role','status');
      this.previous=button('Предыдущая строка (Shift + Enter)','up',()=>this.run(-1));
      this.next=button('Следующая строка (Enter)','chevronDown',()=>this.run(1));
      this.submit=button('Найти во всех файлах',null,()=>this.run(1),'action');
      this.submit.textContent='Найти';
      this.bar=el('div','diff-search',input,this.submit,this.status,this.previous,this.next,
        button('Закрыть поиск (Esc)','close',()=>this.close()));
      this.bar.hidden=true;
    }
    open(){
      this.app.dismiss(false);
      if(this.bar.hidden)this.reset();
      this.bar.hidden=false;
      this.toggle.setAttribute('aria-pressed','true');
      this.input.select();
    }
    close(focus=true){
      if(this.bar.hidden)return;
      this.reset();
      this.input.value='';
      this.bar.hidden=true;
      this.toggle.setAttribute('aria-pressed','false');
      if(focus)this.toggle.focus();
    }
    reset(){
      this.request?.abort();
      this.request=null;
      this.matches=[];
      this.partial=false;
      this.status.textContent='Все файлы · Enter';
      this.previous.disabled=this.next.disabled=true;
      this.submit.disabled=false;
      this.app.feed.clearSearch();
    }
    async run(by){
      const query=this.input.value;
      const app=this.app;
      if(!query||this.request||app.verifying||app.paused||app.operation.signal.aborted)return;
      if(!this.matches.length){
        const {signal}=this.request=new AbortController();
        this.submit.disabled=true;
        this.partial=!app.completeList;
        this.index=by>0?-1:0;
        for(const [i,file] of app.files.entries()){
          this.status.textContent='Поиск · '+(i+1)+' / '+app.files.length;
          try{
            const result=await app.feed.searchFile(file,query,signal,limit-this.matches.length);
            if(signal.aborted)return;
            this.partial||=result.partial;
            for(const match of result.matches)this.matches.push({file,...match});
            if(this.matches.length>=limit){
              this.partial||=i+1<app.files.length;
              break;
            }
          }catch(e){
            if(signal.aborted||e.name!=='AbortError'&&app.handle(e,'search'))return;
            this.partial=true;
          }
          if(i%30===29)await new Promise(resolve=>setTimeout(resolve,0));
          if(signal.aborted)return;
        }
        this.request=null;
        this.submit.disabled=false;
      }
      const count=this.matches.length;
      this.previous.disabled=this.next.disabled=count<2;
      if(count){
        this.index=(this.index+by+count)%count;
        const {file,side,line}=this.matches[this.index];
        app.go(file,{side,line,search:query});
      }
      this.status.textContent=(count?this.index+1+' / '+count:'Не найдено')+
        (this.partial?(count===limit?' · лимит строк':' · поиск неполный'):'');
      this.input.focus({preventScroll:true});
    }
  }
  BBR.DiffSearch=DiffSearch;
})();
