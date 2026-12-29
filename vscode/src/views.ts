import * as v from 'vscode';
import type { Current, FileChange, Note, Pull, Thread } from './model';
import { counts, folders, location } from './review';

export class Row extends v.TreeItem {
  children?: Row[];
  file?: FileChange;
  thread?: Thread;
  constructor(label: string, icon: string, command?: string, arg?: unknown, color?: string) {
    super(label);
    this.iconPath = new v.ThemeIcon(icon, color ? new v.ThemeColor(color) : undefined);
    if (command) this.command = { command, title: label, arguments: [arg] };
  }
}

class Tree {
  private roots: Row[] = [];
  private changed = new v.EventEmitter<void>();
  readonly view: v.TreeView<Row>;
  constructor(id: string, ctx: v.ExtensionContext) {
    this.view = v.window.createTreeView<Row>('bbr.' + id, { treeDataProvider: {
      onDidChangeTreeData: this.changed.event,
      getChildren: row => row ? row.children : this.roots, getTreeItem: row => row
    }});
    ctx.subscriptions.push(this.changed, this.view);
  }
  set(rows: Row[], description = '', message = '') {
    this.view.description = description;
    this.view.message = message || undefined;
    this.roots = rows;
    this.changed.fire();
  }
}

function fileRows(review: Current, files: FileChange[], badges = counts(review), prefix = ''): Row[] {
  const { dirs, leaves } = folders(files, prefix);
  const rows = dirs.map(([dir, group]) => {
    const row = new Row(dir.slice(prefix.length, -1), 'folder');
    row.id = 'dir:' + dir;
    row.collapsibleState = v.TreeItemCollapsibleState.Expanded;
    row.children = fileRows(review, group, badges, dir);
    return row;
  });
  for (const file of leaves) {
    const {path, type, oldPath} = file;
    const viewed = review.viewed.has(path);
    const added = type === 'ADD', deleted = type === 'DELETE';
    const icon = viewed ? 'pass' : added ? 'diff-added' : deleted ? 'diff-removed' : oldPath !== path ? 'diff-renamed' : 'diff-modified';
    const color = viewed ? 'disabledForeground' : 'gitDecoration.' + (added ? 'added' : deleted ? 'deleted' : 'modified') + 'ResourceForeground';
    const row = new Row(path.slice(prefix.length), icon, 'bbr.diff', file, color);
    row.id = 'file:' + path;
    row.file = file;
    row.contextValue = viewed ? 'bbrRead' : 'bbrFile';
    const { drafts, active } = badges.get(path) ?? { drafts: 0, active: 0 };
    row.description = [drafts ? '✎ ' + drafts : '', active ? '● ' + active : ''].filter(Boolean).join('  ');
    row.tooltip = (oldPath !== path ? oldPath + ' → ' : '') + path + ' · ' + type +
      '\nОткрытых обсуждений — ' + active + ' · Черновиков — ' + drafts;
    rows.push(row);
  }
  return rows;
}

function discussion(review: Current, note: Note, draft: boolean, thread?: Thread) {
  const row = new Row(note.text.replace(/\s+/g,' '), draft ? 'edit' : thread?.resolved ? 'pass' : 'comment',
    'bbr.discussion', note, draft ? 'editorWarning.foreground' : thread?.resolved ? 'disabledForeground' : undefined);
  row.description = (draft ? 'Черновик' : note.author) + (note.stale ? ' · устарело' : '');
  row.tooltip = row.description + ' · ' + location(review, note) + '\n' + note.text;
  row.thread = thread;
  if (thread?.replies.length) {
    row.children = thread.replies.map(r => discussion(review, r, false));
    row.collapsibleState = v.TreeItemCollapsibleState.Collapsed;
  }
  return row;
}

export const filters = ['Все открытые', 'Ждут моего ревью', 'Мои PR'];
export class Views {
  private pulls: Tree;
  private changes: Tree;
  private notes: Tree;
  filter = 0;
  hidden = false;
  constructor(ctx: v.ExtensionContext) {
    this.pulls = new Tree('pulls', ctx);
    this.changes = new Tree('files', ctx);
    this.notes = new Tree('notes', ctx);
  }
  list(pulls: Pull[], repo?: string, current?: Current) {
    const rows = pulls.filter(p => this.filter === 1 ? p.awaiting && !p.draft : this.filter === 2 ? p.own : true).map(p => {
      const row = new Row('#' + p.id + '  ' + p.title, p.draft ? 'git-pull-request-draft' : 'git-pull-request',
        'bbr.select', p, p.id === current?.pull.id ? 'textLink.foreground' : undefined);
      row.id = String(p.id);
      row.description = p.author;
      row.tooltip = p.title + '\n' + p.sourceBranch + ' → ' + p.targetBranch + '\n' + p.author +
        (p.reviewers?.length ? '\nРевью — ' + p.reviewers.join(', ') : '') + (p.description ? '\n\n' + p.description : '');
      return row;
    });
    this.pulls.set(rows, repo ? (this.filter ? filters[this.filter] : repo) + ' · ' + rows.length : '',
      repo && !rows.length ? 'Нет открытых PR по этому фильтру.' : '');
  }
  review(current: Current | undefined, write: boolean) {
    if (!current) {
      this.changes.set([]);
      this.notes.set([]);
      return;
    }
    const {files, viewed, pull, threads, drafts} = current;
    const visible = files.filter(f => !this.hidden || !viewed.has(f.path));
    this.changes.set(fileRows(current, visible), '#' + pull.id + ' · ' + viewed.size + '/' + files.length,
      pull.sourceBranch + ' → ' + pull.targetBranch + (!visible.length ? (files.length ? '\nВсё просмотрено.' : '\nНет изменений.') : ''));
    const rows = drafts.map(d => discussion(current, d, true));
    for (const t of threads) {
      const row = discussion(current, t, false, t);
      if (write && t.transitionable) row.contextValue = t.resolved ? 'bbrResolved' : 'bbrOpen';
      rows.push(row);
    }
    this.notes.set(rows, (write ? 'Запись' : 'Чтение') + (drafts.length ? ' · ✎ ' + drafts.length : ''),
      !current.draftsAvailable ? 'Черновики недоступны. Проверьте права в Bitbucket.' :
        rows.length ? '' : 'Обсуждений пока нет.');
  }
}
