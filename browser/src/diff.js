(() => {
  'use strict';

  function element(tag, cls, text) {
    const el = document.createElement(tag);
    if (cls) el.className = cls;
    if (text != null) el.textContent = text;
    return el;
  }

  function button(cls, label, icon) {
    const el = element('button', cls);
    el.type = 'button';
    el.title = label;
    el.setAttribute('aria-label', label);
    if (icon) el.append(BBR.icon(icon, 14));
    return el;
  }

  // Keep the original text nodes intact for selection and copying, even when
  // visual word differences cross token boundaries.
  const language = {
    py: 'python', pyi: 'python', pyw: 'python',
    js: 'js', jsx: 'js', ts: 'js', tsx: 'js', cjs: 'js', mjs: 'js',
    json: 'json', jsonc: 'json', yml: 'yaml', yaml: 'yaml', toml: 'toml',
    java: 'jvm', kt: 'jvm', kts: 'jvm', groovy: 'jvm', scala: 'jvm',
    c: 'c', h: 'c', cpp: 'c', hpp: 'c', cs: 'c', cc: 'c', go: 'go', rs: 'rust',
    bash: 'shell', sh: 'shell', zsh: 'shell', rb: 'ruby',
    sql: 'sql', md: 'md', markdown: 'md'
  };
  const keywords = {
    python: 'and as assert async await break case class continue def del elif else except finally for from global if import in is lambda match nonlocal not or pass raise return try while with yield',
    js: 'abstract as async await break case catch class const continue debugger declare default delete do else enum export extends finally for from function get if implements import in instanceof interface keyof let new of private protected public readonly return set static switch throw try type typeof var void while yield',
    jvm: 'abstract actual as break by case catch class companion const constructor continue data default do else enum extends final finally for fun if implements import in init inline interface internal is new object open override package private protected public record return sealed static super suspend switch synchronized this throw throws try val var void when while yield',
    c: 'abstract async auto await bool break case catch char class const constexpr continue default delete do double else enum extern float for foreach if include int interface long namespace new override private protected public return short signed static struct switch template this throw try typedef union unsigned using var virtual void while',
    go: 'break case chan const continue default defer else fallthrough for func go goto if import interface map package range return select struct switch type var',
    rust: 'as async await break const continue crate dyn else enum extern fn for if impl in let loop match mod move mut pub ref return self static struct super trait type unsafe use where while',
    shell: 'case do done echo elif else esac exit export fi for function if in local return set then until while',
    ruby: 'and begin break case class def do else elsif end ensure for if in module next nil or rescue return self then unless when while yield',
    sql: 'add all alter and as asc begin between by case cast constraint create cross default delete desc distinct drop else end except exists foreign from full group having in index inner insert into is join key left like limit not on or order outer primary references returning right select set table then union unique update values when where with'
  };
  for (const [k,v] of Object.entries(keywords)) keywords[k] = new Set(v.split(' '));
  const literal = /^(?:true|false|null|nil|none|undefined|nan|infinity)$/i;
  const tokens = /"(?:[^"\\]|\\.)*"|'(?:[^'\\]|\\.)*'|\x60(?:[^\x60\\]|\\.)*\x60|[A-Za-z_$][\w$]*|\b\d+(?:\.\d+)?\b|\/\/|--|#/g;

  function* syntax(text, lang) {
    if (!lang || text.length > 2000) return;
    if (lang === 'md') {
      if (/^#{1,6}\s/.test(text)) yield [0, text.length, 'kw'];
      else for (const m of text.matchAll(/\x60[^\x60]+\x60|\*\*[^*]+\*\*/g))
        yield [m.index, m.index + m[0].length, 'str'];
      return;
    }
    const config = ['json','yaml','toml'].includes(lang);
    const comment = lang === 'sql' ? '--' : ['python','yaml','toml','ruby','shell'].includes(lang) ? '#' : '//';
    let previous = '';
    for (const m of text.matchAll(tokens)) {
      const t = m[0], i = m.index, end = i + t.length;
      const word = lang === 'sql' ? t.toLowerCase() : t;
      if (t === comment) {
        yield [i, text.length, 'note'];
        return;
      }
      let cls;
      if (config && /^\s*[:=]/.test(text.slice(end))) cls = 'key';
      else if (/^['"\x60]/.test(t)) cls = 'str';
      else if (/^\d/.test(t) || literal.test(t)) cls = 'lit';
      else if (keywords[lang]?.has(word)) cls = 'kw';
      else if (!config && (['def','class','function','fun','fn','func'].includes(previous) || /^\s*\(/.test(text.slice(end)))) cls = 'fn';
      else if (!config && /^[A-Z]/.test(t)) cls = 'key';
      previous = word;
      if (cls) yield [i, end, cls];
    }
  }

  function paint(cell, text, lang, range) {
    if (!text) return;
    if (!lang && !range) { cell.textContent = text; return; }
    let pos = 0;
    function write(parent, end) {
      if (range && pos < range[1] && end > range[0]) {
        if (pos < range[0]) parent.append(text.slice(pos, range[0]));
        parent.append(element('span', 'bb-word', text.slice(Math.max(pos, range[0]), Math.min(end, range[1]))));
        pos = Math.min(end, range[1]);
      }
      if (pos < end) parent.append(text.slice(pos, end));
      pos = end;
    }
    for (const [start, end, cls] of syntax(text, lang)) {
      write(cell, start);
      const token = element('span', 'bb-t-' + cls);
      write(token, end);
      cell.append(token);
    }
    write(cell, text.length);
  }

  function commonEdges(a, b) {
    const min = Math.min(a.length, b.length);
    let start = 0, tail = 0;
    while (start < min && a[start] === b[start]) start++;
    while (tail < min - start && a[a.length - tail - 1] === b[b.length - tail - 1]) tail++;
    return [start, tail];
  }

  function changed(a, b) {
    if (a === b || a.length + b.length > 4000) return null;
    let [start, tail] = commonEdges(a, b);
    // Keep an identifier whole, e.g. highlight False and True including the common "e".
    const word = ch => ch && /[\p{L}\p{N}_]/u.test(ch);
    if (word(a[start]) || word(b[start])) while (word(a[start - 1])) start--;
    if (word(a[a.length - tail - 1]) || word(b[b.length - tail - 1]))
      while (word(a[a.length - tail])) tail--;
    if (start && /[\uD800-\uDBFF]/.test(a[start - 1])) start--;
    if (tail && /[\uDC00-\uDFFF]/.test(a[a.length - tail])) tail--;
    if (start + tail < 2 || !(a.slice(0,start) + a.slice(a.length - tail)).trim()) return null;
    return [a,b].map(text => start < text.length - tail ? [start, text.length - tail] : null);
  }

  // Match a short replacement run with extra insertions before or after it.
  // Compare only text edges, never positions outside this changed region.
  function firstPair(left, right) {
    const n = Math.min(left.length, right.length);
    const gap = Math.abs(left.length - right.length);
    if (!n || !gap || n * (gap + 1) > 512) return 0;
    const prefix = text => text.slice(0,160).trim();
    const a = left.map(line => prefix(line.text));
    const b = right.map(line => prefix(line.text));
    let best = 0, offset = 0;
    for (let d = 0; d <= gap; d++) {
      let score = 0;
      for (let j = 0; j < n; j++) {
        const x = a[j + (a.length > n ? d : 0)];
        const y = b[j + (b.length > n ? d : 0)];
        const [start, tail] = commonEdges(x, y);
        if (start + tail >= 3) score += start + tail;
      }
      if (score > best) { best = score; offset = d; }
    }
    return offset;
  }

  function* rows(lines, split, ignoreWhitespace) {
    for (let i = 0; i < lines.length;) {
      const line = lines[i];
      if (line.type === 'CONTEXT') {
        yield {left: line, right: line};
        i++;
        continue;
      }
      const start = i;
      const left = [], right = [];
      while (i < lines.length && lines[i].type !== 'CONTEXT') {
        const part = lines[i++];
        (part.type === 'REMOVED' ? left : right).push(part);
      }
      const count = Math.max(left.length, right.length);
      const shift = firstPair(left, right);
      const ranges = new Map();
      for (let j = 0; j < count; j++) {
        const a = left[j - (left.length < count ? shift : 0)];
        const b = right[j - (right.length < count ? shift : 0)];
        // Keep both original lines, including their side, text and comment anchor.
        if (ignoreWhitespace && a && b && !!a.noNewline === !!b.noNewline &&
            a.text.replace(/[ \t]/g,'') === b.text.replace(/[ \t]/g,'')) {
          ranges.set(a, 'space');
          ranges.set(b, 'space');
        } else if (a && b) {
          const diff = changed(a.text, b.text);
          if (diff) {
            ranges.set(a, diff[0]);
            ranges.set(b, diff[1]);
          }
        }
        if (split) yield {left: a, right: b, ranges};
      }
      if (!split) {
        for (let j = start; j < i; j++) {
          const value = lines[j];
          yield value.type === 'REMOVED' ? {left: value, ranges} : {right: value, ranges};
        }
      }
    }
  }

  const dateFormat = new Intl.DateTimeFormat('ru-RU', {dateStyle:'short', timeStyle:'short'});

  function avatar(name) {
    const words = name.trim().split(/\s+/);
    const initials = words.slice(0, 2).map(w => [...w][0]).join('').toUpperCase();
    const el = element('span', 'bb-face', initials || '?');
    el.setAttribute('aria-hidden', 'true');
    el.dataset.tint = Array.from(name).reduce((n, c) => (n + c.codePointAt(0)) % 5, 0);
    return el;
  }

  // Rebuild a known attachment endpoint from the active repository, never follow Markdown destinations.
  function attachment(src,route,repoId) {
    if(!route || !src || /[?#\\\s]|%2f|%5c|%25|^\/\//i.test(src)) return null;
    const repo='/projects/'+encodeURIComponent(route.project)+'/repos/'+encodeURIComponent(route.repo);
    const path=repo+'/attachments/';
    let id;
    const token=/^attachment:([1-9]\d*)\/([1-9]\d*)$/.exec(src);
    if(token && repoId && token[1]===String(repoId)) id=token[2];
    else {
      const prefix=new URL(route.base).pathname.replace(/\/$/,'');
      // An empty server prefix still means an absolute /projects/... path.
      for(const root of [route.base,prefix,null]) {
        for(const api of ['','/rest/api/1.0','/rest/api/latest']) {
          const start=root===null ? (api+path).slice(1) : root+api+path;
          if(!src.toLowerCase().startsWith(start.toLowerCase()))continue;
          const tail=src.slice(start.length);
          const parts=/^([1-9]\d{0,18})(?:\/([^/]+))?$/.exec(tail);
          if (parts?.[2]) {
            let name;
            try { name = decodeURIComponent(parts[2]); } catch { return null; }
            if (!name || name !== name.trim() || name === '.' || name === '..' ||
                /[\p{C}\\/":]/u.test(name) || new TextEncoder().encode(name).length > 255) return null;
          }
          id=parts?.[1];
        }
      }
    }
    if(!id || id.length>19 || (id.length===19 && id>'9223372036854775807'))return null;
    return {url:route.base+'/rest/api/1.0'+path+id,id};
  }

  // Match AttachmentImages in the IDE. Inspect dimensions before asking the browser
  // to allocate pixels, even for an octet-stream. Never embed a server URL or SVG.
  async function raster(blob) {
    if (!blob?.size || blob.size > 8 * 1024 * 1024) return null;
    const data = new DataView(await blob.arrayBuffer());
    if (data.byteLength < 26) return null;
    const head = data.getUint32(0);
    let type, w, h;
    if (head === 0x89504e47 && data.getUint32(4) === 0x0d0a1a0a &&
        data.getUint32(8) === 13 && data.getUint32(12) === 0x49484452) {
      type='image/png';
      w=data.getUint32(16);
      h=data.getUint32(20);
    } else if (head === 0x47494638 && [0x3761,0x3961].includes(data.getUint16(4))) {
      type='image/gif';
      w=data.getUint16(6,true);
      h=data.getUint16(8,true);
    } else if (data.getUint16(0) === 0x424d && data.getUint32(14,true) >= 40) {
      type='image/bmp';
      w=data.getInt32(18,true);
      h=Math.abs(data.getInt32(22,true));
    } else if (data.getUint16(0) === 0xffd8) {
      type='image/jpeg';
      for (let at=2; at+9<data.byteLength && data.getUint8(at) === 0xff;) {
        const marker=data.getUint8(at+1), length=data.getUint16(at+2);
        if (marker === 0xff) { at++; continue; }
        if (length < 2 || marker === 0xda || marker === 0xd9) break;
        if ([0xc0,0xc1,0xc2].includes(marker)) {
          h=data.getUint16(at+5);
          w=data.getUint16(at+7);
          break;
        }
        at += 2+length;
      }
    }
    if (!type || !(w>0 && h>0) || w>16384 || h>16384 || w*h>20000000) return null;
    const mime=blob.type.split(';',1)[0].trim();
    if (mime && mime !== 'application/octet-stream' && mime !== type) return null;
    return blob.slice(0,blob.size,type);
  }

  function preview(id,name,{onAttachment,signal}) {
    const panel = element('span','bb-preview');
    const toggle = button('bb-preview-toggle','Предпросмотр изображения');
    const status = element('span','bb-preview-status');
    status.setAttribute('role','status');
    const view = element('span','bb-preview-view');
    const fit = button('bb-preview-fit','Показать в исходном размере');
    fit.textContent = 'Масштаб 100%';
    fit.setAttribute('aria-pressed','false');
    fit.onclick = () => {
      const zoom = view.classList.toggle('bb-preview-full');
      fit.setAttribute('aria-pressed',zoom);
      fit.textContent = zoom ? 'По размеру окна' : 'Масштаб 100%';
      fit.title = zoom ? 'Вписать в окно' : 'Показать в исходном размере';
      fit.setAttribute('aria-label',fit.title);
    };
    function show(open) {
      view.hidden = fit.hidden = !open;
      toggle.setAttribute('aria-expanded',open);
      toggle.textContent = open ? 'Скрыть' : 'Предпросмотр';
      toggle.title = open ? 'Скрыть изображение' : 'Предпросмотр изображения';
      toggle.setAttribute('aria-label',toggle.title);
    }
    show(false);
    toggle.onclick = async event => {
      if (event?.isTrusted === false) return;
      if (view.firstChild) return show(view.hidden);
      if (signal?.aborted || toggle.disabled) return;
      toggle.disabled = true;
      status.textContent = 'Загрузка…';
      let bitmap;
      try {
        const image = await raster(await onAttachment(id,signal));
        if (!image) throw new Error();
        signal?.throwIfAborted();
        bitmap = await createImageBitmap(image);
        signal?.throwIfAborted();
        if (bitmap.width*bitmap.height>20000000 || bitmap.width>16384 || bitmap.height>16384) throw new Error();
        const canvas = element('canvas');
        canvas.setAttribute('role','img');
        canvas.setAttribute('aria-label',name || 'Вложение');
        canvas.width = bitmap.width;
        canvas.height = bitmap.height;
        canvas.getContext('2d').drawImage(bitmap,0,0);
        view.append(canvas);
        status.textContent = '';
        show(true);
      } catch (error) {
        if (signal?.aborted) return;
        status.textContent = error?.code==='limit' ? 'Лимит запросов. Повторите позже.' :
          'Предпросмотр недоступен. Откройте вложение в Bitbucket.';
      } finally {
        bitmap?.close();
        toggle.disabled = false;
      }
    };
    panel.append(toggle,fit,status,view);
    return panel;
  }

  function body(text,props={}) {
    const {route,repoId,onAttachment}=props;
    const paragraph = element('div', 'bb-comment-text');
    let pos = 0;
    for (const m of text.slice(0, 16384).matchAll(/\x60([^\x60\n]+)\x60|\*\*([^*\n]+)\*\*|!?\[([^\]\n]{0,255})\]\(([^)\s]{1,4096})\)/g)) {
      paragraph.append(text.slice(pos,m.index));
      if(m[4]) {
        const file=attachment(m[4],route,repoId);
        if(file) {
          const link=element('a','bb-attachment','Вложение · '+(m[3]||'Открыть в Bitbucket'));
          link.href=file.url;
          link.rel='noopener noreferrer';
          link.target='_blank';
          link.title=file.url;
          paragraph.append(link);
          if (onAttachment) paragraph.append(preview(file.id,m[3],props));
        } else paragraph.append(m[0]);
      } else paragraph.append(element(m[1] ? 'code' : 'strong', '', m[1] || m[2]));
      pos = m.index + m[0].length;
    }
    paragraph.append(text.slice(pos));
    return paragraph;
  }

  function reviewButton(label,action,payload,onReview) {
    const el = button('bb-review-action bb-review-'+action,label);
    el.textContent = label;
    el.onclick = () => onReview(action,payload,el);
    return el;
  }

  function discussion(thread, props) {
    const {hideComments, expanded, url, onToggle, onReview} = props;
    const open = (!hideComments && !thread.resolved) !== !!expanded?.has(thread.id);
    const holder = element('section', 'bb-discussion');
    holder.dataset.thread = thread.id;
    const replies = [];
    function flatten(comment) {
      for (const r of comment.replies || []) {
        replies.push(r);
        flatten(r);
      }
    }
    flatten(thread);
    const pos = thread.match;
    const location = pos === 'file' ? 'К файлу' : (pos.side === 'old' ? 'Слева' : 'Справа') + ' · ' + pos.line;
    const toggle = button('bb-comment-toggle', open ? 'Свернуть обсуждение' : 'Развернуть обсуждение',
      open ? 'chevronDown' : 'chevronRight');
    toggle.setAttribute('aria-expanded', open);
    toggle.onclick = () => onToggle(thread.id);
    const header = element('div', 'bb-comment-heading');
    function draftTag(parent,note) {
      parent.append(element('span','bb-draft-badge','Черновик'));
      if (onReview && !note.deleted && note.editable)
        parent.append(reviewButton('Изменить','edit',note,onReview));
      if (onReview && !note.deleted && note.deletable !== false)
        parent.append(reviewButton('Удалить черновик','delete',note,onReview));
    }
    const author = thread.author || 'Участник';
    header.append(toggle, avatar(author), element('strong', 'bb-person', author));
    if (thread.date && Number.isFinite(+new Date(thread.date)))
      header.append(element('time', 'bb-when', dateFormat.format(new Date(thread.date))));
    header.append(element('span', 'bb-where', location));
    if(thread.newReply)header.append(element('span','new-reply','Новый ответ'));
    if (thread.draft) draftTag(header,thread);
    else if (!open && replies.some(r=>r.draft)) header.append(element('span','bb-draft-badge','Есть черновик'));
    if (thread.resolved) {
      const tag = element('span','bb-resolved');
      tag.append(BBR.icon('check', 13), 'Решено');
      header.append(tag);
    }
    if (!open) {
      const count = element('button','bb-replies');
      count.type = 'button';
      count.append(BBR.icon('comment',14), String(replies.length + 1));
      count.title = 'Показать обсуждение';
      count.setAttribute('aria-label', count.title + ' · Комментариев ' + (replies.length + 1));
      count.onclick = toggle.onclick;
      header.append(count);
    }
    if(props.onCopyThread&&!thread.draft&&!thread.deleted){
      const copy=button('tool small bb-copy-thread','Скопировать ссылку на обсуждение','copy');
      copy.onclick=e=>{if(e.isTrusted!==false)props.onCopyThread(thread.id);};
      header.append(copy);
    }
    const link = element('a','bb-original');
    link.href = url;
    link.rel = 'noopener noreferrer';
    link.target = '_blank';
    link.title = 'Открыть PR в Bitbucket';
    link.setAttribute('aria-label', link.title);
    link.append(BBR.icon('external',14));
    header.append(link);
    holder.append(header);
    if (!open) {
      if (!hideComments) {
        const summary = element('button','bb-summary',thread.text);
        summary.type = 'button';
        summary.onclick = toggle.onclick;
        holder.append(summary);
      }
      return holder;
    }
    holder.append(body(thread.text || '',props));
    for (const reply of replies) {
      const item = element('div','bb-reply');
      const meta = element('div','bb-comment-heading');
      const author = reply.author || 'Участник';
      meta.append(avatar(author), element('strong','bb-person',author));
      if (reply.date && Number.isFinite(+new Date(reply.date)))
        meta.append(element('time','bb-when',dateFormat.format(new Date(reply.date))));
      if (reply.draft) draftTag(meta,reply);
      item.append(meta,body(reply.text || '',props));
      holder.append(item);
    }
    if (onReview && !thread.deleted && !thread.draft) {
      const actions=element('div','bb-thread-actions');
      if (!thread.resolved) actions.append(reviewButton('Ответить','reply',thread,onReview));
      if (thread.transitionable) actions.append(thread.resolved
        ? reviewButton('Открыть снова','reopen',thread,onReview)
        : reviewButton('Решить','resolve',thread,onReview));
      if (actions.firstChild) holder.append(actions);
    }
    return holder;
  }

  function bindSelection(root, onLine, split, onCopyLine) {
    // Share one link button across all rows, even in a multi-thousand-line diff.
    if (onCopyLine) {
      const copy = button('bb-copy-line','Скопировать ссылку на строку','copy');
      function place(event) {
        if (copy.contains(event.target)) return;
        const cell = event.target.closest('.bb-cell');
        if (!cell) return;
        const selected = cell.querySelector('.bb-number[aria-current]');
        const number = (event.type === 'pointerover' && selected) || event.target.closest('.bb-number') || selected ||
          cell.querySelector('.bb-number[data-side="new"]') || cell.querySelector('.bb-number');
        if (!number) return;
        const side = number.dataset.side, line = Number(number.textContent);
        if (copy.parentElement === cell && copy.dataset.side === side) return;
        copy.dataset.side = side;
        copy.title = 'Скопировать ссылку на строку ' + line + (side === 'old' ? ' слева' : ' справа');
        copy.setAttribute('aria-label',copy.title);
        copy.onclick = e => { if (e.isTrusted !== false) onCopyLine(side,line); };
        if (copy.parentElement !== cell) cell.append(copy);
      }
      root.addEventListener('pointerover',place);
      root.addEventListener('focusin',place);
      root.addEventListener('click',place);
    }

    // Keep a single '+' in the tab order instead of thousands in a large diff.
    let activeButton;
    root.addEventListener('focusin',e=>{
      if (e.target===activeButton) return;
      if (activeButton) activeButton.tabIndex=-1;
      const number=e.target.closest('.bb-number');
      activeButton=number?.parentElement.querySelector('.bb-comment-line[data-side="'+number.dataset.side+'"]');
      if (activeButton) activeButton.tabIndex=0;
    });
    function action(e) {
      const cell = e.target.closest('.bb-number');
      if (!cell) return;
      if (e.type === 'click') {
        onLine(cell.dataset.side, Number(cell.textContent));
        return;
      }
      if (e.key === 'Enter' && e.shiftKey && !e.repeat) {
        const add = cell.parentElement.querySelector('.bb-comment-line[data-side="'+cell.dataset.side+'"]');
        if (add) {
          e.preventDefault();
          add.click();
        }
        return;
      }
      if (!['ArrowUp','ArrowDown','ArrowRight','ArrowLeft'].includes(e.key)) return;
      e.preventDefault();
      let row = cell.closest('.bb-row');
      const side = e.key === 'ArrowRight' ? 'new' : e.key === 'ArrowLeft' ? 'old' : cell.dataset.side;
      const selector = '.bb-number[data-side="' + side + '"]';
      if (e.key === 'ArrowUp' || e.key === 'ArrowDown') {
        do row = e.key === 'ArrowUp' ? row.previousElementSibling : row.nextElementSibling;
        while (row && (!row.classList.contains('bb-row') || split && !row.dataset[side]));
      }
      const next = row?.querySelector(selector) || row?.querySelector('.bb-number');
      if (next) {
        cell.tabIndex = -1;
        next.tabIndex = 0;
        next.focus();
      }
    }
    root.addEventListener('keydown', action);
    root.addEventListener('click', action);

    // In split view the clipboard should contain only the selected side.
    root.addEventListener('copy', event => {
      const selection = root.getRootNode().getSelection?.();
      if (!event.clipboardData || !selection?.rangeCount || selection.isCollapsed) return;
      const cell = node => (node.nodeType === 1 ? node : node.parentElement)?.closest('.bb-source');
      const first = cell(selection.anchorNode), last = cell(selection.focusNode);
      if (!first || !last || !root.contains(first) || !root.contains(last)) return;
      const range = selection.getRangeAt(0), parts = [];
      for (const source of root.querySelectorAll('.bb-source')) {
        if (source.dataset.side !== first.dataset.side || !range.intersectsNode(source)) continue;
        const segment = document.createRange();
        segment.selectNodeContents(source);
        if (source.contains(range.startContainer)) segment.setStart(range.startContainer, range.startOffset);
        if (source.contains(range.endContainer)) segment.setEnd(range.endContainer, range.endOffset);
        parts.push(segment.toString());
      }
      event.preventDefault();
      event.clipboardData.setData('text/plain', parts.join('\n'));
    });
  }

  function fileMessage(file, diff) {
    if (diff.binary) return 'Двоичный файл';
    if (file.type === 'SUBMODULE') return 'Изменена ссылка на подмодуль';
    if (diff.truncated) return 'Получена только часть диффа';
    if (file.type === 'ADD') return 'Добавлен пустой файл';
    if (file.type === 'DELETE') return 'Удалён пустой файл';
    if (file.nodeType === 'SYMLINK') return 'Символическая ссылка';
    if (file.path !== file.oldPath) return file.type === 'COPY' ? 'Файл скопирован без изменений' : 'Изменился только путь к файлу';
    if (file.executable !== file.oldExecutable) return file.executable ? 'Добавлено право на исполнение' : 'Снято право на исполнение';
    return 'Не удалось показать изменения';
  }

  function render(container, props) {
    const {file, diff, split, wrap, threads = [], selected, onLine, onContext, signal, onReview} = props;
    const scroller = element('div','bb-diff' + (split ? ' bb-split' : '') + (wrap ? ' bb-wrap' : ''));
    const root = element('div', 'bb-surface');
    scroller.append(root);
    const byPosition = new Map();
    for (const thread of threads) {
      if (!thread.match) continue;
      const key = thread.match === 'file' ? 'file' : thread.match.side + thread.match.line;
      if (!byPosition.has(key)) byPosition.set(key, []);
      byPosition.get(key).push(thread);
    }
    function appendThreads(target, key) {
      for (const t of byPosition.get(key) || []) target.append(discussion(t, props));
    }

    const writable = onReview && !diff.truncated && file.type !== 'SUBMODULE';
    const fileButton = writable && reviewButton('Комментировать файл','comment',null,onReview);
    if (fileButton) fileButton.classList.add('bb-comment-file');
    appendThreads(root, 'file');
    if (!diff.hunks.length) {
      const blank = element('div', 'bb-meta', fileMessage(file, diff));
      const link = element('a', '', 'Открыть в Bitbucket');
      link.href = props.url;
      link.target = '_blank';
      link.rel = 'noopener noreferrer';
      blank.append(link);
      if (fileButton) blank.append(fileButton);
      root.append(blank);
      container.replaceChildren(scroller);
      return;
    }

    let digits = 3, total = 0;
    for (const hunk of diff.hunks) {
      total += hunk.lines.length;
      for (const line of hunk.lines) {
        digits = Math.max(digits, String(line.old || line.new).length, String(line.new || 0).length);
      }
    }
    scroller.style.setProperty('--bb-gutter', 'calc(' + digits + 'ch + '+(writable ? 28 : 18)+'px)');
    const ext = file.path.split('.').pop().toLowerCase();
    const lang = props.syntax !== false && total <= 1500 && Object.hasOwn(language, ext) ? language[ext] : null;
    let firstNumber;
    function number(side, index) {
      if (index == null) return element('span', 'bb-num');
      const el = button('bb-num bb-number', (side === 'old' ? 'Старая строка ' : 'Новая строка ') + index);
      el.dataset.side = side;
      el.textContent = index;
      el.tabIndex = firstNumber ? -1 : 0;
      if (!firstNumber) firstNumber = el;
      if (selected?.side === side && selected.line === index) {
        firstNumber.tabIndex = -1;
        el.tabIndex = 0;
        el.setAttribute('aria-current','true');
      }
      return el;
    }
    function codePart(line, side, ranges) {
      const range = ranges?.get(line);
      const kind = !line ? 'blank' : range === 'space' ? 'space' : line.type === 'ADDED' ? 'add' : line.type === 'REMOVED' ? 'del' : 'same';
      const cell = element('div','bb-cell bb-' + kind);
      if (!line) return cell;
      if (kind === 'space') cell.title = 'Изменены только пробелы или табуляция';
      const oldNumber=side !== 'new' && number('old', line.old);
      const newNumber=side !== 'old' && number('new', line.new);
      if (oldNumber) cell.append(oldNumber);
      if (newNumber) cell.append(newNumber);
      const code = element('div','bb-source');
      code.dataset.side = side;
      paint(code, line.text, lang, kind === 'space' ? null : range);
      if (line.noNewline) {
        code.classList.add('bb-no-newline');
        code.title = 'Нет перевода строки в конце файла';
      }
      cell.append(code);
      if (writable && !diff.binary) {
        for (const key of ['old','new']) {
          const index = line[key], old = key==='old';
          if (side!=='both' && key!==side || !Number.isSafeInteger(index) || index<1 ||
              file.type===(old?'ADD':'DELETE') ||
              line.type!=='CONTEXT' && line.type!==(old?'REMOVED':'ADDED')) continue;
          const num=old ? oldNumber : newNumber;
          num.setAttribute('aria-keyshortcuts','Shift+Enter');
          num.setAttribute('aria-description','Shift+Enter — комментировать');
          num.title += ' · Shift+Enter — комментировать';
          const add = button('bb-comment-line','Комментировать строку '+index+(old?' слева':' справа'));
          add.dataset.side = key;
          add.tabIndex = -1;
          add.onclick = () => onReview('comment',{side:key,line:index,lineType:line.type},add);
          cell.append(add);
        }
      }
      return cell;
    }

    const previous = {old: 0, new: 0};
    function* build() {
      for (const hunk of diff.hunks) {
        const first = hunk.lines[0];
        const side = first?.new ? 'new' : 'old';
        const skipped = first ? Math.max(0, first[side] - previous[side] - 1) : 0;
        previous.old += skipped;
        previous.new += skipped;
        const bar = element('div','bb-hunk');
        if (onContext) {
          const more = button('bb-expand','Показать ещё до 20 строк контекста', 'expand');
          more.onclick = () => onContext();
          bar.append(more);
        } else bar.append(element('span', 'bb-expand'));
        bar.append(element('span','bb-range',hunk.header+(skipped>0?'  ·  Пропущено строк: '+skipped:'')));
        if (fileButton && !fileButton.parentNode) bar.append(fileButton);
        root.append(bar);
        for (const {left, right, ranges} of rows(hunk.lines, split, props.ignoreWhitespace)) {
          yield;
          const row = element('div', 'bb-row');
          if (left) row.dataset.old = previous.old = left.old;
          if (right) row.dataset.new = previous.new = right.new;
          if (selected && (selected.side === 'old' ? left?.old : right?.new) === selected.line)
            row.classList.add('bb-selected');
          if (split) row.append(codePart(left,'old',ranges),codePart(right,'new',ranges));
          else row.append(codePart(left || right,'both',ranges));
          root.append(row);
          if (byPosition.size) {
            if (left) appendThreads(root, 'old' + left.old);
            if (right) appendThreads(root, 'new' + right.new);
          }
        }
      }
    }

    bindSelection(root,onLine,split,props.onCopyLine);
    const iterator = build();
    const chunked = total > 600;
    const step = chunked ? 200 : total;
    function paintChunk(first) {
      if (signal?.aborted || scroller.parentNode !== container) return;
      if (!first) props.beforeChunk?.();
      let done = first && iterator.next().done;
      for (let i = 0; i < step && !done; i++) done = iterator.next().done;
      if (!first) props.afterChunk?.(done);
      if (chunked && !done) requestAnimationFrame(() => paintChunk(false));
    }
    container.replaceChildren(scroller);
    if (chunked) {
      scroller.classList.add('bb-long');
      props.onChunked?.(previous);
    }
    paintChunk(true);
  }

  globalThis.BBRDiff = {render,body};
})();
