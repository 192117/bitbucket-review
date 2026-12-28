package dev.bbreview;

import java.util.List;

public final class DiffAnchorsTest {
    private static Anchor line(int number, String side, String type) {
        return new Anchor("new.py", number, side, type, "base", "head", false);
    }

    private static DiffAnchors index(String kind, String left, String right, boolean truncated, Anchor... lines) {
        Change change = new Change("new.py", "old.py", kind, "", "");
        return new DiffAnchors(new FileDiff(change, left, right, List.of(lines), truncated));
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) {
        Anchor deleted = line(1, "FROM", "REMOVED");
        Anchor inserted = line(2, "TO", "ADDED");
        Anchor oldContext = line(2, "FROM", "CONTEXT");
        Anchor newContext = line(3, "TO", "CONTEXT");
        DiffAnchors lines = index("MOVE", "one\r\nПривет\r\n", "two\nthree\nПривет", false,
                deleted, inserted, oldContext, newContext, line(3, "FROM", "REMOVED"), line(4, "TO", "ADDED"));
        check(lines.commentable());
        check(lines.at(true, 0) == deleted && lines.at(false, 1) == inserted);
        check(lines.at(true, 1) == oldContext && lines.at(false, 2) == newContext);
        check(lines.at(true, -1) == null && lines.at(false, 0) == null);
        check(lines.at(true, 2) == null && lines.at(false, 3) == null);
        check(lines.matches(line(2, "FROM", "CONTEXT")) && lines.matches(newContext));
        check(lines.matches(line(0, "", "")) && !lines.matches(null));
        check(!lines.matches(line(2, "TO", "CONTEXT")) && !lines.matches(line(2, "FROM", "ADDED")));
        check(!lines.matches(new Anchor("old.py", 1, "FROM", "REMOVED", "base", "head", false)));
        check(!lines.matches(new Anchor("new.py", 1, "FROM", "REMOVED", "other", "head", false)));
        check(!lines.matches(new Anchor("new.py", 1, "FROM", "REMOVED", "base", "other", false)));
        check(!lines.matches(new Anchor("new.py", 1, "FROM", "REMOVED", "base", "head", true)));

        check(!index("MODIFY", "x", "y", true, deleted).commentable());
        check(!index("MODIFY", "x", "y", false).commentable());
        check(!index("MODIFY", "x", "y", false, line(1, "TO", "REMOVED"),
                line(1, "FROM", "ADDED"), line(1, "", "CONTEXT"), line(0, "TO", "ADDED")).commentable());
        check(!index("MODIFY", "x", "y", false,
                new Anchor("new.py", 1, "TO", "ADDED", "base", "", false)).commentable());
        check(!index("ADD", "", "", false, line(1, "TO", "ADDED")).commentable());
        check(!index("ADD", "x", "y", false, deleted).commentable());
        check(!index("DELETE", "x", "y", false, line(1, "TO", "ADDED")).commentable());
        check(index("ADD", "", "a\rb", false, inserted).at(false, 1) == inserted);
        check(index("DELETE", "a", "", false, deleted).at(true, 0) == deleted);
        DiffAnchors duplicateText = index("MODIFY", "same\n", "same\nsame\n\nsame\n", false,
                inserted, line(3, "TO", "ADDED"));
        check(duplicateText.at(false, 0) == null && duplicateText.at(false, 3) == null);
        check(duplicateText.at(false, 1) == inserted);
        check(duplicateText.matches(line(3, "TO", "ADDED")));
        System.out.println("DiffAnchorsTest OK");
    }
}
