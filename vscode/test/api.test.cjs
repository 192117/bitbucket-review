const test = require('node:test');
const assert = require('node:assert/strict');
const { Bitbucket } = require('../out/api.js');
const { Catalog } = require('../out/catalog.js');
const { callTool } = require('../out/tools.js');
const activities = require('../../shared/fixtures/activities.json');

const connection = { base: 'https://stash.example.test/bb/', project: 'DEV', repo: 'cart', login: 'alex' };
const me = { name: 'alex', slug: 'alex', displayName: 'Alex' };
const ref = (displayId, latestCommit, key) => ({ displayId, latestCommit, repository: { project: { key }, slug: 'cart' } });
const pull = {
  id: 42, version: 5, title: 'Change totals', state: 'OPEN', author: { user: { name: 'sam' } },
  fromRef: ref('feature', 'a'.repeat(40), '~alex'), toRef: ref('main', 'b'.repeat(40), 'DEV'),
  reviewers: [{ user: me, status: 'UNAPPROVED' }]
};
const page = (...values) => ({ values, isLastPage: true });
const path = 'src/cart.py', oldPath = 'src/old cart.py';
const hashes = { fromHash: 'c'.repeat(40), toHash: pull.fromRef.latestCommit };
const changes = { ...hashes, ...page({ type: 'MOVE', path: { toString: path }, srcPath: { toString: oldPath } }) };
const hunk = { sourceLine: 7, destinationLine: 7, sourceSpan: 1, destinationSpan: 2, segments: [
  { type: 'CONTEXT', lines: [{ line: 'total = 0', source: 7, destination: 7 }] },
  { type: 'ADDED', lines: [{ line: 'total += fee', source: 7, destination: 8 }] }
] };
const patch = { ...hashes, diffs: [{ source: oldPath, destination: path, hunks: [hunk] }] };
const anchor = { ...hashes, path, srcPath: oldPath, diffType: 'EFFECTIVE', fileType: 'TO', line: 8, lineType: 'ADDED' };
const draft = { id: 95, version: 0, author: me, state: 'PENDING', text: 'Missing tax?', anchor };
const overview = (review = page(), log = activities) => [pull, changes, log, review, pull];
const response = (data, status = 200) => new Response(typeof data === 'string' ? data : JSON.stringify(data),
  { status, headers: { 'X-AUSERNAME': 'alex' } });

function client(...queue) {
  const calls = [];
  const api = new Bitbucket(connection, 'secret', async (url, init) => {
    calls.push({ url, ...init, body: init.body && JSON.parse(init.body) });
    const data = queue.shift();
    if (data instanceof Error) throw data;
    return data instanceof Response ? data : response(data);
  });
  return { api, calls, writes: () => calls.filter(c => c.method !== 'GET') };
}

test('paginates by nextPageStart, pins merge base, separates public threads and nested private replies', async () => {
  const reply = { ...draft, id: 96, anchor: undefined, reply: true };
  const thread = { ...activities.values[2].comment, anchor, comments: [reply] };
  const { api, calls } = client({ values: [], isLastPage: false, nextPageStart: 75 }, page(pull),
    pull, changes, activities, { values: [draft], isLastPage: false, nextPageStart: 2 }, page(thread), pull);
  const [pr] = await api.list();
  assert.equal(pr.awaiting, true);
  assert.equal(pr.sourceBranch, 'feature');
  assert.equal(calls[0].url, connection.base + 'rest/api/1.0/projects/DEV/repos/cart/pull-requests?state=OPEN&limit=50&start=0');
  assert.equal(calls[0].headers.Authorization, 'Basic ' + Buffer.from('alex:secret').toString('base64'));
  assert.equal(calls[0].redirect, 'manual');
  assert.match(calls[1].url, /start=75$/);
  const review = await api.review(pr.id);
  assert.equal(review.fromHash, hashes.fromHash);
  assert.deepEqual(review.files, [{ path, oldPath, type: 'MOVE' }]);
  assert.deepEqual(review.threads.map(t => [t.id, t.resolved, t.line, t.replies.map(r => r.text)]), [[11, true, 8, ['Updated.']]]);
  assert.deepEqual(review.drafts.map(d => [d.id, d.parentId, d.line, d.side]), [[95, undefined, 8, 'TO'], [96, 11, 8, 'TO']]);
});

