package dev.bbreview;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** Project only review data. Connection, credentials, local roots and server links stay inside the IDE. */
final class AgentRead {
    private static final int PAGE_CHARS = 24_000;
    static final int COMMENT_PREVIEW = 4096;

    private AgentRead() {}

    static JsonObject pulls(List<Row> rows, int offset, String filter, String state, String loadedState, boolean partial) {
        if ("AWAITING_MY_REVIEW".equals(filter) && !"OPEN".equals(loadedState))
            throw new AgentBridge.Refused("Select open PRs in the IDE before checking pending reviews.");
        if (!state.isEmpty() && !state.equals(loadedState))
            throw new AgentBridge.Refused("Only " + loadedState + " PRs are loaded. Select the requested state in the IDE first.");
        var selected = switch (filter) {
            case "ALL" -> rows;
            case "MINE" -> rows.stream().filter(r -> PullList.Member.SELF.matches(r.pull().author(), r.me())).toList();
            case "AWAITING_MY_REVIEW" -> rows.stream().filter(r -> awaiting(r.pull(), myReview(r))).toList();
            default -> throw new AgentBridge.Refused("Use ALL, MINE or AWAITING_MY_REVIEW.");
        };
        var result = page(selected, offset, AgentRead::summary);
        result.addProperty("loadedState", loadedState);
        result.addProperty("partial", partial || rows.stream().anyMatch(r -> r.me()==null || r.me().slug().isBlank()));
        return result;
    }

    private static String myReview(Row row) {
        for (Person reviewer : row.pull().reviewers())
            if (PullList.Member.SELF.matches(reviewer,row.me())) return reviewer.status();
        return "";
    }

    private static boolean awaiting(Pull pull, String status) {
        return pull.open() && !pull.draft() && "UNAPPROVED".equals(status);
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
        if (row.me()!=null && !row.me().slug().isBlank()) {
            String status = myReview(row);
            out.addProperty("authoredByMe", PullList.Member.SELF.matches(pull.author(),row.me()));
            out.addProperty("awaitingMyReview", awaiting(pull,status));
            if (!status.isEmpty()) text(out,"myReviewStatus",status,32);
        }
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

    static JsonObject files(ReviewData data, int offset, boolean unviewedOnly, Set<String> viewed) {
        var files = data.changes().files();
        if (unviewedOnly && !viewed.isEmpty())
            files = files.stream().filter(f -> !viewed.contains(data.markKey(f))).toList();
        var result = page(files, offset, change -> {
            var item = file(change);
            item.addProperty("viewed", !unviewedOnly && !viewed.isEmpty() && viewed.contains(data.markKey(change)));
            return item;
        });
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
        return diff(AgentDiff.from(file),offset);
    }

    static JsonObject diff(AgentDiff file, int offset) {
        var out = page(file.lines(), offset, a -> {
            var item = new JsonObject();
            item.addProperty("line", a.line());
            item.addProperty("side", a.side());
            item.addProperty("type", a.type());
            text(item, "text", a.text(), 4096);
            return item;
        });
        out.addProperty("path", path(file.file().path()));
        out.addProperty("truncated", file.truncated());
        return out;
    }

    static JsonObject content(FileDiff file, String side, int offset) {
        String source = switch (side) {
            case "FROM" -> file.before();
            case "TO" -> file.after();
            default -> throw new IllegalArgumentException("Expected FROM or TO");
        };
        var out = textPage(source,offset);
        out.addProperty("path", path(file.file().path()));
        out.addProperty("side", side);
        return out;
    }

    private static JsonObject textPage(String source, int offset) {
        checkOffset(offset, source.length());
        if (offset < source.length() && Character.isLowSurrogate(source.charAt(offset)))
            throw new IllegalArgumentException("Invalid character offset");
        int end = boundary(source, offset + PAGE_CHARS / 2);
        var out = cursor(offset, end, source.length());
        out.addProperty("text", source.substring(offset, end));
        return out;
    }

    static JsonObject threads(ReviewData data, String path, int offset, boolean unresolvedOnly, long commentId) {
        var messages = new ArrayList<Message>();
        for (Note root : data.notes()) {
            if (unresolvedOnly && root.resolved()) continue;
            if (!path.isBlank()) {
                var file = data.file(root.anchor());
                if (file == null || !path.equals(file.path())) continue;
            }
            collect(messages, root, root, 0);
        }
        if (commentId!=0) {
            for (Message message : messages) {
                var note = message.note();
                if (note.id()==commentId) return messageText(note.id(),note.version(),note.text(),offset);
            }
            throw new AgentBridge.Refused("Unknown comment in this selection.");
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

    static JsonObject drafts(ReviewData data, int offset, long draftId) {
        if (draftId!=0) {
            for (Draft draft : data.drafts())
                if (draft.id()==draftId) return messageText(draft.id(),draft.version(),draft.text(),offset);
            throw new AgentBridge.Refused("Unknown draft. List drafts again.");
        }
        var out = page(data.drafts(), offset, d -> {
            // Draft.author is the account slug. The owner is always the authenticated user.
            var item = comment(d.id(), d.version(), "me", d.text(), d.parentId());
            text(item, "severity", d.severity(), 32);
            anchor(item, data, d.anchor());
            return item;
        });
        out.addProperty("available", data.draftsAvailable());
        return out;
    }

    private static JsonObject messageText(long id, int version, String body, int offset) {
        var out = textPage(body,offset);
        out.addProperty("id",id);
        out.addProperty("version",version);
        return out;
    }

    private static JsonObject comment(long id, int version, String author, String body, long parentId) {
        var item = new JsonObject();
        item.addProperty("id", id);
        item.addProperty("version", version);
        if (parentId > 0) item.addProperty("parentId", parentId);
        text(item, "author", author, 128);
        text(item, "text", body, COMMENT_PREVIEW);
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
