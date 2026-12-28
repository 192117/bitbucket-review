package dev.bbreview;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Read-only MCP projection. Only the per-file JSON API supplies anchors for writes. */
record AgentDiff(Change file, List<Line> lines, boolean truncated) {
    record Line(int line, String side, String type, String text) {}
    private static final Pattern HEADER = Pattern.compile("(?m)^diff --git ([^\r\n]*)");
    private static final Pattern INDEX = Pattern.compile("index ([a-fA-F0-9]{4,64})\\.\\.([a-fA-F0-9]{4,64})(?: [0-7]{6})?");
    private static final Pattern HUNK = Pattern.compile("@@ -(\\d{1,8})(?:,(\\d{1,8}))? \\+(\\d{1,8})(?:,(\\d{1,8}))? @@(?: .*)?");

    // Match the exact pair of paths from /changes, including spaces. Ambiguity falls back per file.
    static Map<Change,AgentDiff> parse(List<Change> files, String patch) {
        Map<String,Change> names = new HashMap<>();
        for (Change file : files) {
            if ("SUBMODULE".equals(file.type())) continue;
            for (String name : List.of("a/"+file.oldPath()+" b/"+file.path(),
                    "src://"+file.oldPath()+" dst://"+file.path())) {
                if (names.containsKey(name)) names.put(name,null);
                else names.put(name,file);
            }
        }
        var result = new HashMap<Change,AgentDiff>();
        var seen = new HashSet<Change>();
        var headers = HEADER.matcher(patch);
        int budget = 100_000;
        boolean more = headers.find();
        while (more) {
            int start = headers.start();
            String name = headers.group(1);
            Change file = names.get(name);
            more = headers.find();
            int end = more ? headers.start() : patch.length();
            if (file==null) continue;
            if (!seen.add(file)) {
                result.remove(file);
                continue;
            }
            if (budget<=0 || end-start>Bitbucket.MAX_FILE_BYTES || patch.charAt(end-1)!='\n') continue;
            var diff = block(file,name.startsWith("src://"),patch.substring(start,end),budget);
            if (diff!=null) {
                result.put(file,diff);
                budget -= diff.lines.size();
            }
        }
        return result;
    }

    private static AgentDiff block(Change file, boolean bitbucket, String block, int budget) {
        if (block.indexOf('\0')>=0) return null;
        var rows = block.lines().iterator();
        rows.next();
        boolean add = "ADD".equals(file.type()) || "COPY".equals(file.type()) && file.oldPath().equals(file.path());
        boolean delete = "DELETE".equals(file.type());
        String left = add ? "/dev/null" : (bitbucket ? "src://" : "a/")+file.oldPath();
        String right = delete ? "/dev/null" : (bitbucket ? "dst://" : "b/")+file.path();
        boolean indexed = false;
        while (rows.hasNext()) {
            String row = rows.next();
            if (label(row,"--- "+left)) {
                if (!indexed || !rows.hasNext() || !label(rows.next(),"+++ "+right)) return null;
                return hunks(file,rows,add,delete,budget);
            }
            var index = INDEX.matcher(row);
            if (index.matches()) {
                if (indexed || !matches(file.beforeId(),index.group(1),add)
                        || !matches(file.afterId(),index.group(2),delete)) return null;
                indexed = true;
            } else if (!(add && row.matches("new file mode [0-7]{6}"))
                    && !(delete && row.matches("deleted file mode [0-7]{6}"))
                    && !row.matches("(?:dis)?similarity index \\d{1,3}%")
                    && !row.equals("rename from "+file.oldPath()) && !row.equals("rename to "+file.path())
                    && !row.equals("copy from "+file.oldPath()) && !row.equals("copy to "+file.path())) return null;
        }
        return null;
    }

    private static boolean label(String row, String expected) {
        return row.equals(expected) || row.equals(expected+"\t");
    }

    private static boolean matches(String id, String prefix, boolean absent) {
        if (absent) return prefix.matches("0+");
        return !prefix.matches("0+") && (!id.matches("(?i)[a-f0-9]{40}|[a-f0-9]{64}")
            || id.regionMatches(true,0,prefix,0,prefix.length()));
    }

    private static AgentDiff hunks(Change file, Iterator<String> rows, boolean add, boolean delete, int budget) {
        var lines = new ArrayList<Line>();
        int old=0, next=0, oldEnd=0, nextEnd=0;
        boolean changed=false, markerAllowed=false;
        while (rows.hasNext()) {
            String row = rows.next();
            if (row.startsWith("@@")) {
                var h = HUNK.matcher(row);
                if (!h.matches() || old!=oldEnd || next!=nextEnd || !lines.isEmpty() && !changed) return null;
                old = Integer.parseInt(h.group(1));
                next = Integer.parseInt(h.group(3));
                int n = h.group(2)==null ? 1 : Integer.parseInt(h.group(2));
                int m = h.group(4)==null ? 1 : Integer.parseInt(h.group(4));
                if (n==0) old++;
                if (m==0) next++;
                if (old<1 || next<1 || old<oldEnd || next<nextEnd || old-oldEnd!=next-nextEnd
                        || add && n!=0 || delete && m!=0 || n+m==0 || n+m>budget-lines.size()) return null;
                oldEnd = old+n;
                nextEnd = next+m;
                changed = markerAllowed = false;
            } else if (markerAllowed && row.equals("\\ No newline at end of file")) {
                markerAllowed=false;
            } else {
                if (row.isEmpty() || " +-".indexOf(row.charAt(0))<0) return null;
                char kind = row.charAt(0);
                String text = row.substring(1);
                if (kind!='+') lines.add(new Line(old++,"FROM",kind=='-' ? "REMOVED" : "CONTEXT",text));
                if (kind!='-') lines.add(new Line(next++,"TO",kind=='+' ? "ADDED" : "CONTEXT",text));
                if (old>oldEnd || next>nextEnd) return null;
                markerAllowed=true;
                changed |= kind!=' ';
            }
        }
        if (!changed || old!=oldEnd || next!=nextEnd) return null;
        return new AgentDiff(file,List.copyOf(lines),false);
    }

    static AgentDiff from(FileDiff file) {
        var before = new Lines(file.before());
        var after = new Lines(file.after());
        var anchors = new DiffAnchors(file);
        var lines = new ArrayList<Line>();
        for (Anchor a : file.lines()) {
            if (!anchors.matches(a) || a.line()<1) throw new IllegalArgumentException("Invalid PR line");
            lines.add(new Line(a.line(),a.side(),a.type(),("FROM".equals(a.side()) ? before : after).at(a.line())));
        }
        return new AgentDiff(file.file(),List.copyOf(lines),file.truncated());
    }

    private static final class Lines {
        private final Iterator<String> lines;
        private int line;

        Lines(String text) { lines = text.lines().iterator(); }

        String at(int number) {
            if (number<=line) throw new IllegalArgumentException("Unordered PR lines");
            while (++line<number) lines.next();
            return lines.next();
        }
    }
}