test('reads renamed file from merge base and fork, falls back on 404 and renders numbered hunks', async () => {
  const { api, calls } = client(...overview(), 'before', response({}, 404), 'after', patch, pull);
  const review = await api.review(42), file = review.files[0];
  assert.equal(await api.content(review, file, 'FROM'), 'before');
  assert.ok(calls.at(-1).url.endsWith('DEV/repos/cart/raw/src/old%20cart.py?at=' + hashes.fromHash));
  assert.equal(await api.content(review, file, 'TO'), 'after');
  assert.ok(calls.at(-2).url.endsWith('~alex/repos/cart/raw/src/cart.py?at=' + hashes.toHash));
  assert.ok(calls.at(-1).url.endsWith('DEV/repos/cart/raw/src/cart.py?at=' + hashes.toHash));
  assert.equal(await api.diff(review, file), '--- a/src/old cart.py\n+++ b/src/cart.py\n@@ -7,1 +7,2 @@\n total = 0\n+total += fee');
  assert.ok(calls.at(-2).url.endsWith('/42/diff/src/cart.py?srcPath=src%2Fold%20cart.py'));
});

test('never pins a line from a different revision or a conflicting event to the current file', async () => {
  const at = { ...anchor, fromHash: undefined, toHash: undefined };
  const log = page(
    { comment: { id: 1 }, commentAnchor: at },
    { comment: { id: 2 }, commentAnchor: at, diff: hashes },
    { comment: { id: 3 }, commentAnchor: anchor, diff: { ...hashes, toHash: 'old' } },
    { comment: { id: 4 }, commentAnchor: { ...anchor, fileType: 'FROM' } }
  );
  const { api } = client(...overview(page(), log));
  assert.deepEqual((await api.review(42)).threads.map(t => t.stale), [true, false, true, true]);
});

test('posts only a pending line comment and confirms it in /review', async () => {
  const { api, writes } = client(...overview(), patch, pull, draft, page(draft));
  const result = await api.draft(await api.review(42), { text: draft.text, path, line: 8, side: 'TO' });
  assert.equal(result.id, draft.id);
  assert.deepEqual(writes().map(c => [c.method, c.body]), [['POST', { state: 'PENDING', text: draft.text, anchor }]]);
});

test('creates a pending reply and confirms the versioned thread transition', async () => {
  const comment = { id: 11, version: 2, text: 'Check the total', threadResolved: false, permittedOperations: { transitionable: true } };
  const reply = { ...draft, anchor: undefined, parent: { id: 11 } };
  const { api, writes } = client(...overview(page(), page({ comment })), page({ comment }), pull, reply, page(reply),
    pull, { id: 11, threadResolved: true });
  const review = await api.review(42);
  assert.equal((await api.draft(review, { text: reply.text, threadId: 11 })).parentId, 11);
  await api.resolve(review, review.threads[0], true);
  assert.deepEqual(writes().map(c => c.body), [
    { state: 'PENDING', text: reply.text, parent: { id: 11 } }, { version: 2, threadResolved: true }
  ]);
});

test('rejects invalid anchors, truncated patch, changed target and malformed private pages before writing', async () => {
  const input = { text: 'test', path, side: 'TO', line: 8 };
  const { api, writes } = client(...overview(), patch, { ...patch, truncated: true }, patch,
    { ...pull, toRef: ref('main', 'd'.repeat(40), 'DEV') });
  const review = await api.review(42);
  await assert.rejects(api.draft(review, { ...input, side: 'FROM' }), /строку/);
  await assert.rejects(api.draft(review, input), /неполный дифф/);
  await assert.rejects(api.draft(review, input), /изменился/);
  assert.deepEqual(writes(), []);
  for (const bad of [response({}, 403), page({ ...draft, author: { name: 'someone' } }),
    { values: [draft], isLastPage: false, nextPageStart: 0 }]) {
    const session = client(...overview(bad));
    const pr = await session.api.review(42);
    assert.equal(pr.draftsAvailable, false);
    assert.equal(pr.threads.length, 1);
    await assert.rejects(session.api.draft(pr, input), /черновики/);
    assert.deepEqual(session.writes(), []);
  }
});

