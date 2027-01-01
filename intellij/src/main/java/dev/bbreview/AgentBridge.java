package dev.bbreview;

import com.intellij.ide.impl.TrustedProjects;
import com.intellij.openapi.project.Project;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

/** All entry points are scoped to a trusted IDE project and its existing review window. */
final class AgentBridge {
    private static final int MAX_TEXT = 32768;

    enum Access {
        READ("Читать PR и открывать файлы и обсуждения"),
        DRAFTS("Читать и создавать черновики в Bitbucket"),
        PUBLISH("Предлагать публикацию и решения по ревью"),
        LOCAL("Отмечать файлы и запрашивать смену ветки");

        final String label;
        Access(String label) { this.label = label; }

        boolean allowed(Settings.Data settings, String scope) {
            return settings.agentPermissions.contains(scope + "/" + name()) &&
                    (this == READ || READ.allowed(settings,scope));
        }

        void set(Settings.Data settings, String scope, boolean enabled) {
            if (this == READ && !enabled) {
                for (var access : values()) settings.agentPermissions.remove(scope + "/" + access.name());
            } else {
                String id = scope + "/" + name();
                settings.agentPermissions.remove(id);
                if (enabled && (this == READ || READ.allowed(settings,scope))) settings.agentPermissions.add(id);
            }
        }
    }

    static final class Refused extends RuntimeException {
        Refused(String message) { super(message); }
    }

    static ReviewPanel panel(Project project, Access access) {
        if (project.isDefault() || project.isDisposed() || !TrustedProjects.isTrusted(project)
                || !access.allowed(Settings.get().getState(),Settings.scope(project)))
            throw new Refused("Access disabled. Check this project's Bitbucket MCP permissions in PyCharm.");
        var panel = ReviewPanel.find(project);
        if (panel == null || panel.switchingBranch)
            throw new Refused("Open Bitbucket Pull Requests and wait for the project to finish loading.");
        return panel;
    }

    // Only the opaque handle leaves the IDE. Include the account, checkout and both PR revisions.
    private static final String SESSION = UUID.randomUUID().toString();
    static String key(Row row) {
        var c = row.connection();
        var p = row.pull();
        var value = String.join("\0", SESSION, c.server(), c.login(), c.project(), c.repo(), c.root(), c.remote(),
                String.valueOf(c.insecure()), String.valueOf(p.repositoryId()), String.valueOf(p.id()),
                String.valueOf(p.version()), p.sourceProject(), p.sourceRepo(), p.sourceHash(), p.targetHash());
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)).toString();
    }

    final ReviewPanel owner;
    final AgentReviews.Entry background;
    final ReviewDetail detail;
    final ReviewData data;
    private final Access access;

    AgentBridge(ReviewPanel panel, String reviewId, Access access) {
        this.access = access;
        owner = panel;
        background = null;
        detail = panel.selected();
        if (detail == null || !detail.fullReview())
            throw new Refused("Select the full PR and wait for refresh. A single commit is not a PR review.");
        data = detail.data;
        if (!AgentScope.permits(panel,data.connection()) || (reviewId != null && !key(data.row()).equals(reviewId))) throw stale();
        if ((access == Access.DRAFTS || access == Access.PUBLISH) && !detail.writable())
            throw new Refused("Read-only account or closed PR. Check Bitbucket settings.");
    }

    AgentBridge(ReviewPanel panel, AgentReviews.Entry background, ReviewData data, Access access) {
        this.owner = panel;
        this.background = background;
        this.data = data;
        this.access = access;
        detail = null;
    }

    boolean threadsAvailable() {
        return background==null ? detail.threadsAvailable() : background.snapshot().threadsAvailable();
    }

    private static Refused stale() {
        return new Refused("The PR or revision changed. Read the current PR again.");
    }

    void recheck() {
        if (panel(owner.project,access) != owner) throw stale();
        if (background != null) {
            owner.agentReviews.lookup(background.id(),AgentScope.current(owner),access);
        } else if (owner.selected() != detail || !detail.fullReview() || detail.data != data ||
                !AgentScope.permits(owner,data.connection())) throw stale();
    }

    Change file(String path) {
        AgentRead.path(path);
        return data.changes().files().stream().filter(file -> file.path().equals(path)).findFirst()
                .orElseThrow(() -> new Refused("Choose a path returned by bb_get_pr_diff."));
    }

    Note thread(long id) {
        if (!threadsAvailable()) throw new Refused("Threads unavailable. Refresh the PR.");
        return data.notes().stream().filter(n -> n.id() == id && id > 0).findFirst()
                .orElseThrow(() -> new Refused("Unknown root thread ID."));
    }

    Draft draft(long id, int version) {
        if (!data.draftsAvailable()) throw new Refused("Private drafts unavailable.");
        return data.drafts().stream().filter(d -> d.id() == id && id > 0 && d.version() == version).findFirst()
                .orElseThrow(() -> new Refused("Draft changed. List drafts again."));
    }

    static Anchor line(ReviewData data, FileDiff file, String side, int number) {
        var anchors = new DiffAnchors(file);
        if (number <= 0 || !("FROM".equals(side) || "TO".equals(side)) || !anchors.commentable())
            throw new Refused("Use a complete diff with a positive line number and FROM or TO.");
        Anchor anchor = anchors.at("FROM".equals(side),number-1);
        if (!data.current(anchor) || !file.file().equals(data.file(anchor)))
            throw new Refused("No current Bitbucket anchor for that line.");
        return anchor;
    }

    static String text(String value) {
        if (value.isBlank() || value.length() > MAX_TEXT || value.indexOf(0) >= 0)
            throw new Refused("Enter 1 to 32768 characters of comment text.");
        return value;
    }

    static String replacement(Draft draft, String value, String previousText) {
        String old = draft.text();
        if (old.length() > MAX_TEXT) throw new Refused("Edit drafts over 32768 characters in Bitbucket.");
        if ((old.length() > AgentRead.COMMENT_PREVIEW || !previousText.isEmpty()) && !old.equals(previousText))
            throw new Refused("Read all pages of bb_list_drafts with draftId and pass the exact original as previousText.");
        if (old.equals(value)) throw new Refused("Draft unchanged.");
        return text(value);
    }

    void checkNewDraft(Anchor anchor, Note parent, String text) {
        if (!data.draftsAvailable()) throw new Refused("Private drafts unavailable. No public comment was sent.");
        if (data.drafts().stream().anyMatch(d -> d.text().equals(text) && (parent != null
                ? d.parentId() == parent.id() : d.parentId() <= 0 && Objects.equals(d.anchor(),anchor))))
            throw new Refused("This draft already exists.");
    }
}
