import { Refused, summary } from './catalog';
import type { Access, AgentSession, Decision, Note, Side } from './model';

const string = { type: 'string', minLength: 1 };
const id = { type: 'integer', minimum: 1 };
const key = { ...string, maxLength: 256 };
const fields = {
  reviewId: string, id, threadId: id, line: id, path: string,
  project: { ...key, maxLength: 128 }, repository: key, query: { ...string, maxLength: 512 },
  state: { type: 'string', enum: ['OPEN', 'MERGED', 'DECLINED'] },
  side: { type: 'string', enum: ['FROM', 'TO'] },
  filter: { type: 'string', enum: ['ALL', 'MINE', 'AWAITING_MY_REVIEW'] },
  text: { ...string, maxLength: 10000 },
  decision: { type: 'string', enum: ['COMMENTS', 'APPROVED', 'NEEDS_WORK'] },
  offset: { type: 'integer', minimum: 0 },
  unviewedOnly: { type: 'boolean' }, unresolvedOnly: { type: 'boolean' }
};

type Field = keyof typeof fields;
type Args = { reviewId: string; id: number; threadId: number; line?: number; path: string;
  project: string; repository: string; query?: string; state?: 'OPEN' | 'MERGED' | 'DECLINED';
  filter?: 'ALL' | 'MINE' | 'AWAITING_MY_REVIEW' | 'PARTICIPATING';
  side?: Side; text: string; decision: Decision; offset?: number; unviewedOnly?: boolean; unresolvedOnly?: boolean };

function tool(name: string, description: string, required: Field[], optional: Field[] = [], readOnlyHint = true) {
  const properties = Object.fromEntries([...required, ...optional].map(key => [key, fields[key]]));
  if (name === 'bb_search_pull_requests') properties.filter = { type: 'string', enum: [...fields.filter.enum, 'PARTICIPATING'] };
  return { name, description, inputSchema: { type: 'object', additionalProperties: false, properties, required },
    annotations: { readOnlyHint } };
}

const read = [
  tool('bb_list_projects', 'List project keys in scope. Follow nextOffset even if items is empty.', [], ['query', 'offset']),
  tool('bb_list_repositories', 'List repository slugs in scope, optionally by project key. Follow nextOffset even if items is empty.',
    [], ['project', 'query', 'offset']),
  tool('bb_search_pull_requests', 'Find PRs by #id, title, description or branch. Defaults to ALL and OPEN. For ALL, specify project and repository outside the connected-repository scope. Follow nextOffset even if items is empty.',
    [], ['project', 'repository', 'query', 'filter', 'state', 'offset']),
  tool('bb_get_pull_request', 'Read a PR by project key, repository slug and id without changing the editor selection. Use the returned reviewId for subsequent calls.',
    ['project', 'repository', 'id']),
  tool('bb_list_pull_requests', 'List open PRs loaded in the editor. Use id to open one.', [], ['offset', 'filter']),
  tool('bb_open_pull_request', 'Open a loaded PR in the editor by numeric id.', ['id'], [], false),
  tool('bb_get_current_pr', 'Get the selected PR. Use its opaque reviewId for subsequent calls.', []),
  tool('bb_get_pr_diff', 'List changed files and viewed marks.', ['reviewId'], ['offset', 'unviewedOnly']),
  tool('bb_get_file_diff', 'Read a unified patch for a path from bb_get_pr_diff. FROM is old, TO is new. Follow nextOffset to concatenate text.',
    ['reviewId', 'path'], ['offset']),
  tool('bb_open_file_diff', 'Show a changed file for the selected editor PR only.', ['reviewId', 'path'], [], false),
  tool('bb_list_threads', 'List published comments and replies. Use threadId to reply.',
    ['reviewId'], ['offset', 'path', 'unresolvedOnly'])
];
const drafts = [
  tool('bb_list_drafts', 'List your private Bitbucket drafts.', ['reviewId'], ['offset']),
  tool('bb_create_draft_comment', 'Save a private PR comment, file comment (path), or line comment (path, side, one-based line from the diff).',
    ['reviewId', 'text'], ['path', 'side', 'line'], false),
  tool('bb_create_draft_reply', 'Save a private reply to an open thread.', ['reviewId', 'threadId', 'text'], [], false)
];
const publish = tool('bb_submit_review', 'Request publication of the review and all drafts. Requires confirmation in the editor.',
  ['reviewId', 'decision'], [], false);

