import type { BitbucketApi, Connection, Decision, DraftInput, FileChange, Note, Pull, Review, Side, Thread } from './model';
import { connectionError, type Transport } from './transport';

// Bitbucket's JSON is untrusted. Validate before projecting into the review model.
type Json = Record<string, any>;
const stale = 'PR изменился. Обновите его и проверьте изменения.';
const invalid = 'Bitbucket вернул неполные данные. Обновите PR.';
const uncertain = 'Результат операции не подтверждён. Перед повтором проверьте PR в Bitbucket.';
const unavailable = 'Не удалось сверить черновики. Проверьте их в Bitbucket.';
function check(test: unknown, message = invalid): asserts test {
  if (!test) throw new Error(message);
}
function segment(value: string) {
  check(typeof value === 'string' && value && !/[/\\\x00-\x1f]/.test(value) && value !== '.' && value !== '..',
    'Недопустимый путь в Bitbucket.');
  return encodeURIComponent(value);
}
const filePath = (path: string) => path.split('/').map(segment).join('/');
export const repoPath = (project: string, repo: string) => '/rest/api/1.0/projects/' + segment(project) + '/repos/' + segment(repo);
const same = (value: unknown, expected: string) => typeof value === 'string' && value.toLowerCase() === expected.toLowerCase();
const positive = (id: number) => Number.isSafeInteger(id) && id > 0;
const commit = (hash: string) => typeof hash === 'string' && /^(?:[a-f0-9]{40}|[a-f0-9]{64})$/i.test(hash);
const pending = (c: Json) => c.state === 'PENDING' || c.pending === true;
const display = (user?: Json): string => user?.displayName || user?.name || user?.slug || '';
const branch = (ref: Json): string => ref.displayId || ref.id?.replace(/^refs\/heads\//, '') || '';
function pathOf(value: any): string {
  if (typeof value === 'string') return value;
  return typeof value?.toString === 'string' ? value.toString : value?.components?.join('/') || '';
}

class StatusError extends Error {
  constructor(readonly status: number) {
    super('Bitbucket HTTP ' + status + (status === 401 ? '. Проверьте логин и токен.' :
      status === 403 ? '. Нет доступа.' : status === 407 ? '. Проверьте авторизацию на прокси.' :
      status === 429 ? '. Повторите позже.' :
      status >= 300 && status < 400 ? '. Проверьте адрес сервера и настройки входа.' : '.'));
  }
}

async function read(response: Response, limit: number): Promise<string> {
  const reader = response.body?.getReader();
  if (!reader) return '';
  const decoder = new TextDecoder('utf-8', { fatal: true });
  let text = '';
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) return text + decoder.decode();
      limit -= value.byteLength;
      if (limit < 0) break;
      text += decoder.decode(value, { stream: true });
    }
  } catch {
    throw new Error('Не удалось прочитать ответ Bitbucket как текст UTF-8.');
  } finally {
    void reader.cancel().catch(() => {});
  }
  throw new Error('Ответ слишком большой. Откройте файл в Bitbucket.');
}

function location(anchor: Json | undefined, review: Review, diff?: Json): Partial<Note> {
  if (!anchor || !Object.keys(anchor).length) return {};
  const path = pathOf(anchor.path);
  const line = positive(anchor.line) ? anchor.line : undefined;
  const side = line && ['FROM', 'TO'].includes(anchor.fileType) ? anchor.fileType : undefined;
  const file = review.files.find(f => f.path === path);
  const from = anchor.fromHash || diff?.fromHash;
  const to = anchor.toHash || diff?.toHash;
  const outdated = !file || !!anchor.orphaned || !!(anchor.diffType && anchor.diffType !== 'EFFECTIVE') ||
    !!((line || from || to) && (from !== review.fromHash || to !== review.pull.sourceHash)) ||
    !!(diff?.fromHash && diff.fromHash !== from) || !!(diff?.toHash && diff.toHash !== to) ||
    !!(anchor.srcPath && pathOf(anchor.srcPath) !== file.oldPath) || (anchor.line != null && !line) ||
    !!(line && (!side || file.type === (side === 'FROM' ? 'ADD' : 'DELETE') ||
      !['CONTEXT', side === 'FROM' ? 'REMOVED' : 'ADDED'].includes(anchor.lineType)));
  return { path, line, side, stale: outdated };
}

