import test from 'node:test';
import assert from 'node:assert/strict';
import '../src/patch.js';

const {create,parse}=globalThis.BBRPatch;
const file=(path,props={})=>({path,oldPath:path,type:'MODIFY',...props});
const change=(path,body='@@ -1 +1 @@\n-old\n+new\n')=>
  'diff --git a/'+path+' b/'+path+'\nindex 1234567..abcdef0 100644\n--- a/'+path+'\n+++ b/'+path+'\n'+body;
function read(files,raw,onReject) {
  const found=new Map();
  const stream=create(files,(f,block)=>block?found.set(f,block):found.delete(f),onReject);
  stream.write(raw);
  stream.finish();
  return found;
}

test('streaming emits complete files between arbitrary chunk boundaries, preserves CRLF and revokes duplicates',()=>{
  const x=file('a b/c d'), y=file('nested/file');
  const first=change(x.path).replaceAll('\n','\r\n'), second=change(y.path);
  const events=[];
  const stream=create([x,y],(...args)=>events.push(args));
  for(const char of first+second)stream.write(char);
  assert.deepEqual(events,[[x,first]]);
  assert.equal(parse(first,x).hunks[0].lines[1].text,'new');
  stream.write(first);
  stream.finish();
  assert.deepEqual(events,[[x,first],[y,second],[x,null]]);
  assert.equal(read([x,{...x}],first).size,0);
  assert.equal(read([y],second+'diff --git a/stopped').get(y),second);
});

test('Bitbucket prefixes work across streamed chunks and stay literal inside code',()=>{
  const f=file('src/demo.py'), g=file('lib/other.py');
  const body='@@ -1,2 +1,2 @@\n src://keep dst://keep\n--- src://old\n+++ dst://new\n';
  const raw='diff --git src://src/demo.py dst://src/demo.py\nindex 12345678..abcdef01 100644\n'+
    '--- src://src/demo.py\n+++ dst://src/demo.py\n'+body;
  const found=new Map(), stream=create([f,g],(entry,block)=>found.set(entry,block));
  for(const char of raw+change(g.path))stream.write(char);
  assert.equal(found.size,1);
  const expected=parse(change(f.path,body),f).hunks;
  assert.deepEqual(parse(raw,f).hunks,expected);
  assert.deepEqual(parse(found.get(f),f).hunks,expected);
  stream.finish();
  assert.equal(parse(found.get(g),g).added,1);
  assert.equal(read([f],raw+change(f.path)).size,0);
  assert.equal(read([f],change(f.path)+raw).size,0);
});

test('Bitbucket additions, deletions, binary files, bare copy metadata and quoted UTF-8 renames',()=>{
  const a=file('new',{type:'ADD'}), d=file('old',{type:'DELETE'}), b=file('image.png');
  const c=file('copy',{type:'COPY',oldPath:'original'}), r=file('я "2".py',{type:'MOVE',oldPath:'file 1.py'});
  const dst='\\321\\217 \\"2\\".py';
  const raw='diff --git src://new dst://new\nnew file mode 100644\nindex 00000000..abcdef01\n'+
    '--- /dev/null\n+++ dst://new\n@@ -0,0 +1 @@\n+text\n'+
    'diff --git src://old dst://old\ndeleted file mode 100644\nindex abcdef01..00000000\n'+
    '--- src://old\n+++ /dev/null\n@@ -1 +0,0 @@\n-text\n'+
    'diff --git src://image.png dst://image.png\nBinary files src://image.png and dst://image.png differ\n'+
    'diff --git src://original dst://copy\nsimilarity index 100%\ncopy from original\ncopy to copy\n'+
    'diff --git src://file 1.py "dst://'+dst+'"\nsimilarity index 80%\nrename from file 1.py\nrename to "'+dst+'"\n'+
    '--- src://file 1.py\t\n+++ "dst://'+dst+'"\n@@ -3 +3 @@\n-old\n+new\n';
  const found=read([a,d,b,c,r],raw);
  assert.equal(found.size,5);
  assert.equal(parse(found.get(a),a).added,1);
  assert.equal(parse(found.get(d),d).removed,1);
  assert.equal(parse(found.get(b),b).binary,true);
  assert.equal(parse(found.get(c),c).empty,true);
  assert.equal(parse(found.get(r),r).hunks[0].lines[1].new,3);
});

