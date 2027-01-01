export type Side = 'FROM' | 'TO';
export type Decision = 'COMMENTS' | 'APPROVED' | 'NEEDS_WORK';
export interface Connection {
  base: string; project: string; repo: string; login: string;
}
export interface Pull {
  id: number; title: string; author: string; state: string;
  version?: number;
  sourceBranch: string; targetBranch: string; sourceHash: string; targetHash: string;
  sourceProject: string; sourceRepo: string;
  description?: string; reviewers?: string[]; awaiting?: boolean; own?: boolean; status?: string; draft?: boolean;
}
export interface FileChange {
  path: string; oldPath: string; type: string;
}
export interface Note {
  id: number; version: number; author: string; text: string;
  parentId?: number; path?: string; line?: number; side?: Side; stale?: boolean;
}
export interface Thread extends Note {
  replies: Note[]; resolved: boolean; transitionable: boolean;
}
export interface Review {
  pull: Pull; fromHash: string; files: FileChange[]; threads: Thread[]; drafts: Note[];
  draftsAvailable: boolean;
}
export interface DraftInput {
  text: string; path?: string; side?: Side; line?: number; threadId?: number;
}
export interface BitbucketApi {
  list(): Promise<Pull[]>;
  review(id: number): Promise<Review>;
  content(review: Review, file: FileChange, side: Side): Promise<string>;
  diff(review: Review, file: FileChange): Promise<string>;
  draft(review: Review, input: DraftInput): Promise<Note>;
  resolve(review: Review, thread: Thread, resolved: boolean): Promise<void>;
  submit(review: Review, decision: Decision): Promise<void>;
  dispose(): void;
}
export type Access = 'read' | 'drafts' | 'publish';
export interface Current extends Review {
  reviewId: string; project: string; repo: string; viewed: Set<string>;
}
export interface AgentSession {
  catalog: import('./catalog').Catalog;
  access(): Access | undefined;
  list(): Pull[];
  current(): Current | undefined;
  open(id: number): Promise<Current>;
  diff(review: Current, file: FileChange): Promise<string>;
  show(review: Current, file: FileChange): Promise<void>;
  draft(review: Current, input: DraftInput): Promise<Note>;
  submit(review: Current, decision: Decision): Promise<boolean>;
}
