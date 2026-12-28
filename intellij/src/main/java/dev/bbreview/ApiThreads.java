package dev.bbreview;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Split one paged activity stream into review events and current discussion trees. */
final class ApiThreads {
    private final Map<Long, ReviewEvent> events = new LinkedHashMap<>();
    private final Map<Long, Note> notes = new LinkedHashMap<>();
    private final Map<Long, Long> parents = new HashMap<>();
    private final Set<Long> deleted = new HashSet<>();

    void accept(JsonObject activity) throws IOException {
        String action = Bitbucket.str(activity, "action");
        long id = Bitbucket.number(activity, "id");
        if (id > 0 && !action.isBlank() && !"COMMENTED".equals(action)) {
            String author = Bitbucket.person(Bitbucket.obj(activity, "user"), "").name();
            String details = "RESCOPED".equals(action) ? commitCounts(activity) : "";
            events.putIfAbsent(id, new ReviewEvent(id, Bitbucket.number(activity, "createdDate"), author, action, details));
        }
        JsonObject comment = Bitbucket.obj(activity, "comment");
        if (comment.isEmpty()) return;
        if ("DELETED".equals(Bitbucket.str(activity, "commentAction"))) {
            deleted.add(Bitbucket.number(comment, "id"));
        }
        JsonObject anchor = Bitbucket.obj(activity, "commentAnchor");
        read(comment, 0, anchor, 0);
    }

    private static String commitCounts(JsonObject activity) {
        long added = Bitbucket.number(Bitbucket.obj(activity, "added"), "total");
        long removed = Bitbucket.number(Bitbucket.obj(activity, "removed"), "total");
        if (added <= 0 && removed <= 0) return "";
        return "Коммиты" + (added > 0 ? " +" + added : "") + (removed > 0 ? " −" + removed : "");
    }

    private void read(JsonObject message, long nestedParent, JsonObject anchor, int depth) throws IOException {
        if (pending(message)) return;
        if (depth > 64) throw new IOException("Слишком много уровней вложенности обсуждений.");
        long id = Bitbucket.number(message, "id");
        if (id <= 0) return;
        long parentId = Bitbucket.number(Bitbucket.obj(message, "parent"), "id");
        if (parentId <= 0) parentId = nestedParent;
        if (parentId > 0 && parentId != id) parents.put(id, parentId);
        Note previous = notes.get(id);
        int version = (int) Bitbucket.number(message,"version");
        if (anchor.isEmpty()) anchor = Bitbucket.obj(message, "anchor");
        Anchor position = anchor.isEmpty() ? null : anchor(anchor);
        if (previous == null || version > previous.version()) {
            if (position == null && previous != null) position = previous.anchor();
            notes.put(id, new Note(id, version, Bitbucket.person(Bitbucket.obj(message,"author"), "").name(),
                Bitbucket.str(message,"text"), Bitbucket.number(message,"createdDate"),
                Bitbucket.flag(message,"threadResolved"), message.has("version") && message.has("threadResolved")
                    && Bitbucket.flag(Bitbucket.obj(message, "permittedOperations"),"transitionable"),
                position, List.of()));
        } else if (position != null && previous.anchor() == null) {
            notes.put(id, copy(previous, position, List.of()));
        }
        if ("DELETED".equals(Bitbucket.str(message, "state"))) deleted.add(id);
        for (JsonElement reply : Bitbucket.array(message, "comments")) {
            if (reply.isJsonObject()) read(reply.getAsJsonObject(), id, new JsonObject(), depth + 1);
        }
    }

    static boolean pending(JsonObject comment) {
        return "PENDING".equals(Bitbucket.str(comment,"state")) || Bitbucket.flag(comment,"pending");
    }

    static Anchor anchor(JsonObject a) {
        String path = Bitbucket.path(a, "path");
        int line = (int) Bitbucket.number(a, "line");
        String type = Bitbucket.str(a, "diffType");
        boolean stale = Bitbucket.flag(a, "orphaned") || (!type.isBlank() && !"EFFECTIVE".equals(type));
        return new Anchor(path, line, Bitbucket.str(a, "fileType"), Bitbucket.str(a, "lineType"),
            Bitbucket.str(a, "fromHash"), Bitbucket.str(a, "toHash"), stale);
    }

    Activity result() throws IOException {
        Map<Long, List<Long>> children = new HashMap<>();
        for (long id : notes.keySet()) {
            long parent = parents.getOrDefault(id, 0L);
            children.computeIfAbsent(notes.containsKey(parent) ? parent : 0L, ignored -> new ArrayList<>()).add(id);
        }
        List<Note> result = build(0L, children, 0);
        if (!children.isEmpty()) throw new IOException("Некорректная связь ответов в обсуждении Bitbucket.");
        List<ReviewEvent> timeline = events.values().stream()
            .sorted(Comparator.comparingLong(ReviewEvent::created).thenComparingLong(ReviewEvent::id)).toList();
        return new Activity(result, timeline);
    }

    private List<Note> build(long parentId, Map<Long, List<Long>> children, int depth) throws IOException {
        if (depth > 64) throw new IOException("Слишком много уровней вложенности обсуждений.");
        List<Long> childIds = children.remove(parentId);
        if (childIds == null) return List.of();
        List<Note> result = new ArrayList<>();
        for (long id : childIds) {
            Note note = notes.get(id);
            List<Note> replies = build(id, children, depth + 1);
            if (deleted.contains(id)) {
                if (!replies.isEmpty()) result.add(new Note(id, note.version(), "", "Комментарий удалён",
                    note.created(), note.resolved(), false, note.anchor(), replies));
            } else {
                result.add(copy(note, note.anchor(), replies));
            }
        }
        result.sort(Comparator.comparingLong(Note::created).thenComparingLong(Note::id));
        return List.copyOf(result);
    }

    private static Note copy(Note n, Anchor anchor, List<Note> replies) {
        return new Note(n.id(), n.version(), n.author(), n.text(), n.created(), n.resolved(),
            n.transitionable(), anchor, replies);
    }
}
