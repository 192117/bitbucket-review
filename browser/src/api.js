(() => {
  'use strict';

  const messages = {
    auth: 'Войдите в Bitbucket и откройте Changes снова.',
    denied: 'Bitbucket отказал в доступе.',
    missing: 'Ресурс не найден. Проверьте актуальность PR.',
    limit: 'Bitbucket ограничил частоту запросов. Повторите позже.',
    stale: 'PR изменился. Обновите сравнение.',
    large: 'Большой файл. Загрузить изменения отдельно?',
    network: 'Нет ответа от Bitbucket. Проверьте соединение и доступ к серверу.',
    data: 'Не удалось прочитать данные Bitbucket.',
    access: 'Не удалось связаться с расширением. Обновите страницу PR.',
    conflict: 'Данные изменились. Обновите PR и проверьте состояние ревью.',
    uncertain: 'Не удалось подтвердить результат записи. Проверьте PR в Bitbucket перед повтором.',
    user: 'Аккаунт Bitbucket изменился. Откройте Changes снова.'
  };

  function failure(code, message = messages[code], retryAfter = 0) {
    return Object.assign(new Error(message), {code, retryAfter});
  }

  const text = value => typeof value === 'string' ? value : '';
  const positive = n => Number.isSafeInteger(n) && n > 0;
  const versioned = c => Number.isSafeInteger(c?.version) && c.version >= 0;
  const anonymous = /^(?:anonymous|anonymoususer|<anonymous>)$/i;
  const pendingComment = c => c?.state === 'PENDING' || c?.pending === true;
  const loginOf = person => text(person?.name) || text(person?.slug);
  const isUser = (person, login) => !!login && loginOf(person).toLowerCase()===login.toLowerCase();
  const branch = ref => text(ref.displayId) || text(ref.id).replace(/^refs\/heads\//, '');
  const enc = encodeURIComponent;
  const keyPart = value => /^[\p{L}\p{N}~_.-]+$/u.test(value) && value !== '.' && value !== '..';

  function parseRoute(href) {
    try {
      const url = new URL(href);
      if (url.protocol !== 'https:' || url.username || url.password) return null;
      const match = url.pathname.match(/^(.*?)\/projects\/([^/]+)\/repos\/([^/]+)\/pull-requests\/([1-9]\d*)(?:\/(?:overview|commits|diff|activity|changes)(?:\/.*)?|\/)?$/);
      if (!match) return null;
      const prefix = match[1].split('/').slice(1).map(decodeURIComponent);
      const project = decodeURIComponent(match[2]), repo = decodeURIComponent(match[3]), id = Number(match[4]);
      if (![...prefix, project, repo].every(keyPart) || !positive(id)) return null;
      const base = [url.origin, ...prefix.map(enc)].join('/');
      return {base, project, repo, id, web: base + '/projects/' + enc(project) + '/repos/' + enc(repo) + '/pull-requests/' + id};
    } catch { return null; }
  }

  function pathOf(value) {
    if (value == null) return '';
    const path = text(value) || text(value.toString) || (
      Array.isArray(value.components) && value.components.every(v => text(v) && !v.includes('/'))
        ? value.components.join('/') : '');
    if (!path || /[\\\0-\x1f\x7f]/.test(path) || path.split('/').some(v => !v || v === '.' || v === '..')) {
      throw failure('data', 'Некорректный путь в ответе Bitbucket.');
    }
    return path;
  }

  function change(item) {
    const path = pathOf(item.path);
    if (!path || !text(item.type)) throw failure('data');
    return {
      path, oldPath: pathOf(item.srcPath) || path,
      type: item.nodeType === 'SUBMODULE' ? 'SUBMODULE' : item.type,
      nodeType: text(item.nodeType) || 'FILE',
      before: text(item.fromContentId), after: text(item.contentId),
      executable: item.executable === true, oldExecutable: item.srcExecutable === true
    };
  }

  function parseDiff(data, bytes, snap, file, large) {
    if (data.fromHash !== snap.from || data.toHash !== snap.to) throw failure('stale');
    if (!Array.isArray(data.diffs) || data.diffs.length > 1) throw failure('data');
    const d = data.diffs[0] || {};
    const src = pathOf(d.source), dst = pathOf(d.destination);
    if (src && src !== file.oldPath || dst && dst !== file.path) throw failure('stale');

    const binary = Boolean(d.binary || data.binary || file.nodeType === 'BINARY');
    let truncated = Boolean(data.truncated || d.truncated);
    let added = 0, removed = 0, count = 0;
    const hunks = [];
    for (const hunk of d.hunks || []) {
      truncated ||= Boolean(hunk.truncated);
      const lines = [];
      let oldCount = 0, newCount = 0;
      for (const segment of hunk.segments) {
        const type = segment.type;
        if (!['ADDED', 'REMOVED', 'CONTEXT'].includes(type)) throw failure('data');
        truncated ||= Boolean(segment.truncated);
        for (const row of segment.lines) {
          if (++count > 1500 && !large) throw failure('large');
          truncated ||= Boolean(row.truncated);
          const old = type === 'ADDED' ? null : row.source;
          const next = type === 'REMOVED' ? null : row.destination;
          if ((type !== 'ADDED' && !positive(old)) || (type !== 'REMOVED' && !positive(next)) ||
              typeof row.line !== 'string') throw failure('data');
          if (old) oldCount++;
          if (next) newCount++;
          if (type === 'ADDED') added++;
          if (type === 'REMOVED') removed++;
          lines.push({type, old, new: next, text: row.line, noNewline: row.noNewline === true});
        }
      }
      const start = (value, side) => positive(value) ? value : lines.find(row => row[side])?.[side] || 0;
      const header = '@@ -' + start(hunk.sourceLine, 'old') + ',' + oldCount +
        ' +' + start(hunk.destinationLine, 'new') + ',' + newCount + ' @@';
      if (lines.length) hunks.push({header, lines});
    }
    const empty = !hunks.length;
    const metaOnly = file.type === 'SUBMODULE' || file.nodeType === 'SYMLINK' ||
      (file.before && file.before === file.after && (file.path !== file.oldPath || file.executable !== file.oldExecutable));
    if (empty && !truncated && !binary && !metaOnly) {
      throw failure('data', 'Bitbucket вернул пустой дифф. Откройте файл в Bitbucket или повторите загрузку.');
    }
    return {hunks, truncated, binary, bytes, added, removed, empty};
  }

  function commentPosition(anchor, diff) {
    if (!anchor || !Object.keys(anchor).length) return null;
    let path = '';
    try { path = pathOf(anchor.path); } catch { /* An invalid location must never hide the text. */ }
    const from = text(anchor.fromHash), to = text(anchor.toHash);
    const mixed = (from && diff?.fromHash && from !== diff.fromHash) || (to && diff?.toHash && to !== diff.toHash);
    return {
      path, line: anchor.line ?? null, fileType: text(anchor.fileType), lineType: text(anchor.lineType),
      from: from || text(diff?.fromHash), to: to || text(diff?.toHash),
      stale: !!(mixed || !path || anchor.orphaned || (anchor.diffType && anchor.diffType !== 'EFFECTIVE'))
    };
  }

  function matchThread(thread, snap, file, diff) {
    const a = thread.anchor;
    if (!a || a.stale || !file || !snap) return null;
    if (a.path !== file.path) {
      // A source path can refer to several files after a copy, split or rename.
      if (a.path !== file.oldPath || a.fileType !== 'FROM' || file.type === 'COPY' ||
          snap.files?.some(f => f.path !== file.path && (f.path === a.path || f.oldPath === a.path))) return null;
    }
    if ((a.from || a.to) && (a.from !== snap.from || a.to !== snap.to)) return null;
    if (a.line == null) return 'file';
    if (!positive(a.line) || !diff || diff.truncated || !a.from || !a.to) return null;
    const side = a.fileType === 'FROM' ? 'old' : a.fileType === 'TO' ? 'new' : null;
    if (!side || (a.lineType !== 'CONTEXT' && a.lineType !== (side === 'old' ? 'REMOVED' : 'ADDED'))) return null;
    let found = false;
    for (const hunk of diff.hunks) {
      for (const row of hunk.lines) {
        if (row[side] !== a.line) continue;
        if (found || row.type !== a.lineType) return null;
        found = true;
      }
    }
    return found ? {side, line: a.line} : null;
  }

  // Events may arrive before the parent or duplicate an older version of a nested reply.
  class Discussions {
    notes = new Map();
    deleted = new Set();
    partial = false;

    read(c, parent, anchor, diff, depth = 0) {
      if (!c || pendingComment(c)) return;
      if (depth > 64 || !positive(c.id)) { this.partial = true; return; }
      const id = c.id, version = c.version ?? 0, last = this.notes.get(id);
      if (c.state === 'DELETED') this.deleted.add(id);
      // Conflicting links must not place a reply under an arbitrary reviewer.
      const parents = new Set([parent, c.parent?.id, c.parentId, last?.parentId].filter(Boolean));
      const parentId = parents.size > 1 ? -1 : [...parents][0] || 0;
      const position = commentPosition(anchor, diff) || commentPosition(c.anchor, diff);
      if (!last || last.version < version) {
        this.notes.set(id, {
          id, version, text: text(c.text), date: positive(c.createdDate) ? c.createdDate : last?.date || 0,
          login: loginOf(c.author) || last?.login || '',
          author: text(c.author?.displayName) || text(c.author?.name) || text(c.author?.slug) || last?.author || 'Участник',
          anchor: position || last?.anchor || null, parentId,
          resolved: c.threadResolved === true, replies: [],
          transitionable: versioned(c) && typeof c.threadResolved === 'boolean' && c.permittedOperations?.transitionable === true
        });
      } else {
        last.parentId = parentId;
        if (!last.anchor && position) last.anchor = position;
      }
      if (c.comments != null && !Array.isArray(c.comments)) { this.partial = true; return; }
      for (const reply of c.comments || []) this.read(reply, id, null, null, depth + 1);
    }

    page(values) {
      for (const event of values) {
        if (!event?.comment) continue;
        if (event.commentAction === 'DELETED') this.deleted.add(event.comment.id);
        this.read(event.comment, 0, event.commentAnchor, event.diff);
      }
    }

    result(user) {
      const roots = [];
      const notes = new Map([...this.notes].map(([key,n])=>[key,{...n,mine:!!user&&n.login.toLowerCase()===user.toLowerCase(),replies:[]}]));
      let partial=this.partial;
      for (const n of notes.values()) {
        if (!n.parentId) { roots.push(n); continue; }
        // Break broken links before inserting children to avoid cycles in the rendered tree.
        let p = n, depth = 0;
        while (p?.parentId && depth < 64) { depth++; p = notes.get(p.parentId); }
        if (!p || p.parentId) {
          partial = true;
          n.anchor = {...n.anchor, stale: true};
          roots.push(n);
        } else {
          notes.get(n.parentId).replies.push(n);
        }
      }
      const finish = nodes => nodes.filter(n => {
        n.replies = finish(n.replies);
        if (!this.deleted.has(n.id)) return true;
        n.deleted = true;
        n.transitionable = false;
        n.mine = false;
        n.login = '';
        n.author = 'Bitbucket';
        n.text = 'Комментарий удалён';
        return n.replies.length > 0;
      }).sort((a, b) => a.date - b.date || a.id - b.id);
      return {threads: finish(roots), partial};
    }
  }

  // Like ApiDrafts in the IDE, /review reads full threads, not just unpublished messages.
  function readDraft(c, user, drafts, parents, parentId=0, anchor=null, replyTo='', depth=0) {
    if (!positive(c?.id) || depth>64 || c.comments!=null && !Array.isArray(c.comments)) throw failure('data');
    const explicit=c.parent?.id ?? c.parentId;
    if (explicit!=null) {
      if (!positive(explicit) || parentId && explicit!==parentId) throw failure('data');
      parentId=explicit;
      anchor ||= commentPosition(c.parent?.anchor);
      replyTo ||= text(c.parent?.author?.displayName) || text(c.parent?.author?.slug);
    }
    if (parentId) parents.add(parentId);
    anchor=commentPosition(c.anchor) || anchor;
    let found=pendingComment(c);
    if (found) {
      if (!isUser(c.author,user) || !versioned(c) || !text(c.text).trim() || parentId===c.id ||
          c.reply && !parentId || c.anchored && !anchor) throw failure('data','Не удалось сверить состав черновиков.');
      const {deletable,editable}=c.permittedOperations || {};
      const pending=c.state==='PENDING' && (c.pending===undefined || c.pending===true);
      const draft={id:c.id,version:c.version,author:user,text:c.text,parentId,replyTo,anchor,severity:text(c.severity),
        editable:pending && (editable===undefined || editable===true),
        deletable:pending && (deletable===undefined || deletable===true)};
      if (drafts.has(c.id) && !sameDraft(drafts.get(c.id),draft)) throw failure('conflict');
      drafts.set(c.id,draft);
    }
    for (const reply of c.comments || []) {
      if (readDraft(reply,user,drafts,parents,c.id,anchor,text(c.author?.displayName) || text(c.author?.slug),depth+1)) found=true;
    }
    return found;
  }

  function sameDraft(a,b) {
    return a && b && ['id','version','author','text','parentId','severity','editable','deletable'].every(k=>a[k]===b[k]) &&
      JSON.stringify(a.anchor)===JSON.stringify(b.anchor);
  }

  function sameDrafts(list,other) {
    return list.length===other.length && list.every((d,i)=>sameDraft(d,other[i]));
  }

  function sameAnchor(a,b) {
    if (!a || !b) return !a && !b;
    return !a.stale && !b.stale && a.path===b.path && a.from===b.from && a.to===b.to &&
      (a.line==null ? b.line==null : a.line===b.line && a.fileType===b.fileType && a.lineType===b.lineType);
  }

  function confirms(history,item) {
    const find=(nodes,id)=>{
      for (const n of nodes) {
        if (n.id===id) return n;
        const reply=find(n.replies,id);
        if (reply) return reply;
      }
    };
    const parent=item.parentId ? find(history.threads,item.parentId) : null;
    const sent=item.parentId ? parent && find(parent.replies,item.id) : history.threads.find(t=>t.id===item.id);
    return sent && !sent.deleted && sent.text===item.text && (parent || sameAnchor(item.anchor,sent.anchor));
  }

  function writeAnchor(a,snapshot) {
    if (!a || a.stale || !snapshot || a.from!==snapshot.from || a.to!==snapshot.to) throw failure('stale');
    const file=snapshot.files.find(f=>f.path===a.path);
    if (!file || a.srcPath && file.oldPath!==a.srcPath) throw failure('stale');
    const anchor={path:a.path,fromHash:a.from,toHash:a.to,diffType:'EFFECTIVE'};
    if (file.oldPath!==file.path) anchor.srcPath=file.oldPath;
    if (a.line!=null) {
      const from=a.fileType==='FROM';
      if (!positive(a.line) || !from && a.fileType!=='TO' || file.type===(from?'ADD':'DELETE') ||
          !['CONTEXT',from?'REMOVED':'ADDED'].includes(a.lineType)) throw failure('data','Проверьте строку в диффе.');
      Object.assign(anchor,{line:a.line,fileType:a.fileType,lineType:a.lineType});
    }
    return anchor;
  }

  const MiB = 1024 * 1024;

  // Decode incrementally, including UTF-8 characters split across transport chunks.
  // For a patch, only completed file blocks survive an interrupted response.
  async function readBody(response, limit, metrics, signal, patch) {
    const attachment = metrics.op === 'attachment' ? [] : null;
    const reader = response.body?.getReader();
    if (!reader) throw failure('data');
    metrics.bytes = 0;
    let body = '', firstText = true;
    // An invalid UTF-8 byte in a patch invalidates only its file. JSON must always be valid.
    const decoder = new TextDecoder('utf-8', {fatal:!patch});
    const consume = (bytes, stream) => {
      let chunk;
      try { chunk = decoder.decode(bytes, {stream}); }
      catch { throw failure('data'); }
      if (!patch) { body += chunk; return; }
      if (firstText && chunk.trimStart()) {
        if (chunk.trimStart().startsWith('<')) throw failure('auth');
        firstText=false;
      }
      patch.write(chunk);
    };
    const cancel=()=>reader.cancel().catch(()=>{});
    signal.addEventListener('abort',cancel,{once:true});
    try {
      signal.throwIfAborted();
      let lastYield = performance.now();
      while (true) {
        const {done, value} = await reader.read();
        signal.throwIfAborted();
        if (done) break;
        metrics.bytes += value.byteLength;
        if (metrics.bytes > limit) {
          if (attachment) throw failure('large','Размер вложения превышает 8 МиБ.');
          if (metrics.op==='identity') throw failure('auth');
          if (patch || limit === MiB) throw failure('large');
          throw failure('data', 'Ответ превышает 5 МиБ. Откройте его в Bitbucket.');
        }
        if (attachment) { attachment.push(value); continue; }
        if (!patch) { consume(value,true); continue; }
        for (let offset=0;offset<value.length;offset+=65536) {
          consume(value.subarray(offset,offset+65536),true);
          if (globalThis.scheduler?.yield && performance.now()-lastYield>12) {
            await globalThis.scheduler.yield();
            signal.throwIfAborted();
            lastYield=performance.now();
          }
        }
      }
      if (attachment) {
        if (!metrics.bytes) throw failure('data');
        const blob=new Blob(attachment,{type:response.headers.get('Content-Type') || 'application/octet-stream'});
        if ((await blob.slice(0,1024).text()).trimStart().startsWith('<')) throw failure('data');
        return blob;
      }
      consume(undefined,false);
      if (patch) return patch.finish();
    } catch (error) {
      cancel();
      throw error;
    } finally {
      signal.removeEventListener('abort',cancel);
      reader.releaseLock();
    }
    if (body.trimStart().startsWith('<')) throw failure('auth');
    if (metrics.op==='identity') return body.trim();
    try {
      const data = JSON.parse(body);
      if (metrics.op==='publish' && positive(data)) return data;
      if (data && typeof data === 'object' && !Array.isArray(data) && !data.errors) return data;
    } catch { /* Do not expose server text in parser messages. */ }
    throw failure('data');
  }

  function retryDelay(value) {
    if (!value) return 30000;
    const ms = /^\d+$/.test(value) ? Number(value) * 1000 : Date.parse(value) - Date.now();
    return Number.isFinite(ms) ? Math.max(ms, 1000) : 30000;
  }

  function pause(signal,ms=400) {
    return new Promise((resolve, reject) => {
      const cancelled = () => { clearTimeout(timer); reject(signal.reason); };
      const timer = setTimeout(() => {
        signal.removeEventListener('abort', cancelled);
        resolve();
      }, ms);
      signal.addEventListener('abort', cancelled, {once: true});
    });
  }

  // Only the extension's worker coordinates timing. It never receives URLs or response bodies.
  async function acquire(signal) {
    while(true) {
      signal.throwIfAborted();
      let permit;
      try {permit=await chrome.runtime.sendMessage({action:'api-acquire'});}
      catch {throw failure('access');}
      if(positive(permit?.lease))return permit.lease;
      signal.throwIfAborted();
      if(positive(permit?.retryAfter))throw failure('limit',messages.limit,permit.retryAfter);
      if(!positive(permit?.delay))throw failure('access');
      await pause(signal,permit.delay);
    }
  }
  async function release(lease,retryAfter) {
    if(!lease)return;
    try {await chrome.runtime.sendMessage({action:'api-release',lease,retryAfter});}
    catch { /* The worker also expires abandoned slots. */ }
  }

  const commitId = id => typeof id==='string' && /^(?:[a-f0-9]{40}|[a-f0-9]{64})$/i.test(id);

  class Client {
    #headerLogin = '';
    #fallbackLogin = '';
    get user() { return this.#headerLogin || this.#fallbackLogin; }
    #route;
    #resource;
    #repo;
    #signal;
    #snapshot;
    #writing = false;
    #uncertain = false;
    #limitedUntil = 0;
    #requests = 0;
    #pending = Promise.resolve();
    #identified = false;
    #userId = '';

    constructor(route, signal = new AbortController().signal) {
      const validated = parseRoute(route.web);
      if (!validated || validated.base !== route.base || validated.id !== route.id ||
          validated.project !== route.project || validated.repo !== route.repo ||
          new URL(validated.base).origin !== location.origin) throw failure('data');
      this.#route = validated;
      this.#resource = validated.base + '/rest/api/1.0' + validated.web.slice(validated.base.length);
      this.#repo = this.#resource.slice(0,this.#resource.lastIndexOf('/pull-requests/'));
      this.#signal = signal;
    }

    #request(...args) {
      const job=this.#pending.then(()=>this.#perform(...args));
      this.#pending=job.catch(()=>{});
      return job;
    }

    async #perform(op, path, decode, signal = this.#signal, limit = 5 * MiB, method = 'GET', body) {
      const raw = op === 'raw';
      const writing = method !== 'GET';
      const base = op==='attachment' ? this.#repo : op==='identity' ? this.#route.base : this.#resource;
      const headers = {Accept: raw ? 'text/plain' : ['attachment','identity'].includes(op) ? '*/*' : 'application/json'};
      if (body) headers['Content-Type']='application/json; charset=UTF-8';
      for (let attempt = 1; ; attempt++) {
        signal.throwIfAborted();
        const wait = this.#limitedUntil - Date.now();
        if (wait > 0) throw failure('limit', messages.limit, wait);
        const lease=await acquire(signal);
        if(signal.aborted) {
          await release(lease,0);
          signal.throwIfAborted();
        }
        let retryAfter=0;
        const timeout = AbortSignal.timeout(20000);
        const pending = AbortSignal.any([timeout, signal]);
        const started = performance.now();
        const metrics = {op, status: 0, ms: 0, bytes: 0, code: 'ok', attempt};
        try {
          this.#requests++;
          const response = await fetch(base + path, {
            method, credentials: 'same-origin', mode: 'same-origin', cache: 'no-store',
            redirect: 'manual', referrerPolicy: 'no-referrer', signal: pending,
            headers, body: body && JSON.stringify(body)
          });
          const status = response.status;
          metrics.status = status;
          const length = Number(response.headers.get('Content-Length'));
          if (positive(length)) metrics.bytes = length;
          if (!response.ok) {
            response.body?.cancel().catch(() => {});
            if (response.type === 'opaqueredirect' || status === 401 || (status >= 300 && status < 400)) throw failure('auth');
            if (status === 403) throw failure('denied');
            if (status === 404) throw failure('missing');
            if (writing && [409,412].includes(status)) throw failure('conflict');
            if (status === 429) {
              const ms = retryDelay(response.headers.get('Retry-After'));
              this.#limitedUntil = Date.now() + ms;
              retryAfter=ms;
              throw Object.assign(failure('limit', messages.limit, ms),{op,number:this.#requests});
            }
            if (raw && status === 413) throw failure('large');
            if (raw && [400,406,415,501].includes(status)) throw failure('missing');
            throw failure(status >= 500 ? 'network' : 'data');
          }
          const account = (response.headers.get('X-AUSERNAME') || '').trim();
          const userId = (response.headers.get('X-AUSERID') || '').trim();
          if (/html/i.test(response.headers.get('Content-Type')) || anonymous.test(account) ||
              anonymous.test(userId)) {
            response.body?.cancel().catch(() => {});
            throw failure('auth');
          }
          // Check before reading potentially large bodies. A size limit cannot mask a session change.
          const changed = () => this.#identified && (account !== this.#headerLogin ||
            ((!account || userId && this.#userId) && userId !== this.#userId));
          if (changed()) {
            response.body?.cancel().catch(() => {});
            throw failure('user');
          }
          if (status === 206 || response.headers.has('Content-Range')) {
            response.body?.cancel().catch(() => {});
            throw failure('data', 'Получена только часть ответа Bitbucket. Повторите загрузку.');
          }
          if (method==='DELETE' && status!==204) {
            response.body?.cancel().catch(()=>{});
            throw failure('uncertain');
          }
          const data = status===204 && writing ? null : await readBody(response, limit, metrics, pending, raw ? decode : null);
          pending.throwIfAborted();
          if (changed()) throw failure('user');
          this.#headerLogin = account;
          this.#userId ||= userId;
          this.#identified = true;
          if (raw) return;
          // A successful HTTP status can still contain another revision or an invalid patch.
          try { return decode(data, metrics.bytes); }
          catch (error) {
            if (Object.hasOwn(messages, error?.code)) throw error;
            throw failure('data');
          }
        } catch (error) {
          if (error?.code==='limit') {metrics.code='limit';throw error;}
          // A timeout or invalid receipt can follow a successful write. Never replay a mutation.
          if (writing) {
            if (metrics.status>=400 && metrics.status<500 && Object.hasOwn(messages,error?.code)) {
              metrics.code=error.code;
              throw error;
            }
            this.#uncertain=true;
            metrics.code='uncertain';
            throw failure('uncertain');
          }
          if (signal.aborted || error?.name === 'AbortError' && !timeout.aborted) {
            metrics.code = 'abort';
            signal.throwIfAborted();
            throw error;
          }
          if (timeout.aborted || error?.name === 'TimeoutError') metrics.code = 'timeout';
          else if (typeof error?.code === 'string' && Object.hasOwn(messages, error.code)) {
            metrics.code = error.code;
            if (metrics.code !== 'network') throw error;
          } else metrics.code = 'network';
          if (raw || attempt === 2) throw failure('network');
        } finally {
          metrics.ms = Math.round(performance.now() - started);
          await release(lease,retryAfter);
          try { globalThis.BBR?.trace?.('http', metrics); }
          catch { /* Diagnostics cannot interrupt a read. */ }
        }
        await pause(signal);
      }
    }

    async pull(expected) {
      return this.#request('pull', '', data => {
        const {id, version, title, state, fromRef, toRef} = data;
        const source = text(fromRef?.latestCommit), target = text(toRef?.latestCommit);
        const repository = toRef?.repository;
        if (this.#route.id !== id || !source || !target || !Number.isSafeInteger(version) ||
            text(repository?.slug).toLowerCase() !== this.#route.repo.toLowerCase() ||
            text(repository?.project?.key).toLowerCase() !== this.#route.project.toLowerCase()) {
          throw failure('data', 'Ответ не соответствует открытому PR.');
        }
        if (expected && (source !== expected.source || target !== expected.target)) throw failure('stale');
        const participants = [...(data.reviewers || []), ...(data.participants || [])];
        const me = participants.find(p=>isUser(p?.user,this.user));
        const author = data.author?.user;
        const reviewed = [...participants,data.author].find(p=>isUser(p?.user,this.user) && commitId(p.lastReviewedCommit));
        return {id, version, repoId: positive(repository.id) ? repository.id : null, title: text(title), state: text(state), source, target,
          author: text(author?.slug) || text(author?.name), own: isUser(author,this.user), draft: data.draft===true,
          lastReviewedCommit: reviewed?.lastReviewedCommit || '',
          participant: text(me?.user?.slug), status: text(me?.status) || (me?.approved ? 'APPROVED' : ''),
          sourceProject: text(fromRef.repository?.project?.key), sourceRepo: text(fromRef.repository?.slug),
          sourceBranch: branch(fromRef), targetBranch: branch(toRef)};
      });
    }

    async *#pages(op, decode, start = 0, suffix = '') {
      for (let index = 0; index < 500; index++) {
        const data = await this.#request(op, '/' + op + '?start=' + start + '&limit=' + (op==='changes'?250:50) + suffix, page => {
          if (!Array.isArray(page.values)) throw failure('data');
          decode?.(page);
          return page;
        });
        const next = data.nextPageStart;
        const inconsistent = (data.start != null && data.start !== start) ||
          (data.size != null && data.size !== data.values.length);
        const end = inconsistent || data.truncated || data.isLastPage !== false ||
          !positive(next) || next <= start || index === 499;
        yield {page: data, partial: !!(data.truncated || inconsistent || data.isLastPage !== true), end};
        if (end) return;
        start = next;
      }
    }

    async commits(pull) {
      const commits=new Map();
      const read=page=>{
        for(const entry of page.values) {
          const id=entry?.id, parents=entry?.parents??[];
          const parent=parents.length ? parents[0]?.id : '';
          if(!commitId(id)||!Array.isArray(parents)||parents.length&&(!commitId(parent)||parent===id))
            throw failure('data','Некорректный коммит в ответе Bitbucket.');
          if(commits.has(id)&&commits.get(id).parent!==parent)throw failure('stale');
          const author=text(entry.author?.displayName) || loginOf(entry.author);
          const date=positive(entry.authorTimestamp) ? entry.authorTimestamp : entry.committerTimestamp;
          commits.set(id,{id,parent,message:text(entry.message),...(author?{author}:{}),...(positive(date)?{date}:{})});
        }
      };
      for await(const {partial,end} of this.#pages('commits',read)) {
        if(end&&partial)throw failure('data','Список коммитов неполный.');
      }
      if(commits.size&&!commits.has(pull.source))throw failure('stale');
      return [...commits.values()];
    }

    #range=null;
    get range() { return this.#range; }
    selectCommit(commit) {
      if(this.#snapshot||this.#writing)throw failure('stale');
      if(commit&&(!commitId(commit.id)||!commitId(commit.parent)||commit.id===commit.parent))
        throw failure('data','Для сравнения нужен коммит и его первый родитель.');
      this.#range=commit ? Object.freeze({id:commit.id,parent:commit.parent}) : null;
    }

    async changes(pull, onPage, onFile) {
      this.#snapshot=null;
      const files = new Map();
      const range=this.range;
      const suffix=range ? '&'+new URLSearchParams({changeScope:'RANGE',sinceId:range.parent,untilId:range.id}) : '';
      let snapshot;
      const validate = page => {
        const from = text(page.fromHash), to = text(page.toHash);
        const expected=range ? from===range.parent&&to===range.id : to===pull.source;
        if (!from || !to || !expected || snapshot && snapshot.from !== from) throw failure('stale');
        page.values = page.values.map(change);
      };
      for await (const {page, partial, end} of this.#pages('changes', validate, 0, suffix)) {
        let conflict = false;
        for (const file of page.values) {
          const old = files.get(file.path);
          if (!old) files.set(file.path, file);
          else if (Object.keys(file).some(key => old[key] !== file[key])) conflict = true;
        }
        snapshot = {from: page.fromHash, to: page.toHash, files: [...files.values()], partial: partial || conflict};
        if(range)snapshot.range=true;
        onPage?.(snapshot);
        if (conflict || end) break;
      }
      // The unqualified .diff covers the entire PR, never a single-commit comparison.
      if (!range && onFile && snapshot.files.length) {
        let received=false;
        const parser=BBRPatch.create(snapshot.files,(file,block)=>{
          this.#signal.throwIfAborted();
          received ||= !!block;
          onFile(file,block);
        },(file,reason)=>globalThis.BBR?.trace?.('reject',{reason,change:file?.type}));
        try {
          await this.#request('raw','.diff',parser,this.#signal,24*MiB);
        } catch (error) {
          this.#signal.throwIfAborted();
          // Unsupported or incomplete .diff: fetch only missing visible files after verification.
          if (!['missing','large','data'].includes(error.code) && !(received && error.code==='network')) throw error;
        }
      }
      await this.pull(pull);
      if(range!==this.range)throw failure('stale');
      this.#snapshot=snapshot;
      return snapshot;
    }

    async diff(snap, file, signal, context, large = false) {
      const combined = signal ? AbortSignal.any([signal, this.#signal]) : this.#signal;
      combined.throwIfAborted();
      const path = pathOf(file.path);
      if (!path) throw failure('data');
      const query = new URLSearchParams();
      if (path !== file.oldPath) query.set('srcPath', pathOf(file.oldPath));
      if (this.range || snap.range) {
        if (!snap.range || this.range?.parent!==snap.from || this.range?.id!==snap.to) throw failure('stale');
        query.set('sinceId',snap.from);
        query.set('untilId',snap.to);
        query.set('withComments','false');
      }
      if (context !== undefined) {
        if (!Number.isSafeInteger(context) || context < 0) throw failure('data');
        query.set('contextLines', context);
      }
      const url = '/diff/' + path.split('/').map(enc).join('/') + (query.size ? '?' + query : '');
      return this.#request(context === undefined ? 'diff' : 'context', url,
        (data, bytes) => parseDiff(data, bytes, snap, file, large), combined, large ? 5 * MiB : MiB);
    }

    attachment(id,signal) {
      const combined=signal ? AbortSignal.any([signal,this.#signal]) : this.#signal;
      if (!/^[1-9]\d{0,18}$/.test(String(id))) return Promise.reject(failure('data'));
      return this.#request('attachment','/attachments/'+id,blob=>blob,combined,8*MiB);
    }

    // Explicit, on-demand fallback for installations where REST omits X-AUSERNAME.
    async identify() {
      if (this.#headerLogin) return this.user;
      const login=await this.#request('identity','/plugins/servlet/applinks/whoami',name=>name,this.#signal,4096);
      if (!login || anonymous.test(login) || !keyPart(login)) throw failure('auth');
      if (this.user && login!==this.user) throw failure('user');
      this.#fallbackLogin=login;
      return login;
    }

    canWrite(pull) {
      return !!this.user && !this.range && !this.#uncertain && !this.#signal.aborted &&
        pull?.id===this.#route.id && pull.state==='OPEN';
    }

    canDecide(pull) {
      return this.canWrite(pull) && !pull.draft && !!pull.author && !pull.own &&
        pull.author.toLowerCase()!==this.user.toLowerCase() && keyPart(pull.participant || this.user);
    }

    async drafts() {
      if (!this.user) throw failure('auth');
      const drafts=new Map(), parents=new Set();
      for await (const {page,partial,end} of this.#pages('review')) {
        if (end && partial) throw failure('data','Получен неполный список черновиков.');
        for (const root of page.values) {
          if (!readDraft(root,this.user,drafts,parents)) throw failure('data','Не удалось сверить состав черновиков.');
        }
      }
      for (const d of drafts.values()) {
        if (parents.has(d.id)) d.deletable=false;
        if (d.anchor && (d.anchor.stale || d.anchor.from!==this.#snapshot?.from || d.anchor.to!==this.#snapshot?.to))
          d.editable=false;
      }
      return [...drafts.values()].sort((a,b)=>a.id-b.id);
    }

    async #current(pull) {
      const fresh=await this.pull(pull);
      if (!this.canWrite(fresh) ||
          ['repoId','sourceBranch','targetBranch','sourceRepo','sourceProject','draft','author'].some(k=>fresh[k]!==pull[k])) {
        throw failure('stale');
      }
      if (this.#fallbackLogin) await this.identify();
      return fresh;
    }

    // One explicit action at a time. As in the IDE, verify both the PR and the effect of the write.
    async #mutate(pull,op,method,path,body,verify,before) {
      if (!this.canWrite(pull)) throw failure('denied');
      if (this.#writing) throw failure('conflict','Дождитесь завершения предыдущего действия.');
      this.#writing=true;
      try {
        const fresh=await this.#current(pull);
        if ((op==='decision' || body?.participantStatus) && !this.canDecide(fresh)) throw failure('denied');
        if (op==='decision') path='/participants/'+enc(fresh.participant || this.user);
        // Check the list last: PUT /review publishes ALL drafts, even those added in another client.
        await before?.();
        const receipt=await this.#request(op,path,d=>d,this.#signal,5*MiB,method,body);
        try {
          const current=await this.#current(pull);
          return await verify(receipt,current);
        } catch (error) {
          this.#uncertain=true;
          if (error?.code==='uncertain') throw error;
          throw failure('uncertain');
        }
      } finally {
        this.#writing=false;
      }
    }

    async comment(pull,{text:message,parent,anchor,draft=false}) {
      if (!text(message).trim() || typeof draft!=='boolean') throw failure('data','Введите текст комментария.');
      const body={text:message};
      if (draft) body.state='PENDING';
      if (parent) {
        if (anchor || !positive(parent.id) || parent.deleted || parent.resolved) throw failure('conflict');
        body.parent={id:parent.id};
      } else if (anchor) {
        if (anchor.to!==pull.source) throw failure('stale');
        body.anchor=writeAnchor(anchor,this.#snapshot);
      }
      return this.#mutate(pull,'comment','POST','/comments',body,async result=>{
        if (!positive(result?.id) || !isUser(result.author,this.user)) throw failure('uncertain');
        const item={id:result.id,text:message,parentId:parent?.id || 0,anchor};
        if (draft) {
          if (!pendingComment(result)) throw failure('uncertain','Bitbucket не подтвердил черновик. Сообщение могло стать видимым. Проверьте PR перед повтором.');
          const drafts=await this.drafts();
          if (!drafts.some(d=>d.id===item.id && d.text===message && d.parentId===item.parentId &&
              (parent || sameAnchor(anchor,d.anchor)))) throw failure('uncertain');
          return {drafts};
        }
        if (pendingComment(result)) throw failure('uncertain');
        const history=await this.activities();
        if (!confirms(history,item)) throw failure('uncertain');
        return {history};
      });
    }

    async resolve(pull,thread,resolved) {
      if (!positive(thread?.id) || !versioned(thread) || !thread.transitionable || thread.deleted ||
          typeof resolved!=='boolean' || thread.resolved===resolved) throw failure('denied');
      const body={version:thread.version,threadResolved:resolved};
      return this.#mutate(pull,'resolve','PUT','/comments/'+thread.id,body,result=>{
        if (result?.id!==thread.id || result.threadResolved!==resolved) throw failure('uncertain');
        return {};
      });
    }

    async #checkedDraft(draft) {
      const drafts=await this.drafts();
      if (!drafts.some(d=>sameDraft(d,draft))) throw failure('conflict','Черновик изменился или больше недоступен. Обновите PR.');
      return drafts;
    }

    async editDraft(pull,draft,message) {
      if (!positive(draft?.id) || !versioned(draft) || !draft.editable || draft.author!==this.user) throw failure('denied');
      if (!text(message).trim() || message===draft.text) throw failure('data','Измените текст черновика.');
      const body={version:draft.version,text:message,state:'PENDING'};
      let before;
      return this.#mutate(pull,'editDraft','PUT','/comments/'+draft.id,body,async result=>{
        if (result?.id!==draft.id || !versioned(result) || result.version<=draft.version || result.text!==message ||
            result.state!=='PENDING' || result.pending===false || !isUser(result.author,this.user)) throw failure('uncertain');
        const expected=before.map(d=>d.id===draft.id ? {...d,text:message,version:result.version} : d);
        const drafts=await this.drafts();
        if (!sameDrafts(drafts,expected)) throw failure('uncertain');
        return {drafts};
      },async()=>{before=await this.#checkedDraft(draft);});
    }

    async deleteDraft(pull,draft) {
      if (!positive(draft?.id) || !versioned(draft) || !draft.deletable || draft.author!==this.user) throw failure('denied');
      let remaining;
      // DELETE /review would discard every draft, including ones composed in other clients.
      return this.#mutate(pull,'deleteDraft','DELETE','/comments/'+draft.id+'?version='+draft.version,undefined,async()=>{
        const drafts=await this.drafts();
        if (!sameDrafts(drafts,remaining)) throw failure('uncertain');
        return {drafts};
      },async()=>{
        remaining=(await this.#checkedDraft(draft)).filter(d=>d.id!==draft.id);
      });
    }

    async publish(pull,drafts,status='') {
      if (!Array.isArray(drafts) || !drafts.length) throw failure('conflict','Нет подтверждённых черновиков.');
      const body={lastReviewedCommit:pull.source};
      if (status!=='') {
        if (!this.canDecide(pull) || !['APPROVED','NEEDS_WORK'].includes(status)) throw failure('denied');
        body.participantStatus=status;
      }
      return this.#mutate(pull,'publish','PUT','/review',body,async(result,current)=>{
        if (typeof result==='number' && result!==drafts.length || status && current.status!==status ||
            (await this.drafts()).length) throw failure('uncertain');
        const history=await this.activities();
        if (!drafts.every(d=>confirms(history,d))) throw failure('uncertain');
        return {drafts:[],history};
      },async()=>{
        if (!sameDrafts(await this.drafts(),drafts)) throw failure('conflict','Список черновиков изменился. Проверьте его перед публикацией.');
      });
    }

    async decision(pull,status) {
      if (!this.canDecide(pull) || !['APPROVED','NEEDS_WORK'].includes(status)) throw failure('denied');
      const body={lastReviewedCommit:pull.source,status};
      return this.#mutate(pull,'decision','PUT',null,body,result=>{
        if (result?.status!==status || !isUser(result.user,this.user) ||
            result.lastReviewedCommit && result.lastReviewedCommit!==pull.source) throw failure('uncertain');
        return {};
      });
    }

    #history;
    #historyPages=0;
    async activities(onePage=false,refresh=false) {
      const state=onePage && !refresh && this.#history || {notes:new Discussions(),start:0,pages:0};
      // Re-read the same depth on focus. Earlier page offsets may have shifted after new replies.
      const limit=refresh ? this.#historyPages || 1 : state.pages+1;
      for await (const {page, partial, end} of this.#pages('activities',undefined,state.start)) {
        state.pages++;
        try { state.notes.page(page.values); }
        catch { state.notes.partial=true; break; }
        if(end) state.notes.partial ||= partial;
        else if(onePage && state.pages>=limit) {
          state.start=page.nextPageStart;
          this.#history=state;
          this.#historyPages=state.pages;
          return {...state.notes.result(this.user),partial:true,more:true};
        }
      }
      this.#history=null;
      this.#historyPages=state.pages;
      return state.notes.result(this.user);
    }
  }

  globalThis.BBRApi = Object.freeze({Client, parseRoute, matchThread});
})();
