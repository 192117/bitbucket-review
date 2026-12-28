package dev.bbreview;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.Function;

/** Project only review data. Connection, credentials, local roots and server links stay inside the IDE. */
final class AgentRead {
    private static final int PAGE_CHARS = 24_000;

    private AgentRead() {}

    static JsonObject pulls(List<Row> rows, int offset) {
        return page(rows, offset, AgentRead::summary);
    }

    private static JsonObject summary(Row row) {
        var pull = row.pull();
        var out = new JsonObject();
        out.addProperty("reviewId", AgentBridge.key(row));
        out.addProperty("id", pull.id());
        out.addProperty("version", pull.version());
        text(out, "project", row.connection().project(), 128);
        text(out, "repository", row.connection().repo(), 256);
        text(out, "title", pull.title(), 512);
        text(out, "state", pull.state(), 32);
        out.addProperty("draft", pull.draft());
        text(out, "author", pull.author().name(), 128);
        text(out, "sourceBranch", pull.sourceBranch(), 256);
        text(out, "targetBranch", pull.targetBranch(), 256);
        text(out, "sourceHash", pull.sourceHash(), 128);
        text(out, "targetHash", pull.targetHash(), 128);
        return out;
    }

    static JsonObject current(ReviewData data) {
        var out = summary(data.row());
        text(out, "description", data.pull().description(), 4096);
        text(out, "from", data.changes().from(), 128);
        text(out, "to", data.changes().to(), 128);
        out.addProperty("fileCount", data.changes().files().size());
        out.addProperty("filesTruncated", data.changes().truncated());
        out.addProperty("threadCount", data.notes().size());
        out.addProperty("draftsAvailable", data.draftsAvailable());
        var reviewers = new JsonArray();
        for (Person person : data.pull().reviewers()) {
            if (reviewers.size() == 20) {
                out.addProperty("reviewersTruncated", true);
                break;
            }
            var reviewer = new JsonObject();
            text(reviewer, "name", person.name(), 128);
            text(reviewer, "status", person.status(), 32);
            reviewers.add(reviewer);
        }
        out.add("reviewers", reviewers);
        return out;
    }

    static JsonObject files(ReviewData data, int offset) {
        var result = page(data.changes().files(), offset, AgentRead::file);
        result.addProperty("truncated", data.changes().truncated());
        return result;
    }

    private static JsonObject file(Change change) {
        var out = new JsonObject();
        out.addProperty("path", path(change.path()));
        if (!change.oldPath().equals(change.path())) out.addProperty("oldPath", path(change.oldPath()));
        text(out, "type", change.type(), 32);
        return out;
    }

    static String path(String value) {
        if (value.length() > 4096 || value.contains("\\") || value.contains(":") || value.indexOf(0) >= 0)
            throw new IllegalArgumentException("Invalid PR path");
        for (String part : value.split("/", -1))
            if (part.isBlank() || part.equals(".") || part.equals("..") || part.equalsIgnoreCase(".git"))
                throw new IllegalArgumentException("Invalid PR path");
        return value;
    }

    static JsonObject diff(FileDiff file, int offset) {
        var before = new Lines(file.before());
        var after = new Lines(file.after());
        var anchors = new DiffAnchors(file);
        var out = page(file.lines(), offset, a -> {
            if (!anchors.matches(a) || a.line() < 1) throw new IllegalArgumentException("Invalid PR line");
            var item = new JsonObject();
            item.addProperty("line", a.line());
            item.addProperty("side", a.side());
            item.addProperty("type", a.type());
            text(item, "text", ("FROM".equals(a.side()) ? before : after).at(a.line()), 4096);
            return item;
        });
        out.addProperty("path", path(file.file().path()));
        out.addProperty("truncated", file.truncated());
        return out;
    }

    // Bitbucket orders anchors independently on each side. Avoid materializing two whole line arrays.
    private static final class Lines {
        private final Iterator<String> lines;
        private int line;

        Lines(String text) { lines = text.lines().iterator(); }

        String at(int number) {
            if (number <= line) throw new IllegalArgumentException("Unordered PR lines");
            while (++line < number) lines.next();
            return lines.next();
        }
    }

    static JsonObject content(FileDiff file, String side, int offset) {
        String source = switch (side) {
            case "FROM" -> file.before();
            case "TO" -> file.after();
            default -> throw new IllegalArgumentException("Expected FROM or TO");
        };
        checkOffset(offset, source.length());
        if (offset < source.length() && Character.isLowSurrogate(source.charAt(offset)))
            throw new IllegalArgumentException("Invalid character offset");
        int end = boundary(source, offset + PAGE_CHARS / 2);
        var out = cursor(offset, end, source.length());
        out.addProperty("path", path(file.file().path()));
        out.addProperty("side", side);
        out.addProperty("text", source.substring(offset, end));
        return out;
    }

