// Synthetic Data Center responses for local tests. No network or browser access.
export const url = 'https://bitbucket.example.invalid/projects/DEMO/repos/service/pull-requests/17/overview';
const host = new URL(url).origin;
const pr = '/rest/api/1.0/projects/DEMO/repos/service/pull-requests/17';
const repo = {id: 21, slug: 'service', project: {key: 'DEMO'}};
const path = name => ({toString: name, components: name.split('/'), name: name.split('/').at(-1)});
const blobId = n => (0x1000000+n).toString(16).padEnd(40,'0');
const filenames = [
  'src/orders/service.py', 'src/orders/models.py', 'src/orders/validation.py',
  'src/orders/pricing.py', 'src/orders/repository.py', 'src/orders/routes.py',
  'src/payments/service.py', 'src/payments/models.py', 'src/payments/webhook.py',
  'tests/orders/test_service.py'
];
const files = [
  ...filenames,
  ...Array.from({length:90}, (_,i) => 'tests/rules/test_order_' + String(i+1).padStart(3,'0') + '.py'),
  ...Array.from({length:8}, (_,i) => 'static/resources-' + (i+1) + '.min.js'),
  'tests/payments/test_ledger.py','tests/orders/test_history.py',
  'static/logo.png','src/orders/новый отчёт #1+.py'
].map((name,i)=>({
  path: path(name), nodeType:'FILE', type:'MODIFY', contentId:blobId(200+i), fromContentId:blobId(i),
  ...(i===111 && {type:'MOVE',srcPath:path('src/legacy/report.py')})
}));

const reviewer = {id:1,displayName:'Анна Волкова',name:'anna'};
const author = {id:2,displayName:'Михаил Орлов',name:'mikhail'};
function activities(pair) {
  const pos = {diffType:'EFFECTIVE',path:filenames[0],...pair};
  return [
    {id:65,action:'COMMENTED',commentAnchor:{...pos,fileType:'TO',lineType:'ADDED',line:15},
      comment:{id:26,version:0,author:reviewer,createdDate:1782310200000,threadResolved:false,
        text:'А что произойдёт, если корзина пустая? Давайте проверим этот случай в тестах.',
        comments:[{id:27,version:0,author,createdDate:1782310920000,text:'Добавил проверку для пустого заказа.'}]}},
    {id:61,action:'COMMENTED',commentAnchor:{...pos,fileType:'FROM',lineType:'REMOVED',line:14},
      comment:{id:23,version:1,author:reviewer,createdDate:1782308400000,threadResolved:true,
        text:'Здесь лучше использовать Decimal, чтобы не потерять копейки.'}}
  ];
}

function patch(file, index, revision, context=0) {
  if(file.type==='ADD'||file.type==='DELETE') {
    const added=file.type==='ADD';
    const lines=['from decimal import Decimal','','','DEFAULT_PRICE = Decimal("1.00")']
      .map((line,n)=>({source:added?0:n+1,destination:added?n+1:0,line,noNewline:n===3}));
    return [{sourceLine:added?0:1,destinationLine:added?1:0,segments:[{type:added?'ADDED':'REMOVED',lines}]}];
  }
  if(file.nodeType==='SUBMODULE'||file.contentId===file.fromContentId)return [];
  const segments = [];
  let source = 3, destination = 3;
  function rows(type, texts) {
    const lines = texts.map(line => {
      const row = {source,destination,line};
      if (type !== 'ADDED') source++;
      if (type !== 'REMOVED') destination++;
      return row;
    });
    segments.push({type,lines});
  }
  if (index >= 100 && index < 108) {
    rows('REMOVED',['const price=0;']);
    rows('ADDED',['const price=calculate(order);']);
  } else {
    rows('CONTEXT', [
      'from decimal import Decimal', '', 'from orders.models import Order, OrderLine',
      'from orders.pricing import price_for', '', '',
      'def calculate_total(order: Order) -> Decimal:',
      '    """Calculate the total after discounts."""',
      '    items = order.items', '    currency = order.currency'
    ]);
    rows('REMOVED', ['    prices = [item.price for item in items]', '    return sum(prices)']);
    rows('ADDED', [
      '    if not items:', '        return Decimal("0.00")',
      '    prices = (price_for(item, currency) for item in items)',
      '    return sum(prices, Decimal("0.00"))' + (revision > 1 && !index ? '.normalize()' : '')
    ]);
    rows('CONTEXT', ['', '', 'def validate_order(order: Order) -> bool:', '    return bool(order.id)']);
  }
  const hunks = [{sourceLine:3,destinationLine:3,segments}];
  if (index < 100 || index >= 108) {
    const extra = Math.min(20,context);
    const length = (index===108 || index===109 ? 1600 : 40) + extra;
    hunks.push({sourceLine:90-extra,destinationLine:92-extra,segments:[{
      type:'CONTEXT',lines:Array.from({length:length-1}, (_,i)=>({
        source:90-extra+i,destination:92-extra+i,
        line:'    OrderLine(product_id='+(i+1+index*100-extra)+', quantity=1),'
      }))
    },{type:'ADDED',lines:[{source:89-extra+length,destination:91-extra+length,line:'    OrderLine(product_id=0, quantity=2),'}]}]});
  }
  return hunks;
}