export function toolsFor(access: Access | undefined) {
  switch (access) {
    case 'read': return read;
    case 'drafts': return [...read, ...drafts];
    case 'publish': return [...read, ...drafts, publish];
    default: return [];
  }
}

function valid(schema: ReturnType<typeof tool>['inputSchema'], args: unknown): args is Args {
  if (!args || typeof args !== 'object' || Array.isArray(args)) return false;
  return schema.required.every(k => Object.hasOwn(args, k)) && Object.entries(args).every(([key, value]) => {
    if (!Object.hasOwn(schema.properties, key)) return false;
    const field = schema.properties[key];
    if ('minimum' in field) return Number.isSafeInteger(value) && value >= field.minimum;
    if ('enum' in field) return field.enum.includes(value);
    if (field.type === 'boolean') return typeof value === 'boolean';
    return typeof value === 'string' && !!value.trim() && (!('maxLength' in field) || value.length <= field.maxLength);
  });
}

function cursor(offset: number, end: number, total: number) {
  if (offset > total) throw new Refused('Offset exceeds the result size.');
  return { offset, total, nextOffset: end < total ? end : undefined };
}

function page<T>(items: T[], offset: number) {
  const part: T[] = [];
  let room = 24000;
  for (const item of items.slice(offset, offset + 50)) {
    room -= JSON.stringify(item).length;
    if (room < 0 && part.length) break;
    part.push(item);
  }
  return { ...cursor(offset, offset + part.length, items.length), items: part };
}

function comment({ id, version, text, path, line, side, parentId, stale }: Note) {
  return { id, version, text, path, line, side, parentId, stale };
}

