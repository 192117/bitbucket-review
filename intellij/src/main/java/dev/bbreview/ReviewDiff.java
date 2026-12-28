package dev.bbreview;

import com.intellij.diff.DiffContentFactory;
import com.intellij.diff.contents.DiffContent;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.diff.util.DiffUserDataKeys;
import com.intellij.diff.util.Side;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.Pair;

import javax.swing.JComponent;
import java.util.List;
import java.util.function.Consumer;

final class ReviewDiff {
    interface Actions {
        /** Exactly one target is supplied. Return null if this context can no longer be edited. */
        JComponent compose(Anchor anchor, Note parent, Runnable close);
        void resolve(Note note);
        boolean pendingReply(Note note);
        void open(Note note);
        void adjacent(int delta);
        boolean active();
        default void edit(Runnable open) { open.run(); }
        default ReviewData data() { return null; }
        default void deleteDraft(Draft draft) {}
        default String position() { return ""; }
        default boolean viewed() { return false; }
        default void toggleViewed() {}

        /** Runs on the EDT. The returned function unsubscribes a single viewer. */
        default Runnable observe(Consumer<List<Note>> onChange) { return () -> {}; }
    }

    record Session(Change file, DiffAnchors lines, List<Note> notes, boolean writable,
                   boolean truncated, Actions actions) {}

    static final Key<Session> SESSION = Key.create("dev.bbreview.diff.session");

    static SimpleDiffRequest request(Project project, String title, FileDiff diff, List<Note> notes,
                                     Anchor focus, boolean writable, Actions actions) {
        Change file = diff.file();
        String old = file.oldPath() == null || file.oldPath().isBlank() ? file.path() : file.oldPath();
        DiffContentFactory factory = DiffContentFactory.getInstance();
        DiffContent left = "ADD".equals(file.type()) ? factory.createEmpty() : content(project, old, diff.before());
        DiffContent right = "DELETE".equals(file.type()) ? factory.createEmpty() : content(project, file.path(), diff.after());
        Anchor revision = diff.lines().isEmpty() ? null : diff.lines().getFirst();
        var request = new SimpleDiffRequest(file.path().substring(file.path().lastIndexOf('/') + 1) + " · " + title, left, right,
                "До" + suffix(revision == null ? null : revision.from()) + " · " + displayPath(old),
                "После" + suffix(revision == null ? null : revision.to()) + " · " + displayPath(file.path()));
        var lines = new DiffAnchors(diff);
        request.putUserData(SESSION, new Session(file, lines, notes, writable, diff.truncated(), actions));
        request.putUserData(DiffUserDataKeys.NOTIFICATION_PROVIDERS, List.of(
                viewer -> (JComponent) viewer.getComponent().getClientProperty(SESSION)));
        request.putUserData(DiffUserDataKeys.FORCE_READ_ONLY, true);
        if (focus != null && focus.line() > 0 && lines.matches(focus)) {
            request.putUserData(DiffUserDataKeys.SCROLL_TO_LINE, Pair.create(side(focus), focus.line() - 1));
        }
        return request;
    }

    static Side side(Anchor a) {
        return "FROM".equals(a.side()) ? Side.LEFT : Side.RIGHT;
    }

    private static DiffContent content(Project project, String path, String text) {
        var type = FileTypeManager.getInstance().getFileTypeByFileName(path.substring(path.lastIndexOf('/') + 1));
        return DiffContentFactory.getInstance().create(project, text, type);
    }

    private static String displayPath(String path) {
        if (path.length() <= 42) return path;
        int split = path.indexOf('/',path.length()-42);
        return split<0 ? path : "…"+path.substring(split);
    }

    private static String suffix(String hash) {
        return hash == null || hash.isBlank() ? "" : " " + hash.substring(0, Math.min(9, hash.length()));
    }
}