test('guards all-drafts publication and verifies receipt and reviewer status', async () => {
  const published = { comment: { ...draft, state: 'OPEN' } };
  const approved = { ...pull, reviewers: [{ user: me, status: 'APPROVED' }] };
  const { api, writes } = client(...overview(page(draft)), pull, page({ ...draft, version: 1 }),
    pull, page(draft), 1, page(), page(published), approved);
  const review = await api.review(42);
  await assert.rejects(api.submit(review, 'COMMENTS'), /Состав/);
  assert.deepEqual(writes(), []);
  await api.submit(review, 'APPROVED');
  assert.deepEqual(writes().map(c => c.body), [{ lastReviewedCommit: hashes.toHash, participantStatus: 'APPROVED' }]);
  assert.ok(writes()[0].url.endsWith('/42/review'));
});

test('with no drafts, a decision targets only the participant, never /review', async () => {
  const participant = { ...me, slug: 'alex-1' };
  const current = { ...pull, reviewers: [{ user: participant }] };
  const { api, writes } = client(...overview(), current, { user: participant, status: 'NEEDS_WORK' });
  await api.submit(await api.review(42), 'NEEDS_WORK');
  assert.ok(writes()[0].url.endsWith('/42/participants/alex-1'));
  assert.deepEqual(writes()[0].body, { lastReviewedCommit: hashes.toHash, status: 'NEEDS_WORK' });
});

test('rejects login pages and partial or binary responses in raw content', async () => {
  const { api } = client(...overview(), new Response('<html>', { headers: { 'content-type': 'text/html' } }),
    response('partial', 206), response('binary\0data'));
  const review = await api.review(42);
  for (const reason of [/авторизацию/, /неполный/, /Двоичный/]) {
    await assert.rejects(api.content(review, review.files[0], 'TO'), reason);
  }
});

test('refuses insecure servers and redirects, never replays an uncertain write or leaks transport errors', async () => {
  assert.throws(() => new Bitbucket({ ...connection, base: 'http://example.test' }, 'secret'), /HTTPS/);
  await assert.rejects(client(response({}, 302)).api.list(), /302/);
  const { api, writes } = client(...overview(), pull, new Error('secret'));
  await assert.rejects(api.draft(await api.review(42), { text: 'question' }), /не подтверждён/);
  assert.equal(writes().length, 1);
});

const other = { ...pull, description: 'API migration', toRef: {
  ...pull.toRef, repository: { project: { key: 'OPS' }, slug: 'service' } } };
const target = { project: 'OPS', repository: 'service', id: other.id };

function agent(api, scope, access = 'read') {
  const catalog = new Catalog(api, scope);
  const selected = { project: 'DEV', repo: 'cart', pull, reviewId: 'selected' };
  const session = {
    catalog, access: () => access, current: () => selected, list: () => [pull],
    diff: (r, file) => catalog.client(r).diff(r, file),
    draft: (r, input) => catalog.client(r).draft(r, input)
  };
  const call = (name, args = {}) => callTool(session, name, args);
  async function value(name, args) {
    const result = await call(name, args);
    assert.ok(result && !result.isError, JSON.stringify(result));
    return JSON.parse(result.content[0].text);
  }
  return { session, call, value };
}

