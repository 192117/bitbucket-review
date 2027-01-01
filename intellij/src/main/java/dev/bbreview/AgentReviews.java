package dev.bbreview;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.UUID;

/** Owned by one review window on the EDT. Never switch tabs or bind a background PR to a checkout. */
final class AgentReviews {
    private final LinkedHashMap<String,Entry> entries = new LinkedHashMap<>(8,0.75f,true);
    boolean writing;

    record Entry(String id, AgentScope scope, ReviewPanel.Snapshot snapshot, DiffCache diffs) {
        ReviewData checked(Bitbucket api, AgentBridge.Access access) throws IOException {
            var data = snapshot.data();
            var pull = api.pull(data.pull().id());
            api.verifyUser(data.row().me());
            if (!ReviewData.sameCommits(data.pull(),pull) || data.pull().version()!=pull.version()) throw stale();
            if (access==AgentBridge.Access.READ) return data;
            var drafts = api.drafts(pull,data.row().me());
            return new ReviewData(data.row(),data.changes(),data.notes(),data.events(),drafts,true);
        }
    }

    void clear() { entries.clear(); }

    Entry remember(AgentScope scope, ReviewPanel.Snapshot snapshot) {
        var entry = new Entry("bg-"+UUID.randomUUID(),scope,snapshot,new DiffCache());
        entries.values().removeIf(old -> old.snapshot().data().isFor(snapshot.data().row()));
        entries.put(entry.id(),entry);
        if (entries.size()>8) entries.pollFirstEntry();
        return entry;
    }

    Entry lookup(String id, AgentScope scope, AgentBridge.Access access) {
        var entry = entries.get(id);
        if (entry==null || !scope.equals(entry.scope())) throw stale();
        var data = entry.snapshot().data();
        if (access!=AgentBridge.Access.READ && (!data.pull().open() || data.row().me()==null ||
                !Settings.writeEnabled(data.connection())))
            throw new AgentBridge.Refused("Read-only account or closed PR. Check Bitbucket settings.");
        return entry;
    }

    private static AgentBridge.Refused stale() {
        return new AgentBridge.Refused("Background PR or access changed. Call bb_get_pull_request again.");
    }
}
