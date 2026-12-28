package dev.bbreview;

import java.io.IOException;
import java.util.LinkedHashMap;

/** One open PR. Cache only immutable file pairs and checked line anchors, never the review state. */
final class DiffCache {
    private static final long LIMIT = 8L * 1024 * 1024;
    private record Key(String from, String to, boolean range, Change file) {}
    private final LinkedHashMap<Key,FileDiff> files = new LinkedHashMap<>(16,0.75f,true);
    private long weight;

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
