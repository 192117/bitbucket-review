(() => {
  'use strict';
  const maxSize=5*1024*1024, maxLines=100000;
  const utf8=new TextDecoder('utf-8',{fatal:true,ignoreBOM:true});
  const encoder=new TextEncoder();
  const prefix='diff --git ';
  const emptyBlob='e69de29bb2d1d6434b8b29ae775ad8c2e48c5391';
  const stripCR=s=>s.endsWith('\r')?s.slice(0,-1):s;
  const invalid=/[\0\uFFFD]/;

  // Git quotes non-ASCII path bytes in octal, sometimes on just one side of a move.
  function unquote(s) {
    if(s.length>65536)return null;
    if(!s.includes('"'))return s;
    try {
      return s.replace(/"((?:[^"\\]|\\.)*)"/g,(_,name)=>name.replace(/(?:\\[0-3][0-7]{2})+|\\["\\]/g,code=>{
        if(code.length===2)return code[1];
        const bytes=new Uint8Array(code.length/4);
        for(let i=0;i<bytes.length;i++)bytes[i]=parseInt(code.slice(i*4+1,i*4+4),8);
        return utf8.decode(bytes);
      }));
    } catch {return null;}
  }
  // Match a whole pair per file. Prefixes inside paths or hunk text are literal.
  const formats=[['a/','b/'],['src://','dst://']];
  const key=(f,[src,dst])=>prefix+src+(f.oldPath||f.path)+' '+dst+f.path;
  const hash=s=>/^(?:[a-f0-9]{40}|[a-f0-9]{64})$/i.test(s);
  const matches=(value,short)=>!hash(value)||value.toLowerCase().startsWith(short.toLowerCase());

  // Validate a block before exposing it. Keep only the original text until the file is opened.
  function scan(rows,file,collect,onReject) {
    function reject(reason='invalid') {
      onReject?.(file,reason);
      return null;
    }
    if(rows.some(row=>row.endsWith('\r')))rows=rows.map(stripCR);
    const header=unquote(rows[0]);
    const format=formats.find(pair=>header===key(file,pair));
    if(!format)return reject('header');
    const [src,dst]=format;
    const old=file.oldPath||file.path;
    const submodule=file.type==='SUBMODULE';
    // As in the IDE, a copy without a distinct source path has an empty left side.
    const add=file.type==='ADD'||file.type==='COPY'&&old===file.path||Boolean(submodule&&!file.before&&file.after);
    const del=file.type==='DELETE'||Boolean(submodule&&!file.after&&file.before);
    const a=add?'/dev/null':src+old, b=del?'/dev/null':dst+file.path;
    let binary=false, mode=false, moved=false, same=false, indexed=false, labels=false, emptyFile=false;
    let i=1;
    while(i<rows.length&&!rows[i].startsWith('@@')) {
      const line=rows[i++];
      const index=/^index ([a-f0-9]{4,64})\.\.([a-f0-9]{4,64})(?: [0-7]{6})?$/i.exec(line);
      if(index) {
        if(indexed)return reject();
        if(add!==/^0+$/.test(index[1])||del!==/^0+$/.test(index[2]))return reject('kind');
        // Bitbucket may populate both IDs even when the patch has just one side.
        if((!add&&!matches(file.before,index[1]))||(!del&&!matches(file.after,index[2])))return reject('hash');
        indexed=true;
        const content=add?file.after:file.before;
        emptyFile=(add||del)&&(hash(content)?content.toLowerCase()===emptyBlob:emptyBlob.startsWith(index[add?2:1]));
      } else if(/^old mode [0-7]{6}$/.test(line)) {
        const next=rows[i++];
        if(add||del||mode||!/^new mode [0-7]{6}$/.test(next)||line.slice(-6)===next.slice(-6))return reject('kind');
        mode=true;
      } else if(/^new file mode [0-7]{6}$/.test(line)) {
        if(!add)return reject('kind');
      } else if(/^deleted file mode [0-7]{6}$/.test(line)) {
        if(!del)return reject('kind');
      } else if(/^(?:dis)?similarity index (?:100|\d{1,2})%$/.test(line)) {
        same=line==='similarity index 100%';
      } else if(/^(?:copy|rename) from /.test(line)) {
        const verb=file.type==='COPY'?'copy':'rename';
        const from=unquote(line), to=unquote(rows[i++]||'');
        const plain=from===verb+' from '+old && to===verb+' to '+file.path;
        const prefixed=from===verb+' from '+src+old && to===verb+' to '+dst+file.path;
        if(moved||old===file.path||!(plain||prefixed))return reject('header');
        moved=true;
      } else if(line.startsWith('Binary files ')) {
        if(unquote(line)!=='Binary files '+a+' and '+b+' differ'||i!==rows.length)return reject('header');
        binary=true;
      } else if(line.startsWith('--- ')) {
        if(unquote(line.replace(/\t$/,''))!=='--- '+a||
           unquote((rows[i++]||'').replace(/\t$/,''))!=='+++ '+b)return reject('header');
        labels=true;
        break;
      } else return reject();
    }

    const hunks=[];
    let added=0,removed=0,count=0,prevOld=0,prevNew=0;
    let oldEOF=false,newEOF=false;
    while(i<rows.length) {
      const range=/^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@(?: .*)?$/.exec(rows[i++]);
      if(!labels||!range)return reject();
      const left=Number(range[1]),right=Number(range[3]),n=Number(range[2]??1),m=Number(range[4]??1);
      const endOld=left+n,endNew=right+m;
      if(!Number.isSafeInteger(endOld)||!Number.isSafeInteger(endNew)||n&&!left||m&&!right||
          left<prevOld||right<prevNew||add&&n||del&&m)return reject();
      const lines=[];
      let x=left,y=right,changed=false;
      while(i<rows.length&&!rows[i].startsWith('@@')) {
        const line=rows[i++], tag=line[0];
        const type=tag==='+'?'ADDED':tag==='-'?'REMOVED':tag===' '?'CONTEXT':null;
        if(!type)return reject();
        const oldNum=tag==='+'?null:x++, newNum=tag==='-'?null:y++;
        if(x>endOld||y>endNew||oldEOF&&oldNum||newEOF&&newNum)return reject();
        const noNewline=rows[i]==='\\ No newline at end of file';
        if(noNewline) {
          i++;
          oldEOF ||= oldNum!==null;
          newEOF ||= newNum!==null;
        }
        if(tag==='+')added++;
        if(tag==='-')removed++;
        changed ||= tag!==' ';
        count++;
        if(collect&&!submodule)lines.push({type,old:oldNum,new:newNum,text:line.slice(1),noNewline});
      }
      if(x!==endOld||y!==endNew)return reject('incomplete');
      if(!changed)return reject();
      prevOld=endOld;
      prevNew=endNew;
      if(collect&&!submodule)hunks.push({header:'@@ -'+left+','+n+' +'+right+','+m+' @@',lines});
    }
    if(!count&&!binary) {
      const pathOnly=moved&&(same||file.before&&file.before===file.after);
      if(labels||!emptyFile&&(indexed||!mode&&!pathOnly))return reject('incomplete');
      if(!emptyFile&&hash(file.before)&&hash(file.after)&&file.before!==file.after)return reject('hash');
    }
    return {hunks,added,removed,count,binary,truncated:false,empty:!hunks.length};
  }

  function parse(raw,file) {
    if(!raw?.endsWith('\n')||raw.length>maxSize||invalid.test(raw))return null;
    const rows=raw.slice(0,-1).split('\n',maxLines+1);
    if(rows.length>maxLines)return null;
    const result=scan(rows,file,true);
    if(result)result.bytes=encoder.encode(raw).length;
    return result;
  }

  function create(files,onFile,onReject) {
    // A path may itself contain spaces and a destination prefix.
    const pairs=new Map(), seen=new Set();
    for(const f of files)for(const format of formats) {
      const id=key(f,format);
      pairs.set(id,pairs.has(id)?null:f);
    }
    let carry='', file, rows=[], size=0;
    function close() {
      if(file&&scan(rows,file,false,onReject))onFile(file,rows.join('\n')+'\n');
      rows=[];
      size=0;
      file=null;
    }
    function line(row) {
      if(row.startsWith(prefix)) {
        close();
        file=pairs.get(unquote(stripCR(row)));
        if(!file)onReject?.(null,'header');
        else if(seen.has(file)) {
          onFile(file,null);
          onReject?.(file,'duplicate');
          file=null;
        } else seen.add(file);
      }
      if(!file)return;
      size+=row.length+1;
      const tooLarge=size>maxSize||rows.length>=maxLines;
      if(tooLarge||invalid.test(row)) {
        onReject?.(file,tooLarge?'limit':'invalid');
        file=null;
        rows=[];
      } else rows.push(row);
    }
    return {
      write(text) {
        let start=0,end;
        while((end=text.indexOf('\n',start))!==-1) {
          const row=carry+text.slice(start,end);
          carry='';
          line(row);
          start=end+1;
        }
        carry+=text.slice(start);
      },
      finish() {
        // Even a source file without a final newline has a complete LF-terminated Git record.
        if(carry.startsWith(prefix))line(carry);
        if(carry&&file) {
          onReject?.(file,'incomplete');
          file=null;
        }
        close();
        carry='';
      }
    };
  }
  globalThis.BBRPatch={create,parse};
})();
