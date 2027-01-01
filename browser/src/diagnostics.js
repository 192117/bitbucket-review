'use strict';
// A single local run, scoped by the worker to one tab. No text from Bitbucket is part of the schema.
const Reports = (() => {
  const ttl = 20 * 60 * 1000;
  const maxEvents = 400;
  const fields = {
    start:'chromium', mark:'number index split loaded', page:'route attached tabs links', open:'attached width height top dark scale',
    layout:'width height top nav split wrap toolbarOverflow fileOverflow treeOverflow bodyOverflow',
    load:'refresh', list:'files pages partial persistent ms', history:'threads matched resolved general stale revision noPath ambiguous partial ms',
    reject:'reason change', review:'op count', lineMatch:'index matched outside truncated',
    patch:'files matched missing', http:'op status ms bytes code attempt', draw:'index rows threads ms first truncated binary split',
    move:'index cached', scroll:'index mounted pending cached maxFrame slow frames',
    view:'index checked', filter:'files comments hidden extension', tree:'visible', mode:'split wrap hidden dark',
    thread:'opened', context:'index', restore:'index exact', close:'', error:'stage code reason scriptLine', stop:''
  };
  const enums = {
    change:['DELETE','ADD','MODIFY','MOVE','COPY','SUBMODULE'],
    stage:['review','attachment','inject','open','attach','main','history','file','storage','check','render','context','script','registration'],
    reason:['header','hash','kind','limit','duplicate','invalid','incomplete','TypeError','RangeError','SyntaxError','ReferenceError','InvalidStateError','NotSupportedError','SecurityError','NotFoundError'],
    op:['pull','changes','raw','diff','context','activities','review','identity','attachment','comment','resolve','editDraft','deleteDraft','publish','decision','commits'],
    code:['ok','abort','timeout','auth','denied','missing','limit','stale','large','network','data','user','access','uncertain','conflict','other']
  };

  function event(kind, data, at) {
    if(typeof kind!=='string' || !Object.hasOwn(fields,kind))return null;
    const out={at:Math.max(0,Math.min(ttl,Math.round(at))),kind};
    for(const key of fields[kind].split(' ')) {
      if(!key) continue;
      const v=data?.[key];
      if(enums[key]) {
        if(enums[key].includes(v))out[key]=v;
      } else if(typeof v==='boolean') out[key]=v;
      else if(Number.isFinite(v)) out[key]=Math.max(0,Math.min(100000000,Math.round(v)));
    }
    return out;
  }

  function start(tabId, chromium) {
    const started=Date.now();
    const run={tabId,started,until:started+ttl,events:[],count:0,marks:0,checks:{},requests:0,issues:0};
    add(run,'start',{chromium});
    return run;
  }
  function active(run) {return Boolean(run && run.duration==null && Date.now()<run.until);}
  function add(run,kind,data) {
    if(!active(run))return;
    const item=event(kind,data,Date.now()-run.started);
    if(!item)return;
    const checks=run.checks;
    if(kind==='mark')item.number=++run.marks;
    if(kind==='http')run.requests++;
    if(kind==='error'&&item.code!=='large'||kind==='http'&&item.code==='timeout')run.issues++;
    if(kind==='page' && item.attached) checks.tab=true;
    if(kind==='draw' && item.rows)checks.diff=true;
    if(kind==='draw' && item.threads)checks.threads=true;
    if(kind==='move'||kind==='scroll'&&item.index>1)checks.navigation=true;
    if(kind==='mode')checks.display=true;
    if(kind==='view')checks.viewed=true;
    if(kind==='review'&&item.op)checks.review=true;
    if(kind==='load'&&item.refresh)checks.refresh=true;
    run.count++;
    if(run.events.length>=maxEvents)run.events.splice(24,1);
    run.events.push(item);
  }
  function stop(run) {
    if(!run || run.duration!=null)return;
    add(run,'stop',{});
    run.duration=Math.max(0,Math.min(ttl,Date.now()-run.started));
  }
  function status(run) {
    return run ? {active:active(run),until:run.until,count:run.count,issues:run.issues,checks:run.checks} : null;
  }
  function exportRun(run,version,source='extension') {
    stop(run);
    return {format:1,version,source,durationMs:run.duration,requests:run.requests,
      issues:run.issues,marks:run.marks,checks:run.checks,omitted:run.count-run.events.length,
      events:run.events.map(item=>event(item.kind,item,item.at)).filter(Boolean)};
  }
  return {start,active,add,stop,status,exportRun};
})();