async function invoke(session: AgentSession, name: string, args: Args) {
  const { offset = 0, path, line, side, text, threadId } = args;
  const { catalog } = session;
  if (name === 'bb_list_projects' || name === 'bb_list_repositories' || name === 'bb_search_pull_requests')
    return catalog.list(name, args);
  if (!catalog.includesCurrent && ['bb_list_pull_requests', 'bb_open_pull_request', 'bb_get_current_pr'].includes(name))
    throw new Refused('The connected repository is outside this MCP scope. Use bb_list_repositories.');
  if (name === 'bb_list_pull_requests') {
    const pulls = session.list().filter(p => args.filter === 'MINE' ? p.own :
      args.filter === 'AWAITING_MY_REVIEW' ? p.awaiting && !p.draft : true);
    return page(pulls.map(summary), offset);
  }
  if (name === 'bb_open_pull_request') {
    if (!session.list().some(p => p.id === args.id)) throw new Refused('List the loaded PRs first.');
    const opened = await session.open(args.id);
    return { status: 'opened', reviewId: opened.reviewId };
  }
  const selected = catalog.includesCurrent ? session.current() : undefined;
  const review = name === 'bb_get_pull_request'
    ? await catalog.load(args.project, args.repository, args.id, session.access() !== 'read')
    : name === 'bb_get_current_pr' || selected?.reviewId === args.reviewId ? selected : catalog.find(args.reviewId);
  if (!review) throw new Refused('Call bb_get_current_pr or bb_get_pull_request for a fresh reviewId.');
  const background = review !== selected;
  if (background && name === 'bb_open_file_diff') throw new Refused('Use bb_get_file_diff for a background PR.');
  let visibleDrafts = review.drafts;
  if (background && ['bb_get_pr_diff', 'bb_list_threads', 'bb_list_drafts'].includes(name)) {
    const api = catalog.client(review);
    if (name === 'bb_list_drafts' && review.draftsAvailable) visibleDrafts = await api.drafts(review);
    await api.checkRevision(review.pull);
    if (catalog.find(review.reviewId) !== review) throw new Refused('Review changed. Call bb_get_pull_request again.');
  }

  const { pull, files, threads, viewed, draftsAvailable } = review;
  const file = path ? files.find(f => f.path === path) : undefined;
  if (path && (!file || /[:\\\0]/.test(path) || path.split('/').some(s => !s || s === '.' || s === '..' || s.toLowerCase() === '.git')))
    throw new Refused('Use a changed repository path from bb_get_pr_diff.');

  switch (name) {
    case 'bb_get_pull_request':
    case 'bb_get_current_pr':
      return { ...summary(pull), reviewId: review.reviewId, project: review.project, repository: review.repo,
        description: pull.description, reviewers: pull.reviewers, from: review.fromHash, to: pull.sourceHash,
        fileCount: files.length, threadCount: threads.length, localActionsEnabled: !background,
        canDraft: session.access() !== 'read' && draftsAvailable && pull.state === 'OPEN',
        canRequestPublication: session.access() === 'publish' && draftsAvailable && pull.state === 'OPEN' };
    case 'bb_get_pr_diff':
      return page(files.filter(f => !args.unviewedOnly || !viewed.has(f.path))
        .map(({ path, oldPath, type }) => ({ path, oldPath, type, viewed: viewed.has(path) })), offset);
    case 'bb_list_threads':
      return page(threads.filter(t => (!path || t.path === path) && (!args.unresolvedOnly || !t.resolved))
        .flatMap(t => [t, ...t.replies].map(n => ({ ...comment(n), author: n.author, threadId: t.id, resolved: t.resolved }))), offset);
    case 'bb_get_file_diff': {
      const diff = await session.diff(review, file!);
      if ((background ? catalog.find(review.reviewId) : session.current()) !== review)
        throw new Refused('Review changed. Call bb_get_current_pr or bb_get_pull_request again.');
      let end = Math.min(offset + 16000, diff.length);
      if (end < diff.length && /[\uDC00-\uDFFF]/.test(diff[end])) end--;
      return { ...cursor(offset, end, diff.length), path, text: diff.slice(offset, end) };
    }
    case 'bb_open_file_diff':
      await session.show(review, file!);
      return { status: 'opened' };
    case 'bb_list_drafts':
      if (!draftsAvailable) throw new Refused('Private drafts unavailable.');
      return page(visibleDrafts.map(comment), offset);
  }

  if (pull.state !== 'OPEN') throw new Refused('The pull request is closed.');
  if (name === 'bb_submit_review')
    return { status: await session.submit(review, args.decision) ? 'submitted' : 'cancelled' };
  if (name !== 'bb_create_draft_comment' && name !== 'bb_create_draft_reply') throw new Refused('Unknown tool.');
  if (!draftsAvailable) throw new Refused('Private drafts unavailable.');
  if (name === 'bb_create_draft_reply' && !threads.some(t => t.id === threadId && !t.resolved))
    throw new Refused('Select an open discussion from bb_list_threads.');
  if ((side || line) && !(path && side && line)) throw new Refused('Line comments require path, side and line.');
  const saved = await session.draft(review, { text, path, line, side, threadId });
  return { status: 'draft_saved', id: saved.id };
}

export async function callTool(session: AgentSession, name: string, args: unknown) {
  const access = session.access();
  const def = toolsFor(access).find(t => t.name === name);
  if (!def) return undefined;
  try {
    if (!valid(def.inputSchema, args)) throw new Refused('Invalid tool arguments. Check tools/list.');
    const result = await invoke(session, name, args);
    if (session.access() !== access) throw new Refused('MCP access has changed.');
    return { content: [{ type: 'text', text: JSON.stringify(result) }] };
  } catch (e) {
    // Network errors may include credentials, server URLs or local paths.
    const text = e instanceof Refused ? e.message : 'Operation not confirmed. Check the editor before retrying.';
    return { isError: true, content: [{ type: 'text', text }] };
  }
}