test('foreign paths, reversed sides and mixed Git/Bitbucket labels cannot attach to a file',()=>{
  const f=file('x'), g=file('y');
  const raw='diff --git src://x dst://x\n--- src://x\n+++ dst://x\n@@ -1 +1 @@\n-old\n+new\n';
  for(const bad of [
    raw.replaceAll('dst://','b/'),raw.replaceAll('src://','a/'),raw.replace('src://x dst://x','dst://x src://x'),
    raw.replace('--- src://x','--- a/x'),raw.replace('+++ dst://x','+++ b/x'),
    raw.replace('+++ dst://x','+++ dst://y'),raw.replace('--- src://x','--- src://y'),
    raw.replace('src://x dst://x','src://other dst://x')
  ]){
    assert.equal(parse(bad,f),null,bad);
    assert.deepEqual([...read([f,g],bad+change(g.path)).keys()],[g]);
  }
});

test('hunk counts, real line coordinates, no-newline markers and code resembling patch headers',()=>{
  const f=file('orders.py'), raw=change(f.path,'@@ -1,2 +1,2 @@ context\n --- file\n--- old\n+++ new\n'+
    '@@ -8 +8,2 @@\n-prev\n\\ No newline at end of file\n+diff --git a/b b/b\n+€\n\\ No newline at end of file\n');
  const d=parse(raw,f);
  assert.equal(d.count,6);
  assert.equal(d.added,3);
  assert.equal(d.removed,2);
  assert.equal(d.bytes,Buffer.byteLength(raw));
  assert.equal(d.hunks[1].header,'@@ -8,1 +8,2 @@');
  assert.deepEqual(d.hunks[1].lines,[
    {type:'REMOVED',old:8,new:null,text:'prev',noNewline:true},
    {type:'ADDED',old:null,new:8,text:'diff --git a/b b/b',noNewline:false},
    {type:'ADDED',old:null,new:9,text:'€',noNewline:true}
  ]);
  assert.equal(read([f],raw).size,1);
});

test('mixed UTF-8 and Git octal quoting, literal quotes, renamed and copied paths',()=>{
  const f=file('путь/я "1".py',{oldPath:'src/a report.py',type:'MOVE'});
  const dst='путь/\\321\\217 \\"1\\".py';
  const raw='diff --git a/src/a report.py "b/'+dst+'"\nsimilarity index 82%\n'+
    'rename from src/a report.py\nrename to "'+dst+'"\n--- a/src/a report.py\t\n+++ "b/'+dst+'"\n@@ -3 +3 @@\n-a\n+b\n';
  assert.equal(read([f],raw).get(f),raw);
  assert.equal(parse(raw,f).added,1);
  const copy=file('b b/c',{type:'COPY',oldPath:'d'});
  const duplicate=file('c',{type:'COPY',oldPath:'d b/b'});
  const copied='diff --git a/d b/b b/c\nsimilarity index 100%\ncopy from d\ncopy to b b/c\n';
  assert.equal(parse(copied,copy).empty,true);
  assert.equal(read([copy,duplicate],copied).size,0);
  assert.equal(parse(raw.replaceAll('\\321\\217','\\377'),f),null);
  assert.equal(parse(raw.replace('rename from src/a','rename from src/b'),f),null);
});

test('creation and deletion with zero ranges, binary, executable, submodule and pure rename',()=>{
  const header='diff --git a/x b/x\n';
  const added=header+'new file mode 100644\nindex 0000000..abcdef0\n--- /dev/null\n+++ b/x\n@@ -0,0 +1 @@\n+text\n';
  const deleted=header+'deleted file mode 100644\nindex abcdef0..0000000\n--- a/x\n+++ /dev/null\n@@ -1 +0,0 @@\n-text\n';
  assert.equal(parse(added,file('x',{type:'ADD'})).hunks[0].lines[0].old,null);
  assert.equal(parse(header+'new file mode 100644\nindex 0000000..e69de29\n',file('x',{type:'ADD'})).empty,true);
  assert.equal(parse(deleted,file('x',{type:'DELETE'})).hunks[0].lines[0].new,null);
  assert.equal(parse(added,file('x')),null);
  assert.equal(parse(header+'Binary files a/x and b/x differ\n',file('x')).binary,true);
  assert.equal(parse(header+'old mode 100644\nnew mode 100755\n',file('x')).empty,true);
  assert.equal(parse(change('x','@@ -1 +1 @@\n-Subproject commit 1234\n+Subproject commit 5678\n'),
    file('x',{type:'SUBMODULE'})).empty,true);
  const moved='diff --git a/prev b/x\nsimilarity index 100%\nrename from prev\nrename to x\n';
  assert.equal(parse(moved,file('x',{type:'MOVE',oldPath:'prev'})).empty,true);
  const prefixed=moved.replace('from prev','from a/prev').replace('to x','to b/x');
  assert.equal(parse(prefixed,file('x',{type:'MOVE',oldPath:'prev'})).empty,true);
  assert.equal(parse(moved.replace('100%','90%'),file('x',{type:'MOVE',oldPath:'prev'})),null);
});