// Activities repeat comments (including nested replies) on edits and deletions.
function discussions(activities: Json[], review: Review): Thread[] {
  const notes = new Map<number, Thread>();
  const deleted = new Set<number>();
  function visit(c: Json, parent?: number, event?: Json, depth = 0) {
    if (pending(c)) return;
    check(depth < 64 && positive(c.id));
    if (c.state === 'DELETED') deleted.add(c.id);
    const previous = notes.get(c.id);
    const parentId = c.parent?.id || c.parentId || parent || previous?.parentId;
    const pos = location(event?.commentAnchor || c.anchor, review, event?.diff);
    if (!previous || c.version > previous.version) {
      notes.set(c.id, {
        ...previous, id: c.id, version: c.version ?? 0, author: display(c.author), text: c.text || '',
        parentId, ...pos, resolved: c.threadResolved === true, replies: [],
        transitionable: Number.isSafeInteger(c.version) && typeof c.threadResolved === 'boolean' &&
          c.permittedOperations?.transitionable === true
      });
    } else {
      previous.parentId ??= parentId;
      if (!previous.path) Object.assign(previous, pos);
    }
    for (const child of c.comments || []) visit(child, c.id, undefined, depth + 1);
  }
  for (const event of activities) {
    if (!event.comment) continue;
    if (event.commentAction === 'DELETED') deleted.add(event.comment.id);
    visit(event.comment, undefined, event);
  }
  const roots: Thread[] = [];
  for (const note of [...notes.values()].sort((a, b) => a.id - b.id)) {
    let root = note;
    for (let depth = 0; root.parentId && notes.has(root.parentId); depth++) {
      check(depth < 64);
      root = notes.get(root.parentId)!;
    }
    if (deleted.has(note.id)) {
      if (root !== note) continue;
      note.text = 'Комментарий удалён';
      note.transitionable = false;
    }
    if (root === note) roots.push(note);
    else root.replies.push(note);
  }
  return roots.filter(t => !deleted.has(t.id) || t.replies.length);
}

export class Bitbucket implements BitbucketApi {
  private readonly base: string;
  private readonly pulls: string;
  private identified = false;
  private participant?: string;

