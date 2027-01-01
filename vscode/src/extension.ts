import * as v from 'vscode';
import { randomUUID } from 'node:crypto';
import { Agents } from './agent';
import { Bitbucket } from './api';
import type { Catalog } from './catalog';
import { Diffs } from './diffs';
import type { AgentSession, Connection, Current, Decision, DraftInput, FileChange, Note, Pull } from './model';
import { anchor, location, repository } from './review';
import { inspectCertificate, pinnedTransport, UntrustedCertificate } from './transport';
import { filters, Row, Views } from './views';

const set = (key: string, value: boolean) => v.commands.executeCommand('setContext', 'bbr.' + key, value);
const decisions = { COMMENTS: 'Отправить комментарии', APPROVED: 'Одобрить', NEEDS_WORK: 'Запросить изменения' };
const stale = 'Откройте актуальный PR в Bitbucket Review.';
type Account = Connection & { secret: string; certificate?: string };
function warn(error: unknown) {
  void v.window.showErrorMessage('Bitbucket Review · ' + (error instanceof Error ? error.message : 'Операция не выполнена.'));
}

export function activate(ctx: v.ExtensionContext) {
  const ui = new Views(ctx);
  const agents = new Agents(ctx);
  const diffs = new Diffs(ctx, (r,f,s) => client(r).content(r,f,s));
  let account = ctx.workspaceState.get<Account>('account');
  let api: Bitbucket | undefined;
  let pulls: Pull[] = [];
  let current: Current | undefined;
  let write = false;
  let busy = false;

  function client(review?: Current) {
    if (!api || (review && current !== review)) throw new Error(stale);
    return api;
  }
  function selected() {
    if (!current) throw new Error(stale);
    return current;
  }
  function editable(review: Current, catalog?: Catalog) {
    if (!write || review.pull.state !== 'OPEN') throw new Error('Для записи в открытый PR нажмите щит в панели обсуждений.');
    if (catalog) {
      if (agents.catalog !== catalog || !v.workspace.isTrusted || !agents.access || agents.access === 'read') throw new Error(stale);
      if (review !== current) return catalog.client(review);
    }
    return client(review);
  }
  function render() {
    const writable = write && current?.pull.state === 'OPEN';
    void set('connected', !!api);
    void set('selected', !!current);
    void set('writable', writable);
    void set('hidden', ui.hidden);
    ui.list(pulls, api && account?.repo, current);
    ui.review(current, writable);
    diffs.render(current, writable);
  }

  // Serialise context changes with writes, including the publication dialog.
  async function exclusive<T>(fn: () => Promise<T>): Promise<T> {
    if (busy) throw new Error('Дождитесь завершения текущей операции.');
    busy = true;
    try { return await fn(); } finally { busy = false; }
  }
  function command(id: string, fn: (...args: any[]) => unknown) {
    ctx.subscriptions.push(v.commands.registerCommand('bbr.' + id,
      (...args) => exclusive(async () => fn(...args)).catch(warn)));
  }
  const progress = <T>(fn: () => Promise<T>) => v.window.withProgress(
    { location: { viewId: 'bbr.pulls' }, title: 'Bitbucket Review' }, fn);

  function clear() {
    agents.stop();
    api?.dispose();
    api = current = undefined;
    pulls = [];
    write = ui.hidden = false;
    ui.filter = 0;
  }
  ctx.subscriptions.push({ dispose: () => api?.dispose() });

  async function attach(next: Account, token: string, save: boolean) {
    const candidate = new Bitbucket(next, token, next.certificate ? pinnedTransport(next.base, next.certificate) : undefined);
    let list: Pull[];
    try {
      list = await progress(() => candidate.list());
      if (save) {
        await ctx.secrets.store(next.secret, token);
        await ctx.workspaceState.update('account', next);
      }
    } catch (e) {
      candidate.dispose();
      if (save) await ctx.secrets.delete(next.secret);
      throw e;
    }
    const previous = account;
    clear();
    api = candidate;
    pulls = list;
    account = next;
    render();
    if (save && previous) await ctx.secrets.delete(previous.secret);
  }

  command('connect', async () => {
    if (!v.workspace.workspaceFolders?.length || !v.workspace.isTrusted)
      throw new Error('Откройте доверенную папку для подключения Bitbucket.');
    const input = (step: number, options: v.InputBoxOptions) => v.window.showInputBox({
      title: 'Подключить Bitbucket · ' + step + '/3', ignoreFocusOut: true, ...options
    });
    const address = await input(1, { prompt: 'Ссылка на репозиторий или PR',
      placeHolder: 'https://bitbucket.example.com/projects/TEAM/repos/service',
      validateInput: value => { try { repository(value); } catch (e) { return (e as Error).message; } } });
    if (!address) return;
    const {id,...repo} = repository(address);
    const login = (await input(2, {prompt: 'Логин · ' + repo.base, value: account?.login}))?.trim();
    if (!login) return;
    const token = (await input(3, {prompt: 'Личный HTTP-токен для ' + login + ' · ' + repo.base, password: true}))?.trim();
    if (!token) return;
    const next = {...repo, login, secret: 'token.' + randomUUID()};
    try {
      await attach(next, token, true);
    } catch (error) {
      if (!(error instanceof UntrustedCertificate)) throw error;
      const cert = await progress(() => inspectCertificate(repo.base));
      const approved = await v.window.showWarningMessage('Неизвестный сертификат · ' + new URL(repo.base).host, {
        modal: true, detail: 'Сверьте отпечаток SHA-256 с администратором Bitbucket.\n\n' + cert.fingerprint256 +
          '\n\nДействует до ' + cert.validTo + '. Доверие сохранится только для этого подключения.'
      }, { title: 'Отмена', isCloseAffordance: true }, { title: 'Отпечаток совпадает' });
      if (!approved || approved.isCloseAffordance) return;
      await attach({...next, certificate: cert.toString()}, token, true);
    }
    await v.commands.executeCommand('workbench.view.extension.bitbucketReview');
    if (id) await open(id);
  });
  command('disconnect', async () => {
    if (!account || !await v.window.showWarningMessage('Отключить ' + account.repo + ' и удалить сохранённый токен?',
      {modal: true}, 'Отключить')) return;
    clear();
    render();
    await ctx.secrets.delete(account.secret);
    await ctx.workspaceState.update('account', undefined);
    await ctx.workspaceState.update('viewed', undefined);
    account = undefined;
  });

  function revision(r: Current) {
    return [account?.secret, r.pull.id, r.fromHash, r.pull.sourceHash].join(':');
  }
  async function open(id: number) {
    const review = await progress(() => client().review(id));
    const next: Current = {...review, project: account!.project, repo: account!.repo,
      reviewId: randomUUID(), viewed: new Set() };
    const seen = ctx.workspaceState.get<Record<string,string[]>>('viewed', {})[revision(next)] ?? [];
    const paths = new Set(next.files.map(f => f.path));
    next.viewed = new Set(seen.filter(p => paths.has(p)));
    current = next;
    render();
    return next;
  }
  command('select', async (pull: Pull) => {
    if (!pulls.includes(pull)) throw new Error(stale);
    if (current?.pull.id !== pull.id) await open(pull.id);
  });
  command('refresh', async () => {
    pulls = await progress(() => client().list());
    render();
    if (current) await open(current.pull.id);
  });
  command('filter', async () => {
    const pick = await v.window.showQuickPick(filters, {title:'Пул-реквесты'});
    if (pick) { ui.filter = filters.indexOf(pick); render(); }
  });
  command('link', () => {
    const {project,repo,pull} = selected();
    return v.env.openExternal(v.Uri.parse(account!.base + '/projects/' + encodeURIComponent(project) +
      '/repos/' + encodeURIComponent(repo) + '/pull-requests/' + pull.id + '/overview'));
  });

  function checked(file?: FileChange) {
    const review = selected();
    if (!file || !review.files.includes(file)) throw new Error(stale);
    return { review, file };
  }
  async function mark(row: Row, viewed: boolean) {
    const { file, review } = checked(row.file);
    if (viewed) review.viewed.add(file.path); else review.viewed.delete(file.path);
    const entries = ctx.workspaceState.get<Record<string,string[]>>('viewed', {});
    const key = revision(review);
    delete entries[key];
    entries[key] = [...review.viewed];
    await ctx.workspaceState.update('viewed', Object.fromEntries(Object.entries(entries).slice(-50)));
    render();
  }
  command('viewed', row => mark(row, true));
  command('unviewed', row => mark(row, false));
  command('hideViewed', () => { ui.hidden = true; render(); });
  command('showViewed', () => { ui.hidden = false; render(); });
  command('diff', file => diffs.show(checked(file).review, file));
  command('all', () => {
    const r = selected();
    return diffs.all(r, r.files.filter(f => !ui.hidden || !r.viewed.has(f.path)));
  });

  async function draft(review: Current, input: DraftInput, catalog?: Catalog) {
    const saved = await editable(review, catalog).draft(review, input);
    review.drafts.push(saved);
    review.drafts.sort((a,b) => a.id - b.id);
    if (review === current) render();
    v.window.setStatusBarMessage('$(check) Черновик сохранён в Bitbucket · ' + review.project + '/' + review.repo + ' #' + review.pull.id, 3500);
    return saved;
  }
  async function compose(input: Omit<DraftInput,'text'>) {
    const r = selected();
    editable(r);
    const text = await v.window.showInputBox({title:'Черновик · PR #' + r.pull.id, prompt: input.path || 'Комментарий',
      ignoreFocusOut: true, validateInput: text => text.trim() ? undefined : 'Введите текст'});
    if (text) await draft(r, {...input, text});
  }
  command('general', () => compose({}));
  command('fileDraft', row => compose({ path: checked(row?.file).file.path }));
  command('draftLine', () => {
    const editor = v.window.activeTextEditor;
    const match = editor && diffs.lookup(editor.document.uri);
    if (!editor || !match) throw new Error(stale);
    return compose({ path: match.file.path, side: match.side, line: editor.selection.active.line + 1 });
  });
  command('inline', async ({thread, text}: v.CommentReply) => {
    const match = diffs.lookup(thread.uri);
    const parent = diffs.parent(thread);
    if (!match || !thread.range || (!parent && thread.comments.length)) throw new Error(stale);
    await draft(match.review, parent ? {threadId: parent.id, text} :
      {path: match.file.path, side: match.side, line: thread.range.end.line + 1, text});
    if (!parent) thread.dispose();
  });
  command('cancel', ({thread}: v.CommentReply) => { if (!thread.comments.length) thread.dispose(); });
  command('discussion', async (note: Note) => {
    const r = selected();
    const parent = r.threads.find(t => t === note || t.replies.includes(note));
    if (!parent && !r.drafts.includes(note)) throw new Error(stale);
    const pos = anchor(r, parent || note);
    if (pos) await diffs.show(r, pos.file, parent || note);
    if (pos?.line) return;
    const reply = parent && !parent.resolved && write && r.draftsAvailable;
    const choice = await v.window.showInformationMessage(note.author + ' · ' + location(r, note),
      {modal: true, detail: note.text}, ...(reply ? ['Ответить'] : []));
    if (choice && parent) await compose({threadId:parent.id});
  });
  async function resolve(item: Row | v.CommentThread, resolved: boolean) {
    const thread = item instanceof Row ? item.thread : diffs.parent(item);
    const r = selected();
    if (!thread || !r.threads.includes(thread)) throw new Error(stale);
    const action = resolved ? 'Закрыть' : 'Открыть снова';
    if (!await v.window.showInformationMessage(action + ' обсуждение в Bitbucket?',
      {modal: true, detail: thread.text}, action)) return;
    await editable(r).resolve(r, thread, resolved);
    await open(r.pull.id);
  }
  command('resolve', item => resolve(item, true));
  command('reopen', item => resolve(item, false));

  command('write', async () => {
    client();
    if (!write && !await v.window.showWarningMessage('Разрешить запись в ' + account!.repo + '?',
      {modal: true, detail: 'До закрытия окна можно будет сохранять черновики, менять состояние обсуждений и отправлять ревью. Доступ MCP включается отдельно.'},
      'Разрешить')) return;
    write = !write;
    if (!write && agents.access !== 'read') agents.stop();
    render();
    v.window.setStatusBarMessage(write ? '$(unlock) Запись разрешена' : '$(lock) Только чтение', 4000);
  });

  async function submit(r: Current, decision: Decision, catalog?: Catalog) {
    const api = editable(r, catalog);
    if (catalog && agents.access !== 'publish') throw new Error(stale);
    if (!r.draftsAvailable) throw new Error('Проверьте черновики в Bitbucket перед отправкой.');
    if (r !== current) {
      await api.checkRevision(r.pull);
      r.drafts = await api.drafts(r);
    }
    const {pull, drafts} = r;
    if (decision === 'COMMENTS' ? !drafts.length : !pull.author || pull.own || pull.draft)
      throw new Error('Это решение недоступно для данного PR.');
    const title = decisions[decision];
    const target = r.project + '/' + r.repo + ' · PR #' + pull.id;
    const confirmed = await v.window.showWarningMessage((catalog ? 'Запрос MCP · ' : '') + title + ' для ' + target + '?',
      {modal: true, detail: account!.login + ' · ' + account!.base + '\n' + pull.title + '\n' + pull.sourceBranch + ' → ' + pull.targetBranch +
        '\nБудут опубликованы все черновики (' + drafts.length + ').\n' +
        drafts.map(d => location(r, d) + ' · ' + d.text).join('\n')}, title);
    if (!confirmed || (catalog && agents.access !== 'publish')) return false;
    await editable(r, catalog).submit(r, decision);
    void v.window.showInformationMessage('Ревью отправлено · ' + target);
    if (r !== current) {
      catalog!.forget(r.reviewId);
      return true;
    }
    current = undefined;
    render();
    try { await open(pull.id); } catch (e) { warn(e); }
    return true;
  }
  command('submit', async () => {
    const r = selected();
    editable(r);
    const options = (Object.keys(decisions) as Decision[])
      .filter(key => key === 'COMMENTS' ? r.drafts.length : !r.pull.own && !r.pull.draft)
      .map(key => ({label:decisions[key], key}));
    if (!options.length) throw new Error('Сначала сохраните черновик.');
    const pick = await v.window.showQuickPick(options, { title: 'Отправить ревью · PR #' + r.pull.id });
    if (pick) await submit(r, pick.key);
  });

  const session = (catalog: Catalog): AgentSession => ({
    catalog,
    access: () => agents.catalog === catalog && v.workspace.isTrusted ? agents.access : undefined,
    list: () => pulls,
    current: () => current,
    open: id => exclusive(() => open(id)),
    diff: (r, file) => (r === current ? client(r) : catalog.client(r)).diff(r, file),
    show: (r, file) => exclusive(() => { client(r); return diffs.show(r, file); }),
    draft: (r, input) => exclusive(() => draft(r, input, catalog)),
    submit: (r, decision) => exclusive(() => submit(r, decision, catalog))
  });
  command('agent', () => agents.configure(client(), write, session));

  if (account && v.workspace.isTrusted) {
    void exclusive(async () => {
      await set('loading', true);
      try {
        const token = await ctx.secrets.get(account!.secret);
        if (token) await attach(account!, token, false);
      } finally { await set('loading', false); }
    }).catch(warn);
  }
}
