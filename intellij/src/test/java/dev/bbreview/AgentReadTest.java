package dev.bbreview;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

final class AgentReadTest {
    private static final Change FILE = new Change("renamed.py", "old.py", "RENAME", "a", "b");
    private static final Anchor LINE = new Anchor(FILE.path(), 2, "TO", "ADDED", "base", "head", false);

    private static ReviewData review(List<Change> files, List<Note> notes) {
        var connection = new Connection("https://example.invalid", "TEST", "demo", "private-login", false,
                "/local/root", "origin");
        var author = new Person("author", "Alice", "AUTHOR");
        var pull = new Pull(42, 3, "Title", "Description", "OPEN", false, author, List.of(),
                "feature", "main", "head", "target", "TEST", "demo", 1, "https://example.invalid/42");
        return new ReviewData(new Row(connection, pull, null), new Changes("base", "head", files, false), notes);
    }

    @Test void exposesOnlyReviewFields() {
        var data = review(List.of(FILE), List.of());
        var summary = AgentRead.current(data);
        var pull = AgentRead.pulls(List.of(data.row()), 0).getAsJsonArray("items").get(0).getAsJsonObject();
        assertEquals(summary.get("reviewId"), pull.get("reviewId"));
        assertTrue(summary.get("reviewId").getAsString().length() > 0);
        var checks = AgentRead.checks(List.of(new BuildCheck("CI", "SUCCESSFUL", "https://example.invalid/ci")), 0);
        String result = summary.toString() + pull + checks;
        for (String secret : List.of("example.invalid", "private-login", "/local/root", "origin"))
            assertFalse(result.contains(secret));
        var unsafe = new Change("../outside", "old.py", "MOVE", "", "");
        assertThrows(IllegalArgumentException.class, () -> AgentRead.files(review(List.of(unsafe), List.of()), 0));
    }

    @Test void traversesAllFilesWithoutDuplicates() {
        var files = IntStream.range(0, 112).mapToObj(i ->
                new Change(i + ".py", i + ".py", "MODIFY", "a", "b")).toList();
        var data = review(files, List.of());
        int seen = 0;
        while (true) {
            var page = AgentRead.files(data, seen);
            assertEquals(112, page.get("total").getAsInt());
            assertTrue(page.getAsJsonArray("items").size() <= 50);
            for (var item : page.getAsJsonArray("items"))
                assertEquals(files.get(seen++).path(), item.getAsJsonObject().get("path").getAsString());
            if (!page.has("nextOffset")) break;
            assertTrue(seen > page.get("offset").getAsInt());
            assertEquals(seen, page.get("nextOffset").getAsInt());
        }
        assertEquals(files.size(), seen);
        assertThrows(IllegalArgumentException.class, () -> AgentRead.files(data, -1));
        assertThrows(IllegalArgumentException.class, () -> AgentRead.files(data, 113));
    }

    @Test void diffUsesOneBasedServerAnchorsAndExactRevisionContent() {
        var lines = List.of(new Anchor(FILE.path(), 1, "FROM", "CONTEXT", "base", "head", false),
                new Anchor(FILE.path(), 1, "TO", "CONTEXT", "base", "head", false),
                new Anchor(FILE.path(), 2, "FROM", "REMOVED", "base", "head", false), LINE);
        var file = new FileDiff(FILE, "a\r\nold\r\n", "a\nnew\n", lines, false);
        var page = AgentRead.diff(file, 2).getAsJsonArray("items");
        assertEquals("old", page.get(0).getAsJsonObject().get("text").getAsString());
        var added = page.get(1).getAsJsonObject();
        assertEquals("new", added.get("text").getAsString());
        assertEquals("TO", added.get("side").getAsString());
        assertEquals(2, added.get("line").getAsInt());
        assertEquals(file.before(), AgentRead.content(file, "FROM", 0).get("text").getAsString());
        assertThrows(IllegalArgumentException.class, () -> AgentRead.content(file, "LOCAL", 0));
        var large = new FileDiff(FILE, "", "x".repeat(11_999) + "📌", List.of(), true);
        assertTrue(AgentRead.diff(large, 0).get("truncated").getAsBoolean());
        var first = AgentRead.content(large, "TO", 0);
        int offset = first.get("nextOffset").getAsInt();
        assertEquals(11_999, offset);
        assertEquals("📌", AgentRead.content(large, "TO", offset).get("text").getAsString());
    }

    @Test void threadPagesKeepNestedReplyParentsAndLocations() {
        var reply = new Note(3, 0, "C", "last", 3, false, false, null, List.of());
        var parent = new Note(2, 1, "B", "middle", 2, false, false, null, List.of(reply));
        var root = new Note(1, 0, "A", "first", 1, true, true, LINE, List.of(parent));
        var data = review(List.of(FILE), List.of(root));
        var item = AgentRead.threads(data, 2).getAsJsonArray("items").get(0).getAsJsonObject();
        assertEquals(1, item.get("threadId").getAsLong());
        assertEquals(2, item.get("parentId").getAsLong());
        assertEquals(FILE.path(), item.get("path").getAsString());
        assertTrue(item.get("resolved").getAsBoolean());
        assertEquals(0, AgentRead.threads(data, "other.py", 0).get("total").getAsInt());
    }

    @Test void explicitBoundsForDraftsAndCommitHistory() {
        var data = review(List.of(FILE), List.of());
        assertFalse(AgentRead.drafts(data, 0).get("available").getAsBoolean());
        var draft = new Draft(7, 3, "Alice", "x".repeat(9000), "NORMAL", 4, "Bob", LINE);
        var loaded = new ReviewData(data.row(), data.changes(), List.of(), List.of(), List.of(draft), true);
        var item = AgentRead.drafts(loaded, 0).getAsJsonArray("items").get(0).getAsJsonObject();
        assertTrue(item.get("textTruncated").getAsBoolean());
        assertEquals(3, item.get("version").getAsInt());
        assertEquals(4, item.get("parentId").getAsLong());
        var commit = new ReviewCommit("head", "parent", draft.text(), "Alice", 1);
        var page = AgentRead.commits(java.util.Collections.nCopies(10, commit), 0);
        assertTrue(page.toString().length() < 24_000);
        assertEquals(page.getAsJsonArray("items").size(), page.get("nextOffset").getAsInt());
    }
}
