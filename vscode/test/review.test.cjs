const test = require('node:test');
const assert = require('node:assert/strict');
const { repository, folders, anchor, counts, location } = require('../out/review');

test('Bitbucket links keep the context path, never inline credentials or query parameters', () => {
  const base = 'https://bb.example:8443/git';
  const repo = { base, project: 'BB', repo: 'one' };
  assert.deepEqual(repository(base + '/projects/BB/repos/one/pull-requests/12/diff?x=3#t'), { ...repo, id: 12 });
  assert.deepEqual(repository(base + '/scm/BB/one.git'), { ...repo, id: undefined });
  for (const path of ['http://bb/scm/BB/one','https://me:secret@bb/scm/BB/one','https://bb/scm/BB/%2f','https://bb/']) {
    assert.throws(() => repository(path));
  }
});

test('draft replies count on their parent file and show the actual location on submit', () => {
  const drafts = [{ id: 8, parentId: 5 }, { id: 9, parentId: 6 }, { id: 10, path: 'index.ts', line: 2 }];
  const review = { drafts, threads: [{ id: 5, path: 'index.ts', line: 4, side: 'TO', replies: [{ id: 6 }] }] };
  assert.deepEqual(counts(review).get('index.ts'), { active: 1, drafts: 3 });
  assert.equal(location(review, drafts[0]), 'index.ts:4');
  assert.equal(location(review, drafts[1]), 'index.ts:4');
  assert.equal(drafts[0].path, undefined);
  review.threads[0].stale = true;
  assert.deepEqual(counts(review).get('index.ts'), { active: 0, drafts: 1 });
});

test('tree respects folder boundaries and stale threads have no active line', () => {
  const files = ['src/a','src2/b','src/api/c','LICENSE'].map(path => ({ path }));
  const tree = folders(files);
  assert.deepEqual(tree.dirs.map(([name,group]) => [name,group.length]), [['src/',2], ['src2/',1]]);
  assert.deepEqual(tree.leaves, [files[3]]);
  const review = { files, threads: [{ id: 5, path: 'src/a', side: 'FROM', line: 42 }] };
  assert.deepEqual(anchor(review, { parentId:5 }), { file: files[0], side:'FROM', line:42 });
  review.threads[0].stale = true;
  assert.equal(anchor(review, { parentId:5 }), undefined);
});