test('MCP defaults to the connected repo and enforces project scope on both catalog and editor tools', async () => {
  const { api, calls } = client();
  const local = agent(api, 'current');
  assert.deepEqual((await local.value('bb_list_projects')).items, [{ project: 'DEV', name: 'DEV' }]);
  assert.equal((await local.value('bb_list_repositories')).items[0].repository, 'cart');
  assert.ok((await local.call('bb_get_pull_request', target)).isError);
  const { call } = agent(api, ['OPS']);
  for (const [name, args] of [['bb_get_current_pr'], ['bb_list_pull_requests'], ['bb_open_pull_request', { id: 42 }],
    ['bb_get_pr_diff', { reviewId: 'selected' }], ['bb_list_repositories', { project: 'DEV' }],
    ['bb_search_pull_requests'], ['bb_search_pull_requests', { repository: 'service' }]])
    assert.ok((await call(name, args)).isError);
  const all = agent(api, 'all');
  for (const invalid of [{ project: '..' }, { project: 'https://other.invalid' }, { repository: '%2F' },
    { repository: 'a/b' }, { id: -1 }, { base: 'https://other.invalid' }])
    assert.ok((await all.call('bb_get_pull_request', { ...target, ...invalid })).isError);
  assert.deepEqual(calls, []);
});

test('MCP filters one server page at a time by exact target and follows sparse dashboard cursors', async () => {
  const { api, calls } = client(page({ key: 'OPS', name: 'Operations' }, { key: 'DEV' }),
    page(other.toRef.repository, pull.toRef.repository),
    { values: [pull, { ...other, draft: true }], isLastPage: false, nextPageStart: 71 },
    page(other, { ...other, reviewers: [{ user: me, status: 'APPROVED' }] }),
    page({ ...other, author: { user: me } }, pull), page(other), page({ ...other, state: 'MERGED' }, pull));
  const { value } = agent(api, ['ops']);
  assert.deepEqual((await value('bb_list_projects', { query: 'oper' })).items, [{ project: 'OPS', name: 'Operations' }]);
  assert.deepEqual((await value('bb_list_repositories')).items, [{ project: 'OPS', repository: 'service', name: 'service' }]);
  const search = args => value('bb_search_pull_requests', args);
  const filter = 'AWAITING_MY_REVIEW';
  const first = await search({ filter });
  assert.deepEqual(first, { items: [], offset: 0, nextOffset: 71 });
  const { items } = await search({ filter, offset: first.nextOffset, query: 'api MIGRATION' });
  assert.equal(items.length, 1);
  assert.equal(items[0].repository, 'service');
  assert.equal(items[0].reviewId, undefined);
  assert.equal((await search({ filter: 'MINE', query: '#42' })).items.length, 1);
  assert.equal((await search({ filter: 'PARTICIPATING', project: 'OPS', query: 'FEATURE' })).items.length, 1);
  assert.equal((await search({ project: 'OPS', repository: 'service', state: 'MERGED' })).items.length, 1);
  assert.equal(calls.length, 7);
  assert.match(calls[3].url, /dashboard\/pull-requests.*role=REVIEWER.*start=71$/);
  assert.match(calls[4].url, /dashboard\/pull-requests.*role=AUTHOR/);
  assert.match(calls[5].url, /dashboard\/pull-requests/);
  assert.match(calls[6].url, /projects\/OPS\/repos\/service\/pull-requests.*state=MERGED/);
});

test('MCP rejects invalid cursors, wrong targets, expired access and stale background snapshots', async () => {
  const { api, writes } = client({ values: [], isLastPage: false, nextPageStart: 2 },
    { values: [], isLastPage: false, nextPageStart: 2 ** 31 }, pull,
    other, changes, activities, page(), other, { ...other, version: 6 }, page({ key: 'OPS' }));
  const { session, call, value } = agent(api, 'all', 'drafts');
  assert.ok((await call('bb_list_projects', { offset: 2 })).isError);
  assert.ok((await call('bb_list_projects')).isError);
  assert.ok((await call('bb_get_pull_request', target)).isError);
  const { reviewId } = await value('bb_get_pull_request', target);
  assert.ok((await call('bb_create_draft_comment', { reviewId, text: 'stale' })).isError);
  assert.ok((await agent(api, 'all').call('bb_get_pr_diff', { reviewId })).isError);
  assert.deepEqual(writes(), []);
  const pending = call('bb_list_projects');
  session.access = () => undefined;
  assert.ok((await pending).isError);
});

