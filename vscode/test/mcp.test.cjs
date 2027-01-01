const test = require('node:test');
const assert = require('node:assert/strict');
const { request } = require('node:http');
const { startMcp } = require('../out/mcp.js');

async function client(t) {
  const calls = [];
  const review = {
    reviewId: 'snapshot-7', project: 'TEST', repo: 'app', fromHash: 'abc', token: 'private-token',
    pull: { id: 7, state: 'OPEN', title: 'Update', sourceBranch: 'feature', targetBranch: 'main', login: 'private-login' },
    files: [{ path: 'index.ts', type: 'MODIFY' }, { path: 'done.ts', type: 'ADD' }],
    viewed: new Set(['done.ts']),
    threads: [{ id: 8, path: 'index.ts', resolved: false, text: 'Public', replies: [{ id: 9, text: 'Reply' }] }],
    draftsAvailable: true, drafts: [{ id: 33, text: 'private-draft' }]
  };
  const session = {
    catalog: { includesCurrent: true, find: () => undefined },
    access: () => 'read', list: () => [review.pull], current: () => review,
    open: async id => { calls.push(id); return review; },
    diff: async () => 'a'.repeat(15999) + '💬',
    show: async (_, file) => calls.push(file),
    draft: async (_, input) => { calls.push(input); return { id: 34 }; },
    submit: async (_, decision) => { calls.push(decision); return false; }
  };
  const server = await startMcp(session);
  t.after(() => server.dispose());
  let id = 0;
  function post(body, headers = {}, method = 'POST') {
    return new Promise((resolve, reject) => {
      const req = request(server.url, { method, headers: {
        Authorization: 'Bearer ' + server.token, 'Content-Type': 'application/json',
        Accept: 'application/json, text/event-stream', ...headers
      } }, res => {
        let data = '';
        res.setEncoding('utf8');
        res.on('data', chunk => { data += chunk; });
        res.on('end', () => resolve({ status: res.statusCode, data }));
      });
      req.on('error', reject);
      req.end(JSON.stringify(body));
    });
  }
  async function rpc(method, params = {}) {
    const message = { jsonrpc: '2.0', id: ++id, method, params };
    const { status, data } = await post(message);
    assert.equal(status, 200);
    const response = JSON.parse(data);
    assert.equal(response.id, message.id);
    assert.equal(response.jsonrpc, '2.0');
    return response;
  }
  const call = (name, args) => rpc('tools/call', { name, arguments: args });
  async function value(name, args) {
    const { result } = await call(name, args);
    assert.ok(result && !result.isError, JSON.stringify(result));
    return JSON.parse(result.content[0].text);
  }
  return { server, session, review, calls, post, rpc, call, value };
}

test('loopback Streamable HTTP handshake, bearer isolation, notifications and shutdown', async t => {
  const { server, post, rpc, session } = await client(t);
  assert.match(server.url, /^http:\/\/127\.0\.0\.1:\d+\/mcp$/);
  assert.equal((await post({}, { Authorization: '' })).status, 401);
  assert.equal((await post({}, { Authorization: 'Bearer ' + 'x'.repeat(server.token.length) })).status, 401);
  assert.equal((await post({}, { Origin: 'null' })).status, 403);
  assert.equal((await post({}, { Host: 'outside.example' })).status, 403);
  assert.equal((await post({}, { 'MCP-Protocol-Version': 'invalid' })).status, 400);
  assert.equal((await post({}, {}, 'GET')).status, 405);
  const init = await rpc('initialize', { protocolVersion: '2025-06-18', capabilities: {}, clientInfo: { name: 'test', version: '1' } });
  assert.equal(init.result.protocolVersion, '2025-06-18');
  assert.deepEqual(init.result.capabilities, { tools: {} });
  assert.deepEqual(await post({ jsonrpc: '2.0', method: 'notifications/initialized' }), { status: 202, data: '' });
  assert.deepEqual((await rpc('ping')).result, {});
  assert.equal((await rpc('unknown')).error.code, -32601);
  session.access = () => undefined;
  assert.equal((await post({})).status, 403);
  server.dispose();
  await assert.rejects(post({}));
});

