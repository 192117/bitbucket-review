(() => {
  'use strict';
  const DAYS_30 = 30 * 86400000;
  async function digest(values) {
    const data = await crypto.subtle.digest('SHA-256',new TextEncoder().encode(JSON.stringify(values)));
    return Array.from(new Uint8Array(data,0,16), b=>b.toString(16).padStart(2,'0')).join('');
  }

  // An entry covers exactly one version of a file. Unrelated tabs never overwrite each other's files.
  class Progress {
    constructor(route, user, failed, commit) {
      this.user = user;
      this.failed = failed;
      this.scope = digest([route.base, route.project, route.repo, route.id, user, ...(commit?[commit]:[])]);
      this.keys = new Map();
      this.temporary = new Set();
      this.writable = Boolean(user);
      this.writes = Promise.resolve();
    }
    fallback() {
      if (this.writable) this.failed();
      this.writable = false;
    }
    async read() {
      if(!this.writable) return {};
      try {
        const records=await chrome.storage.local.get(null);
        const expire=Object.keys(records).filter(k=>
          /^(pos|view|visit):v1:/.test(k) && !this.fresh(records[k]));
        if(expire.length) await chrome.storage.local.remove(expire);
        return records;
      } catch { this.fallback(); return {}; }
    }
    fresh(value) { return value?.at > Date.now()-DAYS_30; }
    async init() {
      const [scope,records] = await Promise.all([this.scope,this.read()]);
      this.prefix='view:v1:'+scope+':';
      this.position='pos:v1:'+scope;
      this.visit='visit:v1:'+scope;
      this.previous=this.fresh(records[this.visit])?records[this.visit]:null;
      this.records=records;
    }
    async attach(files,snapshot) {
      await Promise.all(files.map(async f=>{
        const complete=(f.before||f.type==='ADD') && (f.after||f.type==='DELETE');
        const key=await digest([this.prefix,f.oldPath,f.path,f.type,f.nodeType,f.oldExecutable,f.executable,
          f.type==='ADD'?'':f.before,f.type==='DELETE'?'':f.after,...(complete ? [] : [snapshot.from,snapshot.to])]);
        f.key=this.prefix+key;
        if(this.writable && !snapshot.range)f.pathId=(await digest([this.prefix,f.path])).slice(0,16);
        this.keys.set(f.key,f);
        f.viewed=this.temporary.has(f.key)||this.fresh(this.records[f.key]);
      }));
      const pos=this.records[this.position];
      if(this.fresh(pos) && this.keys.has(pos.key)) return {...pos,path:this.keys.get(pos.key).path};
    }
    persist(key,value) {
      if(value) this.records[key]=value;
      else delete this.records[key];
      if(!this.writable) return;
      this.writes=this.writes.then(async()=>{
        if(!this.writable) return;
        try {
          if(value) await chrome.storage.local.set({[key]:value});
          else await chrome.storage.local.remove(key);
        } catch { this.fallback(); }
      });
    }
    set(file,value) {
      file.viewed=value;
      if(value) this.temporary.add(file.key);
      else this.temporary.delete(file.key);
      this.persist(file.key,value?{at:Date.now()}:null);
    }
    save(file,anchor) {
      if(file?.key) this.persist(this.position,{key:file.key,side:anchor.side,line:anchor.line,offset:anchor.offset,at:Date.now()});
    }
    // Keep only scoped fingerprints for the repeat-review badges. Never store paths or comments.
    rememberVisit(head,files,latest){
      if(!this.writable || !/^(?:[a-f0-9]{40}|[a-f0-9]{64})$/i.test(head))return;
      const current=this.records[this.visit];
      latest=latest==null?current?.latest:Math.max(current?.latest||0,latest);
      if(this.saved && current?.head===head && current.latest===latest)return;
      const versions=this.saved&&current?.head===head?current.versions:
        files.length<=2000 ? Object.fromEntries(files.map(f=>[f.pathId,f.key.slice(-16)])) : null;
      this.persist(this.visit,{at:Date.now(),head,latest,versions});
      this.saved=true;
    }
  }
  globalThis.BBR.Progress=Progress;
})();