test('invalid object IDs, counts, line numbers, file labels and interrupted final code fall back individually',()=>{
  const f=file('x',{before:'1234567'.padEnd(40,'0'),after:'abcdef0'.padEnd(40,'0')});
  const raw=change('x'), y=file('y'), other=change('y');
  assert.equal(parse(raw,f).count,2);
  for(const bad of [
    raw.replace('1234567','1234568'),raw.replace('abcdef0','abcdeff'),
    raw.replace('+++ b/x','+++ b/y'),raw.replace('--- a/x','--- a/y'),
    raw.replace('-1 +1','-1,2 +1'),raw.replace('-1 +1','-0 +1'),raw.replace('+1 @@','+99999999999999999 @@'),
    raw.replace('+new','*new'),raw.replace('new','\0'),raw.replace('new','\uFFFD'),raw.slice(0,-1),raw.slice(0,-5),raw+'+extra\n',
    raw+'@@ -1 +1 @@\n-a\n+b\n',raw+'[truncated]\n',
    raw+'\\ No newline at end of file\n@@ -8 +8 @@\n-a\n+b\n'
  ]) {
    assert.equal(parse(bad,f),null,bad);
    assert.deepEqual([...read([f,y],other+bad).keys()],[y]);
  }
});

test('one-sided changes check the present blob and require the missing side to be zero and /dev/null',()=>{
  const id='abcdef01'.padEnd(40,'0');
  for(const [src,dst] of [['a/','b/'],['src://','dst://']]) {
    const header='diff --git '+src+'x '+dst+'x\n';
    const added=header+'new file mode 100644\nindex 00000000..abcdef01\n--- /dev/null\n+++ '+dst+'x\n@@ -0,0 +1 @@\n+x\n';
    const deleted=header+'deleted file mode 100644\nindex abcdef01..00000000\n--- '+src+'x\n+++ /dev/null\n@@ -1 +0,0 @@\n-x\n';
    for(const [type,raw] of [['ADD',added],['COPY',added],['DELETE',deleted]]) {
      for(const absent of [null,'0'.repeat(40),id,'b'.repeat(40)]) {
        const f=file('x',{type,before:type==='DELETE'?id:absent,after:type==='DELETE'?absent:id});
        assert.equal(read([f],raw).get(f),raw);
        assert.equal(parse(raw,f).count,1);
        assert.equal(parse(raw.replace('abcdef01','abcdef02'),f),null);
        assert.equal(parse(raw.replace('00000000','abcdef01'),f),null);
        assert.equal(parse(raw.replace('/dev/null',type==='DELETE'?dst+'x':src+'x'),f),null);
      }
    }
    assert.equal(parse(added,file('x',{type:'COPY',oldPath:'other'})),null);
    const empty='e69de29bb2d1d6434b8b29ae775ad8c2e48c5391';
    assert.equal(parse(header+'deleted file mode 100644\nindex e69de29..0000000\n',
      file('x',{type:'DELETE',before:empty,after:'0'.repeat(40)})).empty,true);
    assert.equal(parse(header+'new file mode 100644\nindex 0000000..e69de29\n',
      file('x',{type:'ADD',before:'0'.repeat(40),after:empty})).empty,true);
  }
});

test('stream diagnostics distinguish bad headers, metadata and incomplete blocks without forwarding server text',()=>{
  const f=file('x',{before:'1234567'.padEnd(40,'0')}), raw=change('x');
  for(const [bad,reason] of [
    [change('unknown'),'header'],[raw.replace('+++ b/x','+++ b/other'),'header'],
    [raw.replace('1234567','1234568'),'hash'],[raw.replace('1234567','0000000'),'kind'],
    [raw+raw,'duplicate'],[raw.replace('+new','*bad'),'invalid'],[raw.replace('+new','+\0'),'invalid'],
    [raw.slice(0,-1),'incomplete'],[raw.slice(0,-5),'incomplete']
  ]) {
    const rejected=[];
    assert.equal(read([f],bad,(...args)=>rejected.push(args)).size,0);
    assert.deepEqual(rejected,[[bad===change('unknown')?null:f,reason]]);
  }
});

test('oversized blocks and excessive line counts do not prevent parsing the next file',()=>{
  const x=file('x'), y=file('y');
  for(const oversized of [change('x','@@ -1 +1 @@\n-a\n+'+'b'.repeat(5*1024*1024)+'\n'),
    change('x','@@ -1 +1,100000 @@\n-a\n'+'+b\n'.repeat(100000))]) {
    const rejected=[];
    assert.deepEqual([...read([x,y],oversized+change('y'),(...args)=>rejected.push(args)).keys()],[y]);
    assert.deepEqual(rejected,[[x,'limit']]);
    assert.equal(parse(oversized,x),null);
  }
});
