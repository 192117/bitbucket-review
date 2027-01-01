import type { Current, FileChange, Note, Review } from './model';

export const validPart = (s: string) => typeof s === 'string' && /^[~\w.-]{1,256}$/.test(s) && s !== '.' && s !== '..';

export function repository(input: string) {
  const hint = 'Укажите HTTPS-ссылку на репозиторий или PR в Bitbucket Data Center.';
  let url: URL;
  try { url = new URL(input.trim()); } catch { throw new Error(hint); }
  const match = url.pathname.match(/^(.*?)\/(?:projects\/([^/]+)\/repos|scm\/([^/]+))\/([^/]+)(?:\/pull-requests\/(\d+))?(?:\/.*)?$/i);
  if (!match || url.protocol !== 'https:' || url.username || url.password || /[\\\r\n]/.test(input)) throw new Error(hint);
  const project = decodeURIComponent(match[2] || match[3]);
  const repo = decodeURIComponent(match[4]).replace(/\.git$/i, '');
  if (![project,repo].every(validPart)) throw new Error(hint);
  return { base: url.origin + match[1], project, repo, id: match[5] ? Number(match[5]) : undefined };
}

// Bitbucket can return a pending reply with only a parent id and no anchor.
// Preserve the raw notes so submission can compare them with the server.
export function position(review: Review, note: Note) {
  if (!note.parentId) return note;
  return review.threads.find(t => t.id === note.parentId || t.replies.some(r => r.id === note.parentId)) ?? note;
}

export function location(review: Review, note: Note) {
  const at = position(review, note);
  const path = at.path || (note.parentId ? 'Обсуждение #' + note.parentId : 'PR');
  return path + (at.line ? ':' + at.line : '') + (at.stale ? ' · устарело' : '');
}

export function anchor(review: Current, note: Note) {
  const at = position(review, note);
  const file = !at.stale && review.files.find(f => f.path === at.path);
  if (file) return { file, side: at.side || (file.type === 'DELETE' ? 'FROM' : 'TO'), line: at.line };
}

export function counts(review: Review) {
  const result = new Map<string, { drafts: number; active: number }>();
  const count = (n: Note, kind: 'drafts' | 'active') => {
    const at = position(review, n);
    if (!at.path || at.stale) return;
    const entry = result.get(at.path) ?? { drafts: 0, active: 0 };
    entry[kind]++;
    result.set(at.path, entry);
  };
  review.drafts.forEach(d => count(d, 'drafts'));
  review.threads.forEach(t => { if (!t.resolved) count(t, 'active'); });
  return result;
}

export function folders(files: FileChange[], prefix = '') {
  const dirs = new Map<string, FileChange[]>();
  const leaves: FileChange[] = [];
  for (const file of files) {
    const end = file.path.indexOf('/', prefix.length);
    if (end === -1) leaves.push(file);
    else {
      const folder = file.path.slice(0, end + 1);
      if (!dirs.has(folder)) dirs.set(folder, []);
      dirs.get(folder)!.push(file);
    }
  }
  return { dirs: [...dirs.entries()].sort(([a],[b]) => a.localeCompare(b)),
    leaves: leaves.sort((a,b) => a.path.localeCompare(b.path)) };
}
