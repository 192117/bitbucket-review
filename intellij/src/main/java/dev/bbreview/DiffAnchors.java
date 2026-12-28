package dev.bbreview;

import java.util.HashMap;
import java.util.Map;

/** Only server-supplied coordinates are eligible. Editor lines are zero-based. */
final class DiffAnchors {
    private final Map<Integer, Anchor> left = new HashMap<>();
    private final Map<Integer, Anchor> right = new HashMap<>();
    private final FileDiff file;
    private final Anchor revision;

    DiffAnchors(FileDiff file) {
        this.file = file;
        revision = file.lines().isEmpty() ? null : file.lines().getFirst();
        int before = lineCount(file.before());
        int after = lineCount(file.after());
        for (Anchor a : file.lines()) {
            if (!current(a) || a.line() < 1) continue;
            boolean old = "FROM".equals(a.side());
            if (!old && !"TO".equals(a.side())) continue;
            if (!"CONTEXT".equals(a.type()) && !(old ? "REMOVED" : "ADDED").equals(a.type())) continue;
            if (old ? a.line() > before || "ADD".equals(file.file().type())
                    : a.line() > after || "DELETE".equals(file.file().type())) continue;
            (old ? left : right).put(a.line() - 1, a);
        }
    }

    private static int lineCount(String text) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r' && (i + 1 == text.length() || text.charAt(i + 1) != '\n')) count++;
        }
        return count + (text.isEmpty() || text.endsWith("\n") || text.endsWith("\r") ? 0 : 1);
    }

    private boolean current(Anchor a) {
        if (a == null || a.orphaned() || !file.file().path().equals(a.path())) return false;
        if (revision == null) return a.line() == 0;
        return a.from() != null && !a.from().isBlank() && a.from().equals(revision.from())
                && a.to() != null && !a.to().isBlank() && a.to().equals(revision.to());
    }

    boolean matches(Anchor a) {
        return current(a) && (a.line() == 0 || a.equals(at("FROM".equals(a.side()), a.line() - 1)));
    }

    Anchor at(boolean old, int index) {
        return (old ? left : right).get(index);
    }

    boolean commentable() {
        return !file.truncated() && !(left.isEmpty() && right.isEmpty());
    }
}
