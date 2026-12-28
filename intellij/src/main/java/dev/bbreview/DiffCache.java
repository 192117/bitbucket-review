package dev.bbreview;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/** One open PR. Cache only immutable file pairs and checked line anchors, never the review state. */
final class DiffCache {
    private static final long LIMIT = 8L * 1024 * 1024;
    private record Key(String from, String to, boolean range, Change file) {}
    private final LinkedHashMap<Key,FileDiff> files = new LinkedHashMap<>(16,0.75f,true);
    private long weight;
    private Map<Change,AgentDiff> patch;
    private AgentDiff lastFallback;

    interface PatchLoader {
        Map<Change,AgentDiff> read() throws IOException;
    }

    AgentDiff agent(Changes revisions, Change file, PatchLoader source, Loader fallback)
            throws IOException, InterruptedException {
        if (revisions.range()) return AgentDiff.from(load(revisions,file,fallback));
        // The lifetime of this cache is one full PR comparison. Coalesce concurrent first reads.
        synchronized (this) {
            if (patch==null) patch = source.read();
            var result = patch.get(file);
            if (result!=null) return result;
            if (lastFallback!=null && lastFallback.file().equals(file)) return lastFallback;
        }
        var full = load(revisions,file,fallback);
        var result = AgentDiff.from(full);
        if (!full.truncated() && weightOf(full)<=LIMIT) {
            synchronized (this) { lastFallback = result; }
        }
        return result;
    }

    interface Loader {
        FileDiff read() throws IOException, InterruptedException;
    }

    FileDiff load(Changes revisions, Change file, Loader source) throws IOException, InterruptedException {
        var key = new Key(revisions.from(),revisions.to(),revisions.range(),file);
        synchronized (files) {
            var cached = files.get(key);
            if (cached!=null) return cached;
        }
        // Never block another file on network I/O. Failed/partial reads stay retryable.
        var result = source.read();
        if (result.truncated() || weightOf(result)>LIMIT || Thread.currentThread().isInterrupted()) return result;
        synchronized (files) {
            if (files.putIfAbsent(key,result)==null) weight+=weightOf(result);
            while (files.size()>16 || weight>LIMIT) weight-=weightOf(files.pollFirstEntry().getValue());
        }
        return result;
    }

    private static long weightOf(FileDiff diff) {
        return 2L*(diff.before().length()+diff.after().length()) + 128L*diff.lines().size();
    }
}
