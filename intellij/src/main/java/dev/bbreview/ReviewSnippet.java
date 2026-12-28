package dev.bbreview;

import com.intellij.collaboration.ui.codereview.timeline.TimelineDiffComponentFactory;
import com.intellij.diff.util.Side;
import com.intellij.openapi.diff.impl.patch.PatchHunk;
import com.intellij.openapi.diff.impl.patch.PatchLine;
import com.intellij.openapi.diff.impl.patch.PatchLine.Type;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.project.Project;
import kotlin.Pair;
import kotlinx.coroutines.CoroutineScope;

import javax.swing.JComponent;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

final class ReviewSnippet {
    static JComponent create(CoroutineScope scope, Project project, PatchHunk patch, Anchor anchor) {
        if (patch == null) return null;
        Side side = "FROM".equals(anchor.side()) ? Side.LEFT : Side.RIGHT;
        return TimelineDiffComponentFactory.INSTANCE.createDiffComponentIn(scope, project, EditorFactory.getInstance(),
            patch, new Pair<>(side, anchor.line() - 1), null);
    }

    /** Bitbucket.diff emits one FROM, TO pair per context line and one anchor per changed line. */
    static PatchHunk hunk(FileDiff diff, Anchor anchor) {
        if (diff == null || diff.truncated() || anchor == null || anchor.line() < 1 || anchor.orphaned()) return null;
        if (diff.file() == null || diff.file().path() == null || diff.file().path().isBlank() ||
            diff.lines() == null || diff.before() == null || diff.after() == null) return null;
        DiffAnchors index = new DiffAnchors(diff);
        if (!index.matches(anchor)) return null;
        List<Anchor> lines = diff.lines();
        int i = lines.indexOf(anchor);
        if (i < 0 || lines.lastIndexOf(anchor) != i) return null;
        if ("CONTEXT".equals(anchor.type()) && "FROM".equals(anchor.side())) {
            if (++i >= lines.size()) return null;
            Anchor other = lines.get(i);
            if (other == null || !"CONTEXT".equals(other.type()) || !"TO".equals(other.side())) return null;
        }

        var rows = new ArrayList<Type>();
        int startOld = -1, endOld = -1, startNew = -1, endNew = -1;
        while (i >= 0 && rows.size() <= TimelineDiffComponentFactory.DIFF_CONTEXT_SIZE) {
            Anchor a = lines.get(i--);
            if (!index.matches(a) || a.line() < 1) break;
            int oldLine = 0, newLine = 0;
            Type type;
            if ("CONTEXT".equals(a.type())) {
                if (!"TO".equals(a.side()) || i < 0) break;
                Anchor old = lines.get(i--);
                if (!index.matches(old) || old.line() < 1 || !"FROM".equals(old.side()) || !"CONTEXT".equals(old.type())) break;
                oldLine = old.line();
                newLine = a.line();
                type = Type.CONTEXT;
            } else if ("ADDED".equals(a.type())) {
                if (!rows.isEmpty() && rows.getFirst() == Type.REMOVE) break;
                newLine = a.line();
                type = Type.ADD;
            } else {
                oldLine = a.line();
                type = Type.REMOVE;
            }
            // A gap separates server hunks. Never infer a missing coordinate from a line offset.
            if (oldLine > 0 && startOld >= 0 && oldLine != startOld ||
                newLine > 0 && startNew >= 0 && newLine != startNew) break;
            if (oldLine > 0) {
                if (endOld < 0) endOld = oldLine;
                startOld = oldLine - 1;
            }
            if (newLine > 0) {
                if (endNew < 0) endNew = newLine;
                startNew = newLine - 1;
            }
            rows.addFirst(type);
        }
        if (rows.isEmpty()) return null;
        var patch = new PatchHunk(startOld, endOld, startNew, endNew);
        var before = slice(diff.before(), startOld, endOld);
        var after = slice(diff.after(), startNew, endNew);
        for (Type type : rows) {
            String left = type == Type.ADD ? null : before.next();
            String right = type == Type.REMOVE ? null : after.next();
            if (type == Type.CONTEXT && !left.equals(right)) return null;
            patch.addLine(new PatchLine(type, type == Type.REMOVE ? left : right));
        }
        return patch;
    }

    private static Iterator<String> slice(String text, int start, int end) {
        return text.lines().skip(Math.max(0, start)).limit(end - start).iterator();
    }
}
