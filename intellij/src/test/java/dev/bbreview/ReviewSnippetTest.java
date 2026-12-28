package dev.bbreview;

import com.intellij.diff.util.Side;
import com.intellij.openapi.diff.impl.patch.PatchHunk;
import com.intellij.openapi.diff.impl.patch.PatchHunkUtil;
import com.intellij.openapi.diff.impl.patch.PatchLine;
import com.intellij.openapi.diff.impl.patch.apply.GenericPatchApplier.SplitHunk;
import com.intellij.openapi.vcs.changes.patch.AppliedTextPatch.AppliedSplitPatchHunk;
import com.intellij.openapi.vcs.changes.patch.AppliedTextPatch.HunkStatus;
import com.intellij.openapi.vcs.changes.patch.tool.PatchChangeBuilder;
import kotlin.Pair;

import java.util.List;

import static dev.bbreview.ReviewSnippet.hunk;

public final class ReviewSnippetTest {
    private static Anchor line(int number, String side, String type) {
        return new Anchor("file.py", number, side, type, "base", "head", false);
    }

    private static FileDiff diff(String before, String after, Anchor... lines) {
        return new FileDiff(new Change("file.py", "old.py", "MOVE", "", ""), before, after, List.of(lines), false);
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    // Same conversion as the platform's timeline editor, without creating an editor or starting the IDE.
    private static void gutter(PatchHunk hunk, int[] oldLines, int[] newLines) {
        var splits = SplitHunk.read(hunk).stream()
            .map(s -> new AppliedSplitPatchHunk(s, -1, -1, HunkStatus.NOT_APPLIED)).toList();
        var state = new PatchChangeBuilder().buildFromApplied(splits);
        check(state.getPatchContent().toString().equals(hunk.getText()), "Native timeline preserves row order");
        for (int i = 0; i < oldLines.length; i++) {
            check(state.getLineConvertor1().convert(i) == oldLines[i], "Left gutter at " + i);
            check(state.getLineConvertor2().convert(i) == newLines[i], "Right gutter at " + i);
        }
    }

    public static void main(String[] args) {
        Anchor old = line(3, "FROM", "REMOVED");
        Anchor added = line(4, "TO", "ADDED");
        Anchor left = line(4, "FROM", "CONTEXT");
        Anchor right = line(5, "TO", "CONTEXT");
        var diff = diff("first\r\nα\r\nold\r\nsame\r\n", "prefix\nfirst\nα\nnew\nsame",
            line(1, "FROM", "CONTEXT"), line(2, "TO", "CONTEXT"),
            line(2, "FROM", "CONTEXT"), line(3, "TO", "CONTEXT"), old, added, left, right);
        PatchHunk mixed = hunk(diff, right);
        check(mixed != null && mixed.getText().equals("α\nold\nnew\nsame\n"), "Three rows and the anchor");
        // PatchHunk used reference equality on older platforms. Compare both coordinates and the actual rows.
        var fromLeft = hunk(diff, left);
        check(fromLeft != null && mixed.getStartLineBefore() == fromLeft.getStartLineBefore()
            && mixed.getStartLineAfter() == fromLeft.getStartLineAfter()
            && mixed.getEndLineBefore() == fromLeft.getEndLineBefore()
            && mixed.getEndLineAfter() == fromLeft.getEndLineAfter()
            && mixed.getText().equals(fromLeft.getText())
            && mixed.getLines().stream().map(PatchLine::getType).toList()
                .equals(fromLeft.getLines().stream().map(PatchLine::getType).toList()), "One context item for both locations");
        check(hunk(diff, old).getLines().getLast().getType() == PatchLine.Type.REMOVE, "Ends at deletion");
        check(hunk(diff, added).getLines().getLast().getType() == PatchLine.Type.ADD, "Ends at addition");
        check(PatchHunkUtil.INSTANCE.findHunkLineIndex(mixed, new Pair<>(Side.LEFT, 3), false) == 3
            && PatchHunkUtil.INSTANCE.findHunkLineIndex(mixed, new Pair<>(Side.RIGHT, 4), false) == 3,
            "Native anchor lookup uses zero-based coordinates");
        gutter(mixed, new int[]{1, 2, -1, 3}, new int[]{2, -1, 3, 4});
        PatchHunk context = hunk(diff(diff.before(), diff.after(), left, right), left);
        check(context.getText().equals("same\n") && context.getStartLineBefore() == 3 && context.getStartLineAfter() == 4,
            "Context-only preview preserves distinct old and new offsets");

        PatchHunk insert = hunk(diff("", "a\rb\rc\rd", line(1, "TO", "ADDED"), added), added);
        check(insert.isNewContent() && insert.getText().equals("d\n"), "Disjoint server hunks stay separate");
        gutter(insert, new int[]{-1}, new int[]{3});
        PatchHunk removal = hunk(diff("a\nb\nc", "", old), old);
        check(removal.isDeletedContent(), "No destination coordinate");
        gutter(removal, new int[]{2}, new int[]{-1});

        check(hunk(diff, null) == null && hunk(diff, line(0, "", "")) == null, "General and file comments");
        check(hunk(null, added) == null && hunk(new FileDiff(diff.file(), null, null, null, false), old) == null,
            "Missing snapshots");
        check(hunk(diff, line(3, "TO", "REMOVED")) == null, "Wrong side");
        check(hunk(diff, new Anchor("file.py", 4, "TO", "ADDED", "base", "stale", false)) == null, "Stale");
        check(hunk(diff, new Anchor("file.py", 4, "TO", "ADDED", "base", "head", true)) == null, "Orphan");
        check(hunk(diff, new Anchor("other.py", 4, "TO", "ADDED", "base", "head", false)) == null, "Wrong file");
        check(hunk(new FileDiff(diff.file(), diff.before(), diff.after(), diff.lines(), true), old) == null, "Truncated");
        check(hunk(diff(diff.before(), diff.after(), left), left) == null, "Missing opposite context coordinate");
        check(hunk(diff(diff.before(), "1\n2\n3\n4\ndifferent", left, right), right) == null, "Invalid context pair");
        check(hunk(diff("a", "b", added), added) == null, "Out of range");
        check(hunk(diff(diff.before(), diff.after(), old, old), old) == null, "Ambiguous anchor");
        System.out.println("ReviewSnippetTest OK");
    }
}