    static JsonObject threads(ReviewData data, int offset) {
        return threads(data, "", offset);
    }

    static JsonObject threads(ReviewData data, String path, int offset) {
        var messages = new ArrayList<Message>();
        for (Note root : data.notes()) {
            if (!path.isBlank()) {
                var file = data.file(root.anchor());
                if (file == null || !path.equals(file.path())) continue;
            }
            collect(messages, root, root, 0);
        }
        return page(messages, offset, message -> {
            var note = message.note();
            var root = message.root();
            var item = comment(note.id(), note.version(), note.author(), note.text(), message.parentId());
            item.addProperty("threadId", root.id());
            item.addProperty("resolved", root.resolved());
            item.addProperty("created", note.created());
            anchor(item, data, root.anchor());
            return item;
        });
    }

    // A single thread can exceed a page. Keep parent links even when replies cross page boundaries.
    private record Message(Note note, Note root, long parentId) {}

    private static void collect(List<Message> result, Note note, Note root, long parentId) {
        result.add(new Message(note, root, parentId));
        for (Note reply : note.replies()) collect(result, reply, root, note.id());
    }

    static JsonObject drafts(ReviewData data, int offset) {
        var out = page(data.drafts(), offset, d -> {
            var item = comment(d.id(), d.version(), d.author(), d.text(), d.parentId());
            text(item, "severity", d.severity(), 32);
            anchor(item, data, d.anchor());
            return item;
        });
        out.addProperty("available", data.draftsAvailable());
        return out;
    }

    private static JsonObject comment(long id, int version, String author, String body, long parentId) {
        var item = new JsonObject();
        item.addProperty("id", id);
        item.addProperty("version", version);
        if (parentId > 0) item.addProperty("parentId", parentId);
        text(item, "author", author, 128);
        text(item, "text", body, 4096);
        return item;
    }

    private static void anchor(JsonObject item, ReviewData data, Anchor anchor) {
        if (anchor == null) return;
        var file = data.file(anchor);
        item.addProperty("outdated", file == null || !data.current(anchor));
        if (file == null) return;
        item.addProperty("path", path(file.path()));
        if (anchor.line() > 0) {
            item.addProperty("line", anchor.line());
            text(item, "side", anchor.side(), 8);
            text(item, "type", anchor.type(), 32);
        }
    }

    static JsonObject commits(List<ReviewCommit> items, int offset) {
        return page(items, offset, commit -> {
            var item = new JsonObject();
            text(item, "id", commit.id(), 128);
            text(item, "parent", commit.parent(), 128);
            text(item, "author", commit.author(), 128);
            text(item, "message", commit.message(), 4096);
            item.addProperty("time", commit.time());
            return item;
        });
    }

    static JsonObject checks(List<BuildCheck> items, int offset) {
        return page(items, offset, check -> {
            var item = new JsonObject();
            text(item, "name", check.name(), 256);
            text(item, "state", check.state(), 32);
            return item;
        });
    }

    private static <T> JsonObject page(List<T> values, int offset, Function<T, JsonObject> encode) {
        checkOffset(offset, values.size());
        var items = new JsonArray();
        int room = PAGE_CHARS;
        for (int i = offset; i < values.size() && items.size() < 50; i++) {
            var item = encode.apply(values.get(i));
            room -= item.toString().length() + 1;
            if (room < 0 && !items.isEmpty()) break;
            items.add(item);
        }
        var out = cursor(offset, offset + items.size(), values.size());
        out.add("items", items);
        return out;
    }

    private static void checkOffset(int offset, int size) {
        if (offset < 0 || offset > size) throw new IllegalArgumentException("Invalid page offset");
    }

    private static JsonObject cursor(int offset, int end, int total) {
        var out = new JsonObject();
        out.addProperty("offset", offset);
        out.addProperty("total", total);
        if (end < total) out.addProperty("nextOffset", end);
        return out;
    }

    private static void text(JsonObject out, String key, String value, int limit) {
        int end = boundary(value, limit);
        out.addProperty(key, value.substring(0, end));
        if (end < value.length()) out.addProperty(key + "Truncated", true);
    }

    private static int boundary(String text, int limit) {
        if (limit >= text.length()) return text.length();
        return Character.isHighSurrogate(text.charAt(limit - 1)) ? limit - 1 : limit;
    }
}
