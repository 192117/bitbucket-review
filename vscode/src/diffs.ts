import * as v from 'vscode';
import type { Current, FileChange, Note, Side, Thread } from './model';
import { anchor, position } from './review';

function uri(review: Current, file: FileChange, side: Side) {
  // The multi-diff editor recognises renames by comparing the resource paths.
  return v.Uri.from({ scheme: 'bbreview', authority: review.reviewId,
    path: '/' + (side === 'FROM' ? file.oldPath : file.path), query: side + '=' + encodeURIComponent(file.path) });
}

function comment(note: Note, draft = false): v.Comment {
  return { body: note.text, mode: v.CommentMode.Preview, author: { name: note.author },
    label: draft ? 'Черновик' : undefined };
}

export class Diffs {
  private review?: Current;
  private comments = v.comments.createCommentController('bbr', 'Bitbucket Review');
  private inline = new Map<number, v.CommentThread>();
  private parents = new Map<v.CommentThread, Thread>();
  private ranges: v.CommentingRangeProvider = {
    provideCommentingRanges: doc => this.lookup(doc.uri) ? [new v.Range(0, 0, doc.lineCount - 1, 0)] : []
  };

  constructor(ctx: v.ExtensionContext, content: (r: Current, f: FileChange, s: Side) => Promise<string>) {
    ctx.subscriptions.push(this.comments, v.workspace.registerTextDocumentContentProvider('bbreview', {
      provideTextDocumentContent: resource => {
        const match = this.lookup(resource);
        if (!match) throw new Error('Откройте файл заново из списка изменений текущего PR.');
        return content(match.review, match.file, match.side);
      }
    }));
  }

  lookup(resource: v.Uri) {
    const review = this.review;
    if (!review || resource.scheme !== 'bbreview' || review.reviewId !== resource.authority) return;
    const side = resource.query.startsWith('FROM=') ? 'FROM' : 'TO';
    const file = review.files.find(f => resource.query === side + '=' + encodeURIComponent(f.path));
    if (file && uri(review, file, side).path !== resource.path) return;
    if (file) return { review, file, side } as const;
  }

  parent(thread: v.CommentThread) { return this.parents.get(thread); }

  render(review: Current | undefined, write: boolean) {
    if (review !== this.review) {
      this.inline.forEach(thread => thread.dispose());
      this.inline.clear();
      this.parents.clear();
      this.review = review;
    }
    this.comments.commentingRangeProvider = write && review?.draftsAvailable ? this.ranges : undefined;
    if (!review) return;
    const pending = new Map<number, v.Comment[]>();
    for (const draft of review.drafts) {
      if (!draft.parentId) continue;
      const id = position(review, draft).id;
      if (!pending.has(id)) pending.set(id, []);
      pending.get(id)!.push(comment(draft, true));
    }
    const attach = (n: Note, thread?: Thread) => {
      const match = anchor(review, n);
      if (!match?.line) return;
      const line = match.line - 1;
      const messages = [comment(n, !thread)];
      if (thread) {
        messages.push(...thread.replies.map(r => comment(r)));
        messages.push(...(pending.get(n.id) ?? []));
      }
      let item = this.inline.get(n.id);
      if (!item) {
        item = this.comments.createCommentThread(uri(review, match.file, match.side), new v.Range(line, 0, line, 0), messages);
        this.inline.set(n.id, item);
        item.collapsibleState = v.CommentThreadCollapsibleState.Collapsed;
      } else if (item.comments.length !== messages.length) item.comments = messages;
      item.canReply = !!thread && !thread.resolved && write && review.draftsAvailable;
      item.label = !thread ? 'Черновик' : thread.resolved ? 'Закрыто' : 'Bitbucket';
      if (thread) {
        this.parents.set(item, thread);
        item.state = thread.resolved ? v.CommentThreadState.Resolved : v.CommentThreadState.Unresolved;
        item.contextValue = thread.transitionable && write ? thread.resolved ? 'bbrResolved' : 'bbrOpen' : undefined;
      }
    };
    review.threads.forEach(t => attach(t, t));
    review.drafts.filter(d => !d.parentId).forEach(d => attach(d));
  }

  async show(review: Current, file: FileChange, note?: Note) {
    const at = note && anchor(review, note);
    const line = at?.line ? at.line - 1 : undefined;
    const resource = uri(review, file, at?.side || 'TO');
    const target = note && this.inline.get(position(review, note).id);
    if (target) target.collapsibleState = v.CommentThreadCollapsibleState.Expanded;
    await v.commands.executeCommand('vscode.diff', uri(review, file, 'FROM'), uri(review, file, 'TO'),
      file.path.split('/').pop() + ' · PR #' + review.pull.id, { preview: true,
        selection: line === undefined ? undefined : new v.Range(line, 0, line, 0) });
    if (line !== undefined) {
      const editor = v.window.visibleTextEditors.find(e => e.document.uri.toString() === resource.toString());
      editor?.revealRange(new v.Range(line, 0, line, 0), v.TextEditorRevealType.InCenterIfOutsideViewport);
    }
  }

  async all(review: Current, files: FileChange[]) {
    if (!files.length) throw new Error('Нет файлов для сравнения.');
    await v.commands.executeCommand('vscode.changes', '#' + review.pull.id + ' · ' + review.pull.title,
      files.map(f => [uri(review, f, 'TO'), f.type === 'ADD' ? undefined : uri(review, f, 'FROM'),
        f.type === 'DELETE' ? undefined : uri(review, f, 'TO')]));
  }
}