test('MCP rejects a different dashboard user even when Bitbucket omits the identity header', async () => {
  const { api, calls } = client(new Response(JSON.stringify(page(other))), new Response('someone-else'));
  const { call } = agent(api, 'all');
  const result = await call('bb_search_pull_requests', { filter: 'PARTICIPATING' });
  assert.ok(result.isError);
  assert.doesNotMatch(JSON.stringify(result), /secret|someone-else|service/);
  assert.ok(calls[1].url.endsWith('/plugins/servlet/applinks/whoami'));
});

test('MCP reads background diffs and threads without requesting drafts or changing the editor selection', async () => {
  const { api, calls } = client(other, changes, activities, other, other, other, patch, other,
    other, changes, activities, other);
  const { value, call, session } = agent(api, 'all');
  const pr = await value('bb_get_pull_request', target);
  assert.equal(pr.canDraft, false);
  assert.equal(pr.canRequestPublication, false);
  const args = { reviewId: pr.reviewId };
  assert.equal((await value('bb_get_pr_diff', args)).items[0].path, path);
  assert.equal((await value('bb_list_threads', args)).items[0].threadId, 11);
  assert.match((await value('bb_get_file_diff', { ...args, path })).text, /total \+= fee/);
  assert.ok((await call('bb_open_file_diff', { ...args, path })).isError);
  assert.ok((await call('bb_get_file_diff', { ...args, path: '../secret' })).isError);
  assert.notEqual((await value('bb_get_pull_request', target)).reviewId, pr.reviewId);
  assert.ok((await call('bb_get_pr_diff', args)).isError);
  assert.equal(session.current().reviewId, 'selected');
  assert.ok(calls.every(c => c.method === 'GET' && !c.url.includes('/review') && c.url.includes('/OPS/repos/service/')));
});

test('MCP refuses stale replies when a thread changed but the PR revision did not', async () => {
  const root = { id: 11, version: 1, text: 'Question' };
  for (const comment of [{ ...root, threadResolved: true }, { ...root, version: 2 }]) {
    const { api, calls, writes } = client(other, changes, page({ comment: root }), page(), other, page({ comment }));
    const { value, call } = agent(api, 'all', 'drafts');
    const { reviewId } = await value('bb_get_pull_request', target);
    const response = await call('bb_create_draft_reply', { reviewId, threadId: 11, text: 'My reply' });
    assert.ok(response.isError);
    assert.ok(calls.at(-1).url.includes('/pull-requests/42/activities?'));
    assert.equal(writes().length, 0);
  }
});

test('MCP drafts and publication requests use the right repository even with the same numeric PR selected', async () => {
  const reply = { ...draft, anchor: undefined, parent: { id: 11 } };
  const { api, writes } = client(other, changes, page({ comment: { id: 11, text: 'Question' } }), page(), other,
    page(draft), other, page({ comment: { id: 11, text: 'Question' } }), other, reply, page(reply));
  const { session, value } = agent(api, ['OPS'], 'publish');
  const { reviewId, canDraft, canRequestPublication } = await value('bb_get_pull_request', target);
  assert.ok(canDraft && canRequestPublication);
  assert.equal((await value('bb_list_drafts', { reviewId })).items[0].text, draft.text);
  await value('bb_create_draft_reply', { reviewId, threadId: 11, text: draft.text });
  let confirmation;
  session.submit = async (r, decision) => { confirmation = [r.project, r.repo, r.pull.id, decision]; return false; };
  assert.equal((await value('bb_submit_review', { reviewId, decision: 'COMMENTS' })).status, 'cancelled');
  assert.deepEqual(confirmation, ['OPS', 'service', 42, 'COMMENTS']);
  assert.equal(writes().length, 1);
  assert.ok(writes()[0].url.endsWith('/projects/OPS/repos/service/pull-requests/42/comments'));
  assert.equal(writes()[0].body.state, 'PENDING');
  assert.equal(session.current().reviewId, 'selected');
});
