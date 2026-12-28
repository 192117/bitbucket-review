package dev.bbreview;

import java.util.List;

// Base URL includes any deployment context, without a trailing slash. Secrets stay out of the model.
record Connection(String server, String project, String repo, String login, boolean insecure,
                  String root, String remote) {
    @Override public String toString() { return project + "/" + repo + " · " + login + " @ " + server + (insecure ? " ⚠ SSL" : ""); }
}
record Person(String slug, String name, String status) {}
record Pull(int id, int version, String title, String description, String state, boolean draft,
            Person author, List<Person> reviewers, String sourceBranch, String targetBranch,
            String sourceHash, String targetHash, String sourceProject, String sourceRepo,
            long updated, String url, int commentCount, long created, long repositoryId) {
    Pull(int id, int version, String title, String description, String state, boolean draft,
         Person author, List<Person> reviewers, String sourceBranch, String targetBranch,
         String sourceHash, String targetHash, String sourceProject, String sourceRepo,
         long updated, String url, int commentCount, long created) {
        this(id, version, title, description, state, draft, author, reviewers, sourceBranch, targetBranch,
            sourceHash, targetHash, sourceProject, sourceRepo, updated, url, commentCount, created, 0);
    }

    Pull(int id, int version, String title, String description, String state, boolean draft,
         Person author, List<Person> reviewers, String sourceBranch, String targetBranch,
         String sourceHash, String targetHash, String sourceProject, String sourceRepo,
         long updated, String url) {
        this(id, version, title, description, state, draft, author, reviewers, sourceBranch, targetBranch,
            sourceHash, targetHash, sourceProject, sourceRepo, updated, url, -1, 0);
    }

    boolean open() { return "OPEN".equals(state); }
}
record Change(String path, String oldPath, String type, String beforeId, String afterId) {}
record Changes(String from, String to, List<Change> files, boolean truncated, boolean range) {
    Changes(String from,String to,List<Change> files,boolean truncated) { this(from,to,files,truncated,false); }
}
record ReviewCommit(String id, String parent, String message, String author, long time) {}
record BuildCheck(String name, String state, String url) {}
// One-based file lines. FROM = left/old, TO = right/new. Null anchor = general PR discussion.
record Anchor(String path, int line, String side, String type, String from, String to, boolean orphaned) {}
record Note(long id, int version, String author, String text, long created, boolean resolved,
            boolean transitionable, Anchor anchor, List<Note> replies) {
    boolean contains(long commentId) {
        return id==commentId || replies.stream().anyMatch(reply -> reply.contains(commentId));
    }
}
// A pending reply carries its parent id and the location of the whole thread.
record Draft(long id, int version, String author, String text, String severity, long parentId, String replyTo,
             Anchor anchor) {
    String caption(String location) {
        return ("BLOCKER".equals(severity) ? "Задача · " : "") +
            (parentId > 0 ? "Ответ на #"+parentId+(replyTo.isBlank() ? "" : " · "+replyTo)+" · " : "")+location;
    }
}
record ReviewEvent(long id, long created, String author, String action, String details) {}
record Activity(List<Note> notes, List<ReviewEvent> events) {}
record FileDiff(Change file, String before, String after, List<Anchor> lines, boolean truncated) {}
