import { randomUUID } from 'node:crypto';
import { Bitbucket, repoPath } from './api';
import type { Current, Pull } from './model';
import { validPart } from './review';

export type Scope = 'current' | 'all' | string[];
export class Refused extends Error {}

type Search = {
  project?: string; repository?: string; query?: string; offset?: number;
  filter?: 'ALL' | 'MINE' | 'AWAITING_MY_REVIEW' | 'PARTICIPATING';
  state?: 'OPEN' | 'MERGED' | 'DECLINED';
};

export function summary({ id, title, state, author, draft, sourceBranch, targetBranch, sourceHash, targetHash }: Pull) {
  return { id, title, state, author, draft, sourceBranch, targetBranch, sourceHash, targetHash };
}

const same = (left: string, right: string) => left.toLowerCase() === right.toLowerCase();
const matches = (query: string, ...values: string[]) =>
  values.some(s => s.toLowerCase().includes(query.trim().toLowerCase()));

// One authenticated connection and one scope for the lifetime of a single MCP endpoint.
export class Catalog {
  private readonly reviews = new Map<string, { current: Current; api: Bitbucket }>();
  constructor(private readonly api: Bitbucket, readonly scope: Scope) {}

  private allowed(project: string, repository?: string) {
    if (!validPart(project) || project.length > 128 || (repository !== undefined && !validPart(repository))) return false;
    const c = this.api.connection;
    if (this.scope === 'current') return same(project, c.project) && (!repository || same(repository, c.repo));
    return this.scope === 'all' || this.scope.some(key => same(key, project));
  }

  get includesCurrent() { return this.allowed(this.api.connection.project, this.api.connection.repo); }

  private require(project: string, repository?: string) {
    if (!this.allowed(project, repository))
      throw new Refused('Invalid project or repository, or outside this MCP scope. Check bb_list_repositories.');
  }

  async list(name: string, { project, repository, query = '', offset = 0, filter = 'ALL', state = 'OPEN' }: Search) {
    const projects = name === 'bb_list_projects';
    const repos = name === 'bb_list_repositories';
    if (repository && !project) throw new Refused('Specify the project key together with the repository slug.');
    if (project) this.require(project, repository);
    if (this.scope === 'current') {
      project = this.api.connection.project;
      repository = this.api.connection.repo;
      if (projects || repos) {
        const name = projects ? project : repository;
        return { offset, items: offset || !matches(query, name) ? [] :
          [{ project, repository: projects ? undefined : repository, name }] };
      }
    }
    const root = '/rest/api/1.0';
    let path: string;
    if (projects) path = root + '/projects';
    else if (repos) path = root + (project ? '/projects/' + encodeURIComponent(project) + '/repos' : '/repos?permission=REPO_READ');
    else if (filter === 'AWAITING_MY_REVIEW' && state !== 'OPEN')
      throw new Refused('Use OPEN for pending reviews.');
    else if (project && repository && filter !== 'PARTICIPATING')
      path = repoPath(project, repository) + '/pull-requests?state=' + state;
    else if (filter !== 'ALL')
      path = root + '/dashboard/pull-requests?state=' + state +
        (filter === 'MINE' ? '&role=AUTHOR' : filter === 'AWAITING_MY_REVIEW' ? '&role=REVIEWER&participantStatus=UNAPPROVED' : '');
    else throw new Refused('For ALL, follow bb_list_repositories and search each project and repository pair.');

    // A server page may contain no matching items. Advance using Bitbucket's cursor, never the filtered count.
    const page = await this.api.page(path, offset);
    if (filter !== 'ALL') await this.api.verifyAccount();
    const items = [];
    for (const data of page.values) {
      const target = projects ? undefined : repos ? data : data.toRef?.repository;
      const key = projects ? data.key : target?.project?.key;
      const slug = target?.slug;
      if (!this.allowed(key, slug) || (!projects && !validPart(slug)) ||
          (project && !same(project, key)) || (repository && !same(repository, slug))) continue;
      if (projects || repos) {
        const name = typeof data.name === 'string' ? data.name.slice(0, 256) : slug || key;
        if (matches(query, name, slug || key)) items.push({ project: key, repository: slug, name });
      } else {
        const p = this.api.parsePull(data, { project: key, repo: slug });
        if (p.state !== state || (filter === 'MINE' && !p.own) ||
            (filter === 'AWAITING_MY_REVIEW' && (!p.awaiting || p.draft)) ||
            !matches(query, '#' + p.id, p.title, p.description || '', p.sourceBranch, p.targetBranch)) continue;
        items.push({ project: key, repository: slug, ...summary(p), title: p.title.slice(0, 512),
          authoredByMe: p.own, awaitingMyReview: p.state === 'OPEN' && p.awaiting && !p.draft,
          updated: Number.isSafeInteger(data.updatedDate) ? data.updatedDate : undefined });
      }
    }
    return { offset, items, nextOffset: page.isLastPage === true ? undefined : page.nextPageStart };
  }

  async load(project: string, repository: string, id: number, drafts: boolean) {
    this.require(project, repository);
    const api = this.api.forRepository(project, repository);
    const review = await api.review(id, drafts);
    await api.verifyAccount();
    const current: Current = { ...review, project, repo: repository, reviewId: randomUUID(), viewed: new Set() };
    for (const [key, { current: old }] of this.reviews)
      if (same(project, old.project) && same(repository, old.repo) && old.pull.id === id) this.reviews.delete(key);
    if (this.reviews.size >= 8) this.reviews.delete(this.reviews.keys().next().value!);
    this.reviews.set(current.reviewId, { current, api });
    return current;
  }

  find(reviewId: string) { return this.reviews.get(reviewId)?.current; }

  client(current: Current) {
    const entry = this.reviews.get(current.reviewId);
    if (!entry || entry.current !== current) throw new Refused('Call bb_get_pull_request again for a fresh reviewId.');
    return entry.api;
  }

  forget(reviewId: string) { this.reviews.delete(reviewId); }
}
