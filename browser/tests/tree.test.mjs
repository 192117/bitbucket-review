import test from 'node:test';
import assert from 'node:assert/strict';
import { fire, installDOM } from './dom.mjs';

globalThis.BBR = {};
await import('../src/ui.js');
await import('../src/tree.js');

const files = [
  {path: 'src/handlers/orders/service.py', type: 'MODIFY', count: 2},
  {path: 'src/handlers/orders/заказ #1.py', oldPath: 'legacy/Old.py', type: 'MOVE', viewed: true},
  {path: 'src/handlers/payments/service.py', type: 'ADD'},
  {path: 'docs/<img>.md', type: 'DELETE'},
];

function setup() {
  const {body} = installDOM();
  const calls = [];
  const tree = BBRTree.create(body, {
    onSelect: path => calls.push(path), onClose: () => calls.push('close'), onReset: () => calls.push('reset')
  });
  tree.update(files, files[0].path, files.length);
  const get = selector => body.querySelector(selector);
  const key = (el, key) => fire(el, 'keydown', { key });
  return {tree, calls, get, key, paths: () => body.querySelectorAll('[data-path]').map(e => e.dataset.path)};
}

test('compressed paths, statuses, collapse and active file reveal', () => {
  const {get, tree, paths} = setup();
  assert.equal(get('[data-folder]').dataset.folder,'src/handlers');
  assert.equal(get('.bt-discussions').textContent,'2');
  assert.equal(get('.bt-viewed').dataset.path, files[1].path);
  assert.equal(get('img'),null);
  assert.deepEqual(paths(),files.map(f=>f.path));
  get('[aria-label="Свернуть папки"]').click();
  assert.deepEqual(paths(),[]);
  tree.activate(files[2].path);
  assert.deepEqual(paths(),[files[2].path]);
  assert.equal(get('[aria-selected=true]').dataset.path,files[2].path);
  get('[aria-label="Список"]').click();
  assert.deepEqual(paths(),files.map(f=>f.path));
  assert.equal(get('.bt-directory').textContent,'src/handlers/orders');
  tree.destroy();
  assert.equal(get('.bb-tree'),null);
});

test('search by old and new names, Enter, Escape, external filters and reset', () => {
  const {tree, get, calls, key, paths} = setup();
  tree.focus();
  const input=get('input[type=search]');
  assert.equal(document.activeElement,input);
  input.value='legacy/OLD';
  fire(input,'input');
  assert.deepEqual(paths(),[files[1].path]);
  key(input,'Enter');
  assert.deepEqual(calls,[files[1].path]);
  input.value='SERVICE';
  fire(input,'input');
  assert.deepEqual(paths(),[files[0].path,files[2].path]);
  key(input,'Escape');
  assert.equal(paths().length,4);
  tree.update([],null,4);
  get('.bt-reset').click();
  get('[aria-label="Закрыть дерево"]').click();
  assert.deepEqual(calls,[files[1].path,'reset','close']);
});

test('keyboard cursor is distinct from active selection; click follows nested SVG', () => {
  const {get, key, calls} = setup();
  const body=get('[role=tree]');
  const pointed = () => get('#' + body.getAttribute('aria-activedescendant'));
  body.focus();
  for (const k of ['Home','ArrowRight','ArrowRight','ArrowDown']) key(body, k);
  assert.equal(pointed().dataset.path,files[1].path);
  assert.equal(get('[aria-selected=true]').dataset.path,files[0].path);
  key(body,'Enter');
  key(body,'ArrowLeft');
  key(body,'ArrowLeft');
  assert.equal(pointed().getAttribute('aria-expanded'),'false');
  key(body,'End');
  pointed().querySelector('path').click();
  assert.deepEqual(calls,[files[1].path,files[3].path]);
});

test('112 files, direct jump and updates preserve the current file and path query', () => {
  const {tree, get, calls, paths} = setup();
  const batch = Array.from({length:112}, (_, n) => ({path:'a/b/file'+(n+1)+'.py', type:'MODIFY'}));
  tree.update(batch, batch[0].path);
  assert.equal(new Set(paths()).size,112);
  const target = batch[89].path;
  get('[data-path="' + target + '"]').click();
  assert.deepEqual(calls,[target]);
  tree.activate(target);
  const field = get('input');
  field.value = 'FILE90';
  fire(field,'input');
  batch[89].count = 3;
  tree.update(batch,target);
  assert.deepEqual(paths(),[target]);
  assert.equal(get('[aria-selected=true]').dataset.path,target);
  assert.equal(get('.bt-discussions').textContent,'3');
});