  constructor(readonly connection: Connection, private readonly token: string, private readonly transport: Transport = fetch,
      private readonly session = { stop: new AbortController(), retryAt: 0 }) {
    const { base, project, repo, login } = connection;
    const url = new URL(base);
    check(url.protocol === 'https:' && url.hostname && !url.username && !url.password && !url.search && !url.hash &&
      !/[\\?#\x00-\x20]/.test(base), 'Укажите HTTPS-адрес Bitbucket без логина и параметров.');
    check(login.trim() && !/[:\r\n]/.test(login) && token.trim(), 'Укажите логин и токен Bitbucket.');
    this.base = url.href.replace(/\/+$/, '');
    this.pulls = repoPath(project, repo) + '/pull-requests';
  }
  dispose() { this.session.stop.abort(); }

  // Keep the account, TLS pin, rate limit and disconnect signal shared across repositories.
  forRepository(project: string, repo: string) {
    return new Bitbucket({ ...this.connection, project, repo }, this.token, this.transport, this.session);
  }

  private mine(user: Json | undefined) {
    return same(user?.name, this.connection.login) || same(user?.slug, this.connection.login);
  }

  private async request(path: string, method = 'GET', body?: Json, raw = false): Promise<any> {
    check(Date.now() >= this.session.retryAt, 'Достигнут лимит запросов Bitbucket. Повторите позже.');
    const response = await this.transport(this.base + path, {
      method, redirect: 'manual', signal: AbortSignal.any([this.session.stop.signal, AbortSignal.timeout(25000)]),
      headers: { Authorization: 'Basic ' + Buffer.from(this.connection.login + ':' + this.token).toString('base64'),
        Accept: raw ? '*/*' : 'application/json',
        ...(body && { 'Content-Type': 'application/json' }) },
      body: body && JSON.stringify(body)
    }).catch(error => { throw connectionError(error); });
    if (!response.ok) {
      void response.body?.cancel().catch(() => {});
      if (response.status === 429) this.session.retryAt = Date.now() + 1000 * (Number(response.headers.get('retry-after')) || 30);
      throw new StatusError(response.status);
    }
    const username = response.headers.get('x-ausername');
    if (response.status === 206 || response.headers.has('content-range') ||
        /^(text\/html|application\/xhtml)/i.test(response.headers.get('content-type') || '') ||
        same(response.headers.get('x-auserid'), 'anonymous') || same(username, 'anonymous') ||
        (username && !same(username, this.connection.login))) {
      void response.body?.cancel().catch(() => {});
      throw new Error('Bitbucket вернул неполный ответ или другой аккаунт. Проверьте авторизацию.');
    }
    if (username) this.identified = true;
    const text = await read(response, (raw ? 5 : 16) * 1024 * 1024);
    if (raw) return text;
    if (response.status === 204) return null;
    try { return JSON.parse(text); }
    catch { throw new Error('Bitbucket не вернул JSON. Проверьте адрес и авторизацию.'); }
  }

  async page(path: string, start: number, limit = 10): Promise<Json> {
    check(Number.isSafeInteger(start) && start >= 0 && start <= 2147483647);
    const page = await this.request(path + (path.includes('?') ? '&' : '?') + 'limit=' + limit + '&start=' + start);
    check(Array.isArray(page?.values) && page.values.length <= limit && typeof page.isLastPage === 'boolean' &&
      !page.truncated && (page.start === undefined || page.start === start) &&
      (page.size === undefined || page.size === page.values.length));
    if (page.isLastPage !== true)
      check(Number.isSafeInteger(page.nextPageStart) && page.nextPageStart > start && page.nextPageStart <= 2147483647);
    return page;
  }

  private async pages(path: string, inspect?: (page: Json) => void): Promise<Json[]> {
    let start = 0;
    const result: Json[] = [];
    for (let i = 0; i < 500; i++) {
      const page = await this.page(path, start, 50);
      inspect?.(page);
      for (const value of page.values) result.push(value);
      if (page.isLastPage === true) return result;
      start = page.nextPageStart;
    }
    throw new Error(invalid);
  }

  parsePull(data: Json, expected: Pick<Connection, 'project' | 'repo'> = this.connection): Pull {
    const { project, repo } = expected;
    const { id, title, description, state, fromRef, toRef, author, reviewers = [] } = data;
    const target = toRef?.repository;
    check(positive(id) && state && (data.version === undefined || Number.isSafeInteger(data.version) && data.version >= 0) &&
      commit(fromRef?.latestCommit) && commit(toRef?.latestCommit) &&
      same(target?.slug, repo) && same(target?.project?.key, project));
    const me = reviewers.find((r: Json) => this.mine(r.user));
    if (me?.user.slug && expected === this.connection) this.participant = me.user.slug;
    const status = me && (me.status || (me.approved ? 'APPROVED' : 'UNAPPROVED'));
    return {
      id, version: data.version, title, description, state, author: display(author?.user), own: this.mine(author?.user), draft: data.draft === true,
      sourceBranch: branch(fromRef), targetBranch: branch(toRef), sourceHash: fromRef.latestCommit, targetHash: toRef.latestCommit,
      sourceProject: fromRef.repository?.project?.key || project,
      sourceRepo: fromRef.repository?.slug || repo,
      status, awaiting: status === 'UNAPPROVED', reviewers: reviewers.map((r: Json) => display(r.user))
    };
  }

  async list() {
    const pulls = new Map<number, Pull>();
    for (const item of await this.pages(this.pulls + '?state=OPEN')) {
      const pull = this.parsePull(item);
      if (pull.state === 'OPEN') pulls.set(pull.id, pull);
    }
    return [...pulls.values()];
  }

  private async pull(id: number, previous?: Pull) {
    check(positive(id), 'Укажите номер PR.');
    const pull = this.parsePull(await this.request(this.pulls + '/' + id));
    check(pull.id === id);
    if (previous) check(pull.sourceHash === previous.sourceHash && pull.targetHash === previous.targetHash &&
      pull.state === previous.state && pull.draft === previous.draft && pull.sourceRepo === previous.sourceRepo &&
      pull.sourceProject === previous.sourceProject && pull.sourceBranch === previous.sourceBranch &&
      pull.targetBranch === previous.targetBranch && pull.own === previous.own && pull.author === previous.author, stale);
    return pull;
  }

  async checkRevision(previous: Pull) {
    const fresh = await this.pull(previous.id, previous);
    check(fresh.version === previous.version, stale);
  }

  async review(id: number, includeDrafts = true): Promise<Review> {
    const pull = await this.pull(id);
    const path = this.pulls + '/' + id;
    let fromHash = '';
    const changes = await this.pages(path + '/changes', page => {
      fromHash ||= page.fromHash;
      check(commit(fromHash) && fromHash === page.fromHash && page.toHash === pull.sourceHash, stale);
    });
    const files = changes.map(change => {
      const path = pathOf(change.path);
      const oldPath = pathOf(change.srcPath) || path;
      filePath(path);
      filePath(oldPath);
      return { path, oldPath, type: change.nodeType === 'SUBMODULE' ? 'SUBMODULE' : change.type };
    });
    check(new Set(files.map(f => f.path)).size === files.length);
    const review: Review = { pull, fromHash, files, threads: [], drafts: [], draftsAvailable: includeDrafts };
    review.threads = discussions(await this.pages(path + '/activities'), review);
    try { if (includeDrafts) review.drafts = await this.drafts(review); }
    catch (error) {
      if (error instanceof StatusError && ![403, 404].includes(error.status)) throw error;
      review.draftsAvailable = false;
    }
    review.pull = await this.pull(id, pull);
    check(review.pull.version === pull.version, stale);
    return review;
  }

  async drafts(review: Review) {
    // /review includes public parents of pending replies, even across pages.
    const drafts = new Map<number, Note>();
    const visit = (c: Json, parent?: number, inherited?: Json, depth = 0): boolean => {
      check(depth < 64 && positive(c.id) && (c.comments === undefined || Array.isArray(c.comments)), unavailable);
      const parentId = c.parent?.id ?? c.parentId ?? parent;
      const anchor = c.anchor || inherited || c.parent?.anchor;
      let found = pending(c);
      if (found) {
        check(this.mine(c.author) && Number.isSafeInteger(c.version) && c.version >= 0 && c.text?.trim() &&
          (!parent || parentId === parent) && (!c.reply || parentId) && parentId !== c.id &&
          (parentId === undefined || positive(parentId)) && (!c.anchored || anchor), unavailable);
        const note = { id: c.id, version: c.version, author: display(c.author), text: c.text, parentId, ...location(anchor, review) };
        check(!drafts.has(c.id) || JSON.stringify(drafts.get(c.id)) === JSON.stringify(note), unavailable);
        drafts.set(c.id, note);
      }
      for (const child of c.comments || []) found = visit(child, c.id, anchor, depth + 1) || found;
      return found;
    };
    for (const root of await this.pages(this.pulls + '/' + review.pull.id + '/review')) check(visit(root), unavailable);
    return [...drafts.values()].sort((a, b) => a.id - b.id);
  }

  async content(review: Review, file: FileChange, side: Side): Promise<string> {
    check(file.type !== 'SUBMODULE', 'Откройте подмодуль Git в Bitbucket.');
    const before = side === 'FROM';
    if (before ? file.type === 'ADD' || (file.type === 'COPY' && file.oldPath === file.path) : file.type === 'DELETE') return '';
    const { pull, fromHash } = review;
    const target = repoPath(this.connection.project, this.connection.repo);
    const repo = before ? target : repoPath(pull.sourceProject, pull.sourceRepo);
    const path = '/raw/' + filePath(before ? file.oldPath : file.path) + '?at=' + encodeURIComponent(before ? fromHash : pull.sourceHash);
    const raw = (base: string): Promise<string> => this.request(base + path, 'GET', undefined, true);
    const text = await raw(repo).catch(error => {
      if (repo !== target && error instanceof StatusError && [403, 404].includes(error.status)) return raw(target);
      throw error;
    });
    check(!text.includes('\0') && !text.startsWith('version https://git-lfs.github.com/spec/'),
      'Двоичный файл или указатель Git LFS. Откройте его в Bitbucket.');
    return text;
  }

  private async patch(review: Review, file: FileChange, input?: DraftInput) {
    const { pull, fromHash } = review;
    const query = file.oldPath === file.path ? '' : '?srcPath=' + encodeURIComponent(file.oldPath);
    const patch = await this.request(this.pulls + '/' + pull.id + '/diff/' + filePath(file.path) + query);
    check(patch.fromHash === fromHash && patch.toHash === pull.sourceHash, stale);
    const incomplete = 'Bitbucket вернул неполный дифф. Откройте его в браузере.';
    check(!patch.binary && !patch.truncated && patch.diffs?.length === 1, incomplete);
    const diff = patch.diffs[0];
    check(!diff.truncated && !diff.binary && Array.isArray(diff.hunks), incomplete);
    check((!diff.source || pathOf(diff.source) === file.oldPath) &&
      (!diff.destination || pathOf(diff.destination) === file.path) && (diff.source || diff.destination), stale);
    const output = ['--- ' + (diff.source ? 'a/' + file.oldPath : '/dev/null'), '+++ ' + (diff.destination ? 'b/' + file.path : '/dev/null')];
    let lineType: string | undefined;
    for (const hunk of diff.hunks) {
      check(!hunk.truncated && Array.isArray(hunk.segments), incomplete);
      const header = output.push('') - 1;
      let oldStart = 0, newStart = 0, oldCount = 0, newCount = 0;
      for (const part of hunk.segments) {
        const type = part.type;
        check(!part.truncated && ['CONTEXT', 'ADDED', 'REMOVED'].includes(type) && Array.isArray(part.lines), incomplete);
        for (const line of part.lines) {
          check(!line.truncated && typeof line.line === 'string', incomplete);
          if (type !== 'ADDED') {
            oldStart ||= line.source;
            check(positive(line.source) && line.source === oldStart + oldCount++, incomplete);
          }
          if (type !== 'REMOVED') {
            newStart ||= line.destination;
            check(positive(line.destination) && line.destination === newStart + newCount++, incomplete);
          }
          if (!input) {
            output.push((type === 'ADDED' ? '+' : type === 'REMOVED' ? '-' : ' ') + line.line);
            if (line.noNewline) output.push('\\ No newline at end of file');
          } else if (input.side === 'FROM' ? type !== 'ADDED' && input.line === line.source :
            type !== 'REMOVED' && input.line === line.destination) {
            check(!lineType, stale);
            lineType = type;
          }
        }
      }
      output[header] = '@@ -' + (oldStart || hunk.sourceLine || 0) + ',' + oldCount +
        ' +' + (newStart || hunk.destinationLine || 0) + ',' + newCount + ' @@';
    }
    return { text: output.join('\n'), lineType };
  }

  async diff(review: Review, file: FileChange) {
    const patch = await this.patch(review, file);
    await this.checkRevision(review.pull);
    return patch.text;
  }

  private async beforeWrite({ pull }: Review) {
    check(pull.state === 'OPEN', 'PR уже закрыт.');
    await this.checkRevision(pull);
    await this.verifyAccount();
  }

  async verifyAccount() {
    if (!this.identified) {
      const actual = await this.request('/plugins/servlet/applinks/whoami', 'GET', undefined, true);
      check(same(actual.trim(), this.connection.login) && !same(actual.trim(), 'anonymous'), 'Проверьте аккаунт Bitbucket.');
    }
  }

  // Never replay a mutation on ambiguous transport errors or failed read-back.
  private async write<T>(pull: Pull, method: 'PUT' | 'POST', path: string, body: Json,
      confirm: (result: any) => Promise<T>): Promise<T> {
    let result;
    try { result = await this.request(this.pulls + '/' + pull.id + path, method, body); }
    catch (error) {
      if (error instanceof StatusError && error.status >= 400 && error.status < 500) throw error;
      throw new Error(uncertain);
    }
    try { return await confirm(result); }
    catch { throw new Error(uncertain); }
  }

  async draft(review: Review, input: DraftInput) {
    const { pull, files, fromHash } = review;
    const { text, threadId, path, side, line } = input;
    check(review.draftsAvailable, unavailable);
    check(text.trim(), 'Введите текст комментария.');
    const body: Json = { state: 'PENDING', text };
    check(line === undefined ? side === undefined : positive(line) && (side === 'FROM' || side === 'TO') && path);
    if (threadId !== undefined) {
      const thread = review.threads.find(t => t.id === threadId);
      check(path === undefined && thread && !thread.resolved, stale);
      // Resolving or editing a thread can leave both PR commit hashes unchanged.
      const live = discussions(await this.pages(this.pulls + '/' + pull.id + '/activities'), review);
      check(live.some(t => t.id === threadId && !t.resolved && t.version === thread.version && t.text === thread.text), stale);
      body.parent = { id: threadId };
    } else if (path !== undefined) {
      const file = files.find(f => f.path === path);
      check(file, stale);
      const anchor: Json = { diffType: 'EFFECTIVE', path, fromHash, toHash: pull.sourceHash };
      if (file.oldPath !== path) anchor.srcPath = file.oldPath;
      if (line !== undefined) {
        const { lineType } = await this.patch(review, file, input);
        check(lineType, 'Выберите строку в изменённом фрагменте Bitbucket.');
        Object.assign(anchor, { line, fileType: side, lineType });
      }
      body.anchor = anchor;
    }
    await this.beforeWrite(review);
    return this.write(pull, 'POST', '/comments', body, async result => {
      check(positive(result?.id) && pending(result) && this.mine(result.author));
      const draft = (await this.drafts(review)).find(d => d.id === result.id);
      check(draft && draft.text === text && draft.parentId === threadId &&
        (threadId || (!draft.stale && draft.path === path && draft.side === side && draft.line === line)));
      return draft;
    });
  }

  async resolve(review: Review, thread: Thread, resolved: boolean) {
    check(thread.transitionable && thread.resolved !== resolved && review.threads.some(t =>
      t.id === thread.id && t.version === thread.version && t.transitionable && t.resolved !== resolved), stale);
    await this.beforeWrite(review);
    await this.write(review.pull, 'PUT', '/comments/' + thread.id, { version: thread.version, threadResolved: resolved },
      async result => check(result?.id === thread.id && result.threadResolved === resolved));
  }

  async submit(review: Review, decision: Decision) {
    const { pull, drafts } = review;
    const lastReviewedCommit = pull.sourceHash;
    const status = decision === 'COMMENTS' ? undefined : decision;
    check(status ? (status === 'APPROVED' || status === 'NEEDS_WORK') && pull.author && !pull.own && !pull.draft : drafts.length > 0,
      'Это решение недоступно для данного PR.');
    check(!drafts.length || review.draftsAvailable, unavailable);
    await this.beforeWrite(review);
    if (!drafts.length) {
      const user = segment(this.participant || this.connection.login);
      await this.write(pull, 'PUT', '/participants/' + user, { status, lastReviewedCommit }, async participant => {
        check(this.mine(participant.user) && participant.status === status &&
          (!participant.lastReviewedCommit || participant.lastReviewedCommit === lastReviewedCommit));
      });
      return;
    }
    // PUT /review publishes ALL private drafts including those written from a browser.
    check(JSON.stringify(await this.drafts(review)) === JSON.stringify(drafts),
      'Состав черновиков изменился. Обновите PR и проверьте список перед публикацией.');
    await this.write(pull, 'PUT', '/review', { lastReviewedCommit, participantStatus: status }, async receipt => {
      check(typeof receipt !== 'number' || receipt === drafts.length);
      check(!(await this.drafts(review)).length);
      const threads = discussions(await this.pages(this.pulls + '/' + pull.id + '/activities'), review);
      const published = threads.flatMap(t => [t, ...t.replies]);
      for (const d of drafts) {
        const note = published.find(n => n.id === d.id);
        check(note && note.text === d.text && note.parentId === d.parentId &&
          (d.parentId || (note.path === d.path && note.side === d.side && note.line === d.line && note.stale === d.stale)));
      }
      if (status) check((await this.pull(pull.id, pull)).status === status);
    });
  }
}
