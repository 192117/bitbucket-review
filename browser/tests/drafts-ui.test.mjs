import test from 'node:test';
import assert from 'node:assert/strict';
import {setImmediate as tick} from 'node:timers/promises';
import {fire, installDOM} from './dom.mjs';

installDOM();
globalThis.BBR={};
await import('../src/ui.js');
await import('../src/actions.js');

const draft={id:5,text:'  line one  \nline two',version:7,author:'reviewer',editable:true,deletable:true};
const button=(node,label)=>node.querySelector('[aria-label="'+label+'"]');
function session(t,drafts=[draft]){
  const {el}=BBR;
  const panel=el('div'), file={path:'feature.js'};
  document.body.append(panel);
  t.after(()=>panel.remove());
  const app={
    panel,pull:{id:42,source:'head'},route:{repo:'demo'},operation:new AbortController(),
    client:{user:'reviewer',canWrite:()=>true,canDecide:()=>false},
    notice:el('div'),feedback(message){this.notice.textContent=message;},notify(){},
    feed:{redraw(){}},filterFiles(){},
    assignThreads(){
      this.threads=actions.threads([{id:1,file,anchor:{path:file.path},replies:[{id:2,replies:[]}]}]);
    },
    dismiss(){this.menu?.remove();},
    popup(opener,title,build){this.menu=el('div');build(this.menu);panel.append(this.menu);}
  };
  const actions=new BBR.ReviewActions(app);
  actions.sync({drafts});
  app.popup(null,null,body=>actions.sheet(body,drafts));
  return {app,actions,panel,file};
}

test('review previews every draft including nested replies, navigates them and confirms before publication',t=>{
  const reply={...draft,id:6,parentId:2,text:'answer',replyTo:'Developer',severity:'BLOCKER',editable:false};
  const {app,file}=session(t,[draft,reply]);
  const cards=app.menu.querySelectorAll('.review-draft');
  assert.equal(cards.length,2);
  assert.match(cards[1].textContent,/Задача · Ответ · Developer · feature.js/);
  assert.equal(button(cards[1],'Изменить'),null);
  button(app.menu,'Следующий').click();
  assert.ok(cards[1].classList.contains('current'));
  button(app.menu,'Предыдущий').click();
  assert.ok(cards[0].classList.contains('current'));
  app.go=(target,options)=>{assert.equal(target,file);assert.equal(options.thread.id,1);app.jumped=true;};
  cards[1].querySelector('button').click();
  assert.equal(app.jumped,true);
  button(app.menu,'Опубликовать всё (2)').click();
  assert.deepEqual(app.menu.querySelectorAll('.review-draft').map(card=>card.querySelector('.review-text').textContent),
    [draft.text,reply.text]);
  assert.equal(button(app.menu,'Изменить'),null);
  assert.equal(button(app.menu,'Удалить'),null);
  assert.ok(button(app.menu,'Отправить'));
});

test('draft editor never posts publicly, preserves formatting and submits exactly once on a trusted shortcut',async t=>{
  const {app,panel,actions}=session(t);
  const calls=[];
  app.client.editDraft=async(pull,item,text)=>{
    calls.push({item,text});
    return {drafts:[{...item,text,version:8}]};
  };
  button(app.menu,'Изменить').click();
  const input=panel.querySelector('textarea');
  const save=button(panel,'Сохранить черновик');
  assert.equal(input.value,draft.text);
  assert.ok(save.disabled);
  assert.equal(button(panel,'Опубликовать сразу'),null);
  assert.equal(button(panel,'В черновики'),null);
  const text='  changed  \nmessage  ';
  input.value=text;
  fire(input,'input');
  fire(input,'keydown',{key:'Enter',metaKey:true,isTrusted:false});
  assert.equal(calls.length,0);
  fire(input,'keydown',{key:'Enter',ctrlKey:true,isTrusted:true});
  save.click();
  await tick();
  assert.deepEqual(calls,[{item:draft,text}]);
  assert.equal(actions.editor,null);
  assert.equal(actions.drafts[0].text,text);
});

test('server conflicts leave the revised text in place and lock further writes',async t=>{
  const {app,panel,actions}=session(t);
  app.client.editDraft=async()=>{throw Object.assign(new Error('Updated elsewhere'),{code:'conflict'});};
  actions.act('edit',actions.threads([])[0]);
  const input=panel.querySelector('textarea');
  input.value='keep my local edit';
  fire(input,'input');
  button(panel,'Сохранить черновик').click();
  await tick();
  assert.equal(panel.querySelector('textarea').value,'keep my local edit');
  assert.equal(input.readOnly,false);
  assert.ok(button(panel,'Сохранить черновик').disabled);
  assert.equal(app.notice.textContent,'Updated elsewhere');
  assert.equal(actions.drafts[0].text,draft.text);
});
