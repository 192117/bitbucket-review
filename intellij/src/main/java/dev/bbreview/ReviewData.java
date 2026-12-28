package dev.bbreview;

import java.util.*;

record Row(Connection connection, Pull pull, Person me) {}

record ReviewData(Row row, Changes changes, List<Note> notes, List<ReviewEvent> events,
                  List<Draft> drafts, boolean draftsAvailable) {
    ReviewData(Row row, Changes changes, List<Note> notes, List<ReviewEvent> events) {
        this(row, changes, notes, events, List.of(), false);
    }
    boolean canDecide() {
        return pull().open() && !pull().draft() && row.me()!=null && !row.me().slug().isBlank()
            && !pull().author().slug().isBlank() && !row.me().slug().equalsIgnoreCase(pull().author().slug());
    }
    boolean pendingReply(Note n) {
        return drafts.stream().anyMatch(d -> n.contains(d.parentId()));
    }
    ReviewData(Row row, Changes changes, List<Note> notes) { this(row, changes, notes, List.of()); }
    boolean isFor(Row other) {
        return connection().equals(other.connection()) && pull().id() == other.pull().id();
    }
    Pull pull() { return row.pull(); }
    Connection connection() { return row.connection(); }

    boolean sameVersions(ReviewData other) {
        return other != null && connection().equals(other.connection()) && sameCommits(pull(), other.pull())
            && changes.range()==other.changes.range() && changes.from().equals(other.changes.from()) && changes.to().equals(other.changes.to());
    }

    static boolean sameCommits(Pull a, Pull b) {
        return a.id() == b.id() && a.repositoryId()==b.repositoryId() && Objects.equals(a.sourceHash(), b.sourceHash())
            && Objects.equals(a.targetHash(), b.targetHash()) && Objects.equals(a.sourceProject(), b.sourceProject())
            && Objects.equals(a.sourceRepo(), b.sourceRepo()) && Objects.equals(a.state(), b.state())
            && Objects.equals(a.sourceBranch(), b.sourceBranch()) && Objects.equals(a.targetBranch(), b.targetBranch())
            && a.draft() == b.draft();
    }

    boolean current(Anchor a) {
        return !changes.range() && a != null && !a.orphaned() && !a.from().isBlank() && !a.to().isBlank()
            && a.from().equals(changes.from()) && a.to().equals(changes.to());
    }

    Change file(Anchor a) {
        if (a == null || a.path().isEmpty()) return null;
        for (Change c : changes.files()) if (c.path().equals(a.path())) return c;
        for (Change c : changes.files()) if (a.path().equals(c.oldPath())) return c;
        return null;
    }

    List<Note> forFile(Change file) {
        return notes.stream().filter(n -> {
            Anchor a = n.anchor();
            if (!current(a) || !(file.path().equals(a.path()) || a.path().equals(file.oldPath()))) return false;
            return file.equals(file(a)); // A renamed path may also have been reused by a new file.
        }).toList();
    }

    static boolean matches(Row row, String query, int filter) {
        Pull p = row.pull();
        String me = row.me() == null ? "" : row.me().slug();
        if (filter != 0 && me.isBlank()) return false;
        if (filter == 1 && p.reviewers().stream().noneMatch(r -> me.equalsIgnoreCase(r.slug()))) return false;
        if (filter == 2 && !me.equalsIgnoreCase(p.author().slug())) return false;
        String q = query.strip().toLowerCase(Locale.ROOT);
        if (q.matches("#?[0-9]+")) return String.valueOf(p.id()).equals(q.replace("#",""));
        String text = p.title() + " " + p.author().name() + " " + p.author().slug() + " " + p.sourceBranch()
            + " " + p.targetBranch() + " " + row.connection().repo();
        return text.toLowerCase(Locale.ROOT).contains(q)
            || p.reviewers().stream().anyMatch(r -> (r.name()+" "+r.slug()).toLowerCase(Locale.ROOT).contains(q));
    }

    String markKey(Change c) {
        Connection a = connection();
        String key = String.join("\0", a.server(), a.login(), a.project(), a.repo(), String.valueOf(pull().id()),
            c.path(), c.oldPath(), c.type(), "ADD".equals(c.type()) ? "" : c.beforeId().isBlank() ? changes.from() : c.beforeId(),
            "DELETE".equals(c.type()) ? "" : c.afterId().isBlank() ? changes.to() : c.afterId());
        if (changes.range()) key += "\0commit\0"+changes.from()+"\0"+changes.to();
        return UUID.nameUUIDFromBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    static String shortHash(String hash) { return hash.substring(0, Math.min(9,hash.length())); }
    static String state(String status) {
        return switch (status) {
            case "APPROVED" -> "Одобрено";
            case "NEEDS_WORK" -> "Нужны правки";
            case "UNAPPROVED" -> "Ожидает ревью";
            default -> "Статус неизвестен";
        };
    }

    static String shortName(String name) {
        String[] parts = name.strip().split("\\s+");
        if (parts.length != 3 || !name.matches("[\\p{IsCyrillic}\\s-]+")) return name;
        return parts[0]+" "+Character.toUpperCase(parts[1].charAt(0))+". "+Character.toUpperCase(parts[2].charAt(0))+".";
    }

    String shortPlace(Anchor a) {
        if (a == null) return place(null);
        String path = a.path();
        int slash = path.lastIndexOf('/');
        while (slash >= 0) {
            String suffix = path.substring(slash+1);
            if (changes.files().stream().noneMatch(f -> !f.path().equals(path)
                && (f.path().equals(suffix) || f.path().endsWith("/"+suffix)))) break;
            slash = path.lastIndexOf('/',slash-1);
        }
        return place(a).substring(slash+1);
    }

    static String place(Anchor a) {
        if (a == null) return "Общий комментарий";
        if (a.line() <= 0) return a.path();
        return a.path() + ":" + a.line() + ("FROM".equals(a.side()) ? " · слева" : " · справа");
    }
}