// Both transports use the same line numbers, source text and revision.
function rawPatch(file,index,revision,format) {
  const dst=file.path.toString, src=file.srcPath?.toString||dst;
  const bitbucket=format==='bitbucket';
  const a=(bitbucket?'src://':'a/')+src,b=(bitbucket?'dst://':'b/')+dst;
  const lines=['diff --git '+a+' '+b];
  const added=file.type==='ADD', deleted=file.type==='DELETE';
  const equal=file.fromContentId===file.contentId;
  if(added)lines.push('new file mode 100644');
  if(deleted)lines.push('deleted file mode 100644');
  if(file.executable)lines.push('old mode 100644','new mode 100755');
  if(file.srcPath) {
    const verb=file.type==='COPY'?'copy':'rename';
    lines.push('similarity index '+(equal?100:90)+'%',verb+' from '+src,verb+' to '+dst);
  }
  if(!equal) {
    const abbrev=id=>id?.slice(0,7)||'0000000';
    const submodule=file.nodeType==='SUBMODULE';
    const mode=added||deleted?'':submodule?' 160000':' 100644';
    lines.push('index '+abbrev(file.fromContentId)+'..'+abbrev(file.contentId)+mode);
    if(dst.endsWith('.png'))lines.push('Binary files '+a+' and '+b+' differ');
    else {
      const label=name=>name+(name.includes(' ')?'\t':'');
      lines.push('--- '+(added?'/dev/null':label(a)),'+++ '+(deleted?'/dev/null':label(b)));
      if(submodule)lines.push('@@ -1 +1 @@','-Subproject commit '+file.fromContentId,'+Subproject commit '+file.contentId);
      for(const h of patch(file,index,revision)) {
        const count=exclude=>h.segments.reduce((n,s)=>n+(s.type===exclude?0:s.lines.length),0);
        lines.push('@@ -'+h.sourceLine+','+count('ADDED')+' +'+h.destinationLine+','+count('REMOVED')+' @@');
        for(const segment of h.segments) for(const row of segment.lines) {
          lines.push(({ADDED:'+',REMOVED:'-',CONTEXT:' '})[segment.type]+row.line);
          if(row.noNewline)lines.push('\\ No newline at end of file');
        }
      }
    }
  }
  return lines.join('\n')+'\n';
}

export function response(address, state={}) {
  const req = new URL(address);
  const {revision=1, target='main-head', user='reviewer', total=112} = state;
  const head=state.commits?.[0]?.id||'head-'+revision;
  const pair = {fromHash:req.searchParams.get('sinceId')||'base',toHash:req.searchParams.get('untilId')||head};
  const json = (data,status=200) => Response.json(data,{status,headers:user ? {'X-AUSERNAME':user} : {}});
  const missing = () => json({errors:[]},404);
  if (req.origin!==host || !req.pathname.startsWith(pr)) return missing();
  const part = req.pathname.slice(pr.length);
  if (!part) return json({
    id:17,version:revision,state:'OPEN',title:'Учитывать скидки при расчёте стоимости заказа',
    fromRef:{latestCommit:head,displayId:'feature/order-pricing',repository:repo},
    ...(state.reviewed&&{reviewers:[{user:reviewer,lastReviewedCommit:state.reviewed}]}),
    toRef:{latestCommit:target,displayId:'main',repository:repo}
  });
  if(part==='/commits'&&state.commits)return json({values:state.commits,isLastPage:true});
  const all = files.slice(0,total);
  if(total===3||total===16) {
    all[1]={...all[1],type:'ADD',fromContentId:null};
    all[2]={...all[2],type:'DELETE',contentId:null};
  }
  if(total===16) {
    all[9]={...all[9],srcPath:path('src/pricing.py'),type:'COPY'};
    all[10]={...all[10],path:path('scripts/setup'),executable:true,contentId:all[10].fromContentId};
    all[11]={...all[11],path:path('vendor/lib'),nodeType:'SUBMODULE'};
    all[12]={...all[12],path:path('uv.lock')};
    all[13]={...all[13],path:path('src/billing/service.py'),srcPath:path('src/old/service.py'),
      type:'MOVE',contentId:all[13].fromContentId};
    all[14]=files[110];
    all[15]=files[111];
  }
  if (revision > 1 && all.length) all[0]={...all[0],contentId:blobId(400+revision)};
  if(req.searchParams.has('sinceId')&&state.commits)all.splice(2);
  if (part==='.diff') {
    if(state.raw===false)return missing();
    return new Response(all.map((file,i)=>rawPatch(file,i,revision,state.raw)).join(''),{
      headers:{'Content-Type':'text/plain; charset=utf-8',...(user&&{'X-AUSERNAME':user})}
    });
  }
  if (part==='/changes'||part==='/activities'||part==='/review') {
    const changes = part==='/changes';
    const list = changes ? all : part==='/review' ? state.drafts||[] : state.activity||activities(pair);
    const start = Number(req.searchParams.get('start')) || 0;
    const limit = Math.min(state.pageLimit||50, Number(req.searchParams.get('limit')) || 50);
    const values = list.slice(start,start+limit);
    const next = start+values.length;
    return json({
      ...(changes && pair),start,limit,values,size:values.length,
      isLastPage:next>=list.length,...(next<list.length && {nextPageStart:next})
    });
  }
  if (part.startsWith('/diff/')) {
    const name=decodeURIComponent(part.slice(6));
    const i=all.findIndex(f=>f.path.toString===name);
    if(i===-1) return missing();
    const file=all[i];
    if(file.srcPath && file.srcPath.toString!==req.searchParams.get('srcPath')) return missing();
    const hunks=patch(file,i,revision,Number(req.searchParams.get('contextLines')));
    return json({...pair,diffs:[{
      source:file.type==='ADD'?null:file.srcPath||file.path,destination:file.type==='DELETE'?null:file.path,
      ...(name.endsWith('.png') ? {binary:true} : {hunks})
    }]});
  }
  return missing();
}