test('read-only tools expose the active PR and published data, never credentials or drafts', async t => {
  const { review, calls, rpc, value, call, session } = await client(t);
  const { reviewId } = review;
  const tools = (await rpc('tools/list')).result.tools;
  assert.equal(tools.length, 11);
  assert.ok(tools.every(tool => !tool.name.includes('draft') && tool.inputSchema.additionalProperties === false));
  const list = await value('bb_list_pull_requests');
  assert.equal(list.items[0].id, 7);
  assert.equal((await call('bb_open_pull_request', { id: 99 })).result.isError, true);
  await value('bb_open_pull_request', { id: 7 });
  const pr = await value('bb_get_current_pr');
  assert.equal(pr.fileCount, 2);
  assert.equal(pr.canDraft, false);
  assert.equal(pr.reviewId, reviewId);
  const changes = await value('bb_get_pr_diff', { reviewId, unviewedOnly: true });
  assert.deepEqual(changes.items, [{ path: 'index.ts', type: 'MODIFY', viewed: false }]);
  const threads = await value('bb_list_threads', { reviewId, unresolvedOnly: true });
  assert.deepEqual(threads.items.map(c => [c.threadId, c.text]), [[8, 'Public'], [8, 'Reply']]);
  assert.doesNotMatch(JSON.stringify({ list, pr, changes, threads }), /private-/);
  assert.equal((await call('bb_list_drafts', { reviewId })).error.code, -32602);
  assert.equal((await call('bb_create_draft_comment', { reviewId, text: 'test' })).error.code, -32602);
  const file = { reviewId, path: 'index.ts' };
  const first = await value('bb_get_file_diff', file);
  const last = await value('bb_get_file_diff', { ...file, offset: first.nextOffset });
  assert.equal(first.text + last.text, await session.diff());
  assert.equal(last.nextOffset, undefined);
  assert.equal((await call('bb_open_file_diff', { reviewId, path: '../index.ts' })).result.isError, true);
  await value('bb_open_file_diff', file);
  assert.deepEqual(calls, [7, review.files[0]]);
  session.diff = async () => { throw Error('private-token'); };
  assert.doesNotMatch(JSON.stringify(await call('bb_get_file_diff', file)), /private-token/);
  session.diff = async () => { session.current = () => undefined; return 'stale'; };
  assert.equal((await call('bb_get_file_diff', file)).result.isError, true);
});

test('writes need explicit access, matching review, valid location and publication confirmation', async t => {
  const { review, calls, post, rpc, value, call, session } = await client(t);
  const { reviewId } = review;
  session.access = () => 'drafts';
  const save = 'bb_create_draft_comment';
  const args = { reviewId, text: 'test' };
  assert.equal((await rpc('tools/list')).result.tools.length, 14);
  assert.equal((await value('bb_list_drafts', { reviewId })).items[0].text, 'private-draft');
  const submit = { reviewId, decision: 'COMMENTS' };
  assert.equal((await call('bb_submit_review', submit)).error.code, -32602);
  await post({ jsonrpc: '2.0', method: 'tools/call', params: { name: save, arguments: args } });
  for (const invalid of [{ text: ' ' }, { reviewId: 'stale' }, { path: 'missing' }, { path: 'index.ts', line: 4 },
    { side: 'TO', line: 1 }, { line: -1 }, { threadId: 8 }, { text: false }, { text: 'a'.repeat(10001) }])
    assert.equal((await call(save, { ...args, ...invalid })).result.isError, true);
  assert.equal((await call('bb_create_draft_reply', { ...args, threadId: 9 })).result.isError, true);
  assert.deepEqual(calls, []);
  assert.equal((await value(save, { ...args, path: 'index.ts', side: 'TO', line: 1 })).id, 34);
  assert.equal(calls[0].line, 1);
  await value('bb_create_draft_reply', { ...args, threadId: 8 });
  assert.equal(calls[1].threadId, 8);
  session.access = () => 'publish';
  assert.equal((await rpc('tools/list')).result.tools.length, 15);
  assert.equal((await value('bb_submit_review', submit)).status, 'cancelled');
  assert.equal(calls[2], 'COMMENTS');
  review.pull.state = 'MERGED';
  assert.equal((await call(save, args)).result.isError, true);
  assert.equal(calls.length, 3);
});
