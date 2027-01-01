package dev.bbreview;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Isolated HTTPS contract test. No credentials, trust stores or servers from the developer's IDE. */
public final class ApiTest {
    private static final String API = "/ctx/rest/api/1.0";
    private static final String REPO = API + "/projects/TEST/repos/demo";
    private static final String PRS = REPO + "/pull-requests";
    private static final String PR = PRS + "/12";
    private static final String OTHER_REPO = API + "/projects/OTHER/repos/demo";
    private static final String OTHER_PRS = OTHER_REPO + "/pull-requests";
    private static final String OTHER_PR = OTHER_PRS + "/12";
    private static final String HEAD = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String PREVIOUS = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final String BASE = "cccccccccccccccccccccccccccccccccccccccc";
    private static final String FILE = "dir/a%20%2B.py";
    private static final byte[] BINARY = {(byte)0x89,0,13,10,1,2,(byte)0xff};
    private static final String USER = """
        {"slug":"reviewer","name":"reviewer","displayName":"Reviewer","id":51}
        """;
    private static final String PULL = """
        {"id":12,"version":3,"state":"OPEN","title":"Review","updatedDate":55,"createdDate":33,
         "properties":{"commentCount":4,"openTaskCount":2},
         "fromRef":{"id":"refs/heads/topic","latestCommit":"head","repository":{"id":17,"slug":"fork","project":{"key":"~dev"}}},
         "toRef":{"displayId":"main","latestCommit":"target","repository":{"id":11,"slug":"demo","project":{"key":"TEST"}}},
         "author":{"user":{"slug":"author"}},"reviewers":[{"user":{"slug":"reviewer"},"status":"NEEDS_WORK"}]}
        """;
    private static final String OTHER_PULL = PULL.replace("\"TEST\"", "\"OTHER\"").replace("\"id\":11", "\"id\":22")
        .replace("NEEDS_WORK", "UNAPPROVED").replace("\"title\":\"Review\"", "\"title\":\"Secondary\",\"description\":\"TASK-42\"");
    private static final String CHANGES = """
        {"fromHash":"base","toHash":"head","isLastPage":true,"values":[
         {"type":"MOVE","srcPath":{"components":["src","b.py"]},"path":{"toString":"dir/a +.py"},
          "fromContentId":"blob1","contentId":"blob2"}]}
        """;
    private static final String DIFF = """
        {"fromHash":"base","toHash":"head","diffs":[
         {"source":{"toString":"src/b.py"},"destination":{"toString":"dir/a +.py"},"hunks":[{"segments":[
          {"type":"CONTEXT","lines":[{"source":1,"destination":1}]},
          {"type":"REMOVED","lines":[{"source":2,"destination":2}]},
          {"type":"ADDED","lines":[{"source":3,"destination":2},{"source":3,"destination":3}]}
         ]}]}]}
        """;
    private static final String EVENTS = """
        {"values":[
         {"id":25,"action":"APPROVED","user":{"displayName":"Reviewer"},"createdDate":550},
         {"id":24,"action":"REVIEWED","user":{"name":"dev"},"createdDate":500},
         {"id":23,"action":"RESCOPED","user":{"slug":"author"},"createdDate":450,
          "added":{"total":3,"commits":[]},"removed":{"total":1,"commits":[]}},
         {"action":"COMMENTED","comment":{"id":7,"text":"reply","parent":{"id":4},"version":1}},
         {"action":"COMMENTED","commentAction":"DELETED","comment":{"id":9}}],
         "isLastPage":false,"nextPageStart":77}
        """;
    private static final String MORE_EVENTS = """
        {"values":[
         {"id":23,"action":"RESCOPED","createdDate":450},
         {"id":22,"action":"COMMENTED","createdDate":440},
         {"id":21,"action":"OPENED","user":{"displayName":"Author"},"createdDate":33},
         {"action":"COMMENTED","comment":{"id":9,"text":"hidden"}},
         {"action":"COMMENTED","comment":{"id":4,"version":3,"text":"top","threadResolved":false,
          "author":{"displayName":"Alice"},"createdDate":100,"permittedOperations":{"transitionable":true},
          "comments":[{"id":7,"version":0,"text":"old"}]},
          "commentAnchor":{"diffType":"EFFECTIVE","path":"dir/a +.py","line":2,"lineType":"REMOVED",
           "fileType":"FROM","fromHash":"base","toHash":"head"}},
         {"action":"COMMENTED","comment":{"id":5,"text":"file","createdDate":200},
          "commentAnchor":{"path":"dir/a +.py","orphaned":true}},
         {"action":"COMMENTED","comment":{"id":6,"text":"general","createdDate":300}}
         ],"isLastPage":true}
        """;
    private static final String AUTH = "Basic " + Base64.getEncoder().encodeToString("reviewer:sample-token".getBytes(UTF_8));

    private volatile String mode = "";
    private volatile int writes;
    private volatile int requests;
    private record RawGate(boolean fail, CountDownLatch arrived, CountDownLatch release) {}
    private volatile RawGate gate;
    private volatile int escaped;
    private volatile Throwable serverFailure;
    private volatile JsonObject lastWrite;
    private volatile String posted;
    private boolean resolved;
    private final java.util.List<JsonObject> pending = new java.util.ArrayList<>();
    private final java.util.List<JsonObject> otherPending = new java.util.ArrayList<>();
    private int nextId = 100;
    private String decision = "NEEDS_WORK";

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("--demo")) {
            new ApiTest().serveDemo();
            return;
        }
        new ApiTest().run();
        System.out.println("ApiTest OK");
    }

    private HttpsServer openServer(SSLContext tls) throws IOException {
        var server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        // Interactive requests can change draft state. Serialize those, but preserve
        // concurrent raw-file reads in the contract tests.
        // The 251 leak detector mistakes JBR 21's process-wide virtual socket pollers for server threads.
        if (!mode.equals("demo")) server.setExecutor(Thread.ofPlatform().name("test-https-", 0)::start);
        server.createContext("/", this::handle);
        server.start();
        return server;
    }

    HttpsServer openDemo() throws Exception {
        mode = "demo";
        return openServer(localCertificate().context());
    }

    void advanceTarget() { mode = "stale"; }
    int writeCount() { return writes; }

    private void serveDemo() throws Exception {
        var server = openDemo();
        try {
            String base = "https://127.0.0.1:" + server.getAddress().getPort() + "/ctx";
            try (var client = api(base, true)) {
                check(client.pulls().size() == 1, "demo inbox");
                check(client.pull(12).id() == 12, "demo PR");
            }
            System.out.println("Synthetic Bitbucket: " + base + "  TEST/demo  reviewer / sample-token");
            System.out.println("Use only in the sandbox. Press Enter to stop.");
            System.in.read();
        } finally {
            server.stop(0);
        }
    }

    private void run() throws Exception {
        SSLContext original = SSLContext.getDefault();
        ProxySelector proxy = ProxySelector.getDefault();
        var certificate = localCertificate();
        HttpsServer server = openServer(certificate.context());
        try {
            ProxySelector.setDefault(ProxySelector.of(null));
            String base = "https://127.0.0.1:" + server.getAddress().getPort() + "/ctx";
            expect("HTTPS", () -> api("http://127.0.0.1", false));
            expect("HTTPS", () -> api(base + "/%2E%2e", false));
            expect("HTTPS", () -> api(base + "?secret=not-allowed", false));
            try (Bitbucket secure = api(base, false); Bitbucket relaxed = api(base, true)) {
                expect("TLS", secure::pulls);
                check(requests == 0, "credentials sent before TLS validation");
                check(relaxed.testConnection().contains("8.19.0"), "diagnostic");
                expect("TLS", secure::pulls);
                check(SSLContext.getDefault() == original, "global trust changed");
                checkReadsAndWrites(relaxed);
                checkHistory(relaxed);
                Connection connection = new Connection(base,"TEST","demo","reviewer",true,"","origin");
                checkCatalog(relaxed, connection);
                checkBackgroundReviews(relaxed, connection);
                checkDrafts(relaxed, connection);
                checkUpdateDraft(relaxed, connection);
                checkDeleteDraft(relaxed, connection);
                checkAttachments(relaxed,connection);
                checkErrors(relaxed);
            }
            mode = "withoutHeaders";
            try (Bitbucket anonymous = api(base, true)) { check(anonymous.me() == null, "a public profile is not proof"); }
            mode = "whoami";
            try (Bitbucket whoami = api(base, true)) { check(whoami.me().slug().equals("reviewer"), "whoami fallback"); }
            mode = "onlyId";
            try (Bitbucket id = api(base, true)) { check(id.me().name().equals("Reviewer"), "ID and profile"); }
            mode = "";
            try (Bitbucket secure = api(base, false)) { expect("TLS", secure::pulls); }
            // Exercise both the default JSSE context and the legacy headless system trust store.
            SSLContext.setDefault(certificate.context());
            try (var store = certificate.trustLocally(); Bitbucket secure = api(base, false)) {
                check(secure.pulls().size() == 2, "trusted TLS");
            }
            try (Bitbucket first = api(base,true); Bitbucket second = api(base,true)) {
                mode = "429";
                expect("90 с.",first::pulls);
                int sent = requests;
                mode = "";
                expect("429",second::pulls);
                check(requests==sent,"another client did not retry during Retry-After");
            }
            check(escaped == 0, "redirect escaped context");
            if (serverFailure != null) throw new AssertionError(serverFailure);
        } finally {
            server.stop(0);
            SSLContext.setDefault(original);
            ProxySelector.setDefault(proxy);
        }
    }

    private static Bitbucket api(String base, boolean relaxed) throws IOException {
        return new Bitbucket(new Connection(base,"TEST","demo","reviewer",relaxed,"","origin"), "sample-token");
    }

    private void checkCatalog(Bitbucket api, Connection connection) throws IOException {
        var settings = new Settings.Data();
        var local = new AgentScope(connection, settings, "");
        var selected = new AgentScope(connection, settings, "OTHER");
        var all = new AgentScope(connection, settings, "*");
        int sent = requests;
        int count = writes;
        check(AgentCatalog.projects(api, local, "test", 0).getAsJsonArray("items").size() == 1, "local project");
        check(AgentCatalog.repositories(api, local, "", "", 0).getAsJsonArray("items").size() == 1, "local repository");
        for (Call denied : List.<Call>of(
                () -> AgentCatalog.repositories(api, selected, "TEST", "", 0),
                () -> AgentCatalog.search(api, local, "TEST", "other", "", "MINE", "OPEN", 0),
                () -> AgentCatalog.search(api, all, "..", "demo", "", "ALL", "OPEN", 0),
                () -> AgentCatalog.search(api, all, "", "", "", "ALL", "OPEN", 0))) {
            try { denied.run(); throw new AssertionError("MCP scope accepted an invalid request"); }
            catch (AgentBridge.Refused expected) { }
        }
        check(requests == sent, "local directory and invalid scope never contact Bitbucket");
        var first = AgentCatalog.search(api, local, "", "", "#13", "ALL", "OPEN", 0);
        check(first.getAsJsonArray("items").size() == 0 && first.get("nextOffset").getAsInt() == 10 &&
            requests == sent + 1, "keep server cursor after filtering an entire page");
        var last = AgentCatalog.search(api, local, "", "", "#13", "ALL", "OPEN", 10);
        var hit = last.getAsJsonArray("items").get(0).getAsJsonObject();
        check(!last.has("nextOffset") && hit.get("id").getAsInt() == 13 && !hit.has("reviewId"), "search summary");
        var projects = AgentCatalog.projects(api, selected, "", 0);
        check(projects.getAsJsonArray("items").size() == 1 && !projects.toString().contains("TEST"), "filtered projects");
        check(AgentCatalog.repositories(api, all, "", "demo", 0).getAsJsonArray("items").size() == 2, "same slug");
        var repos = AgentCatalog.repositories(api, selected, "OTHER", "", 0);
        check(repos.getAsJsonArray("items").size() == 1 && !repos.toString().contains("TEST"), "selected repositories");
        var both = AgentCatalog.search(api, all, "", "", "topic", "PARTICIPATING", "OPEN", 0);
        check(both.getAsJsonArray("items").size() == 2 && !both.toString().contains("https://"), "both PRs with id 12");
        var scoped = AgentCatalog.search(api, selected, "", "", "", "PARTICIPATING", "OPEN", 0);
        check(scoped.getAsJsonArray("items").size() == 1 && !scoped.toString().contains("TEST"), "dashboard scope");
        var awaiting = AgentCatalog.search(api, selected, "", "", "task-42", "AWAITING_MY_REVIEW", "OPEN", 0);
        check(awaiting.getAsJsonArray("items").size() == 1 && !awaiting.toString().contains("TEST"), "pending review");
        var mine = AgentCatalog.search(api, all, "", "", "", "MINE", "OPEN", 0);
        check(mine.getAsJsonArray("items").size() == 1 && !mine.toString().contains("OTHER"), "author dashboard");
        var target = AgentCatalog.search(api, selected, "OTHER", "demo", "secondary", "ALL", "OPEN", 0);
        check(target.getAsJsonArray("items").size() == 1, "direct search by target repository");
        mode = "mixed";
        var merged = AgentCatalog.search(api, selected, "OTHER", "demo", "", "PARTICIPATING", "MERGED", 0)
            .getAsJsonArray("items");
        check(merged.size() == 1 && merged.get(0).getAsJsonObject().get("id").getAsInt() == 15,
            "dashboard filtered by scope, target repository and state");
        mode = "loop";
        expect("неполный", () -> AgentCatalog.search(api, local, "", "", "", "ALL", "OPEN", 0));
        mode = "missingCursor";
        expect("неполный", () -> AgentCatalog.projects(api, all, "", 0));
        mode = "otherUser";
        expect("Аккаунт", () -> AgentCatalog.projects(api, all, "", 0));
        mode = "";
        check(writes == count, "catalogue is read only");
    }

    private void checkBackgroundReviews(Bitbucket api, Connection connection) throws IOException {
        var scope = new AgentScope(connection,new Settings.Data(),"TEST,OTHER");
        var reviews = new AgentReviews();
        var test = reviews.remember(scope,ReviewPanel.loadSnapshot(api,connection,12,false));
        var target = scope.target("OTHER","demo");
        try (var other = new Bitbucket(target,"sample-token")) {
            var second = reviews.remember(scope,ReviewPanel.loadSnapshot(other,target,12,false));
            check(!test.id().equals(second.id()), "same number in separate projects");
            var data = reviews.lookup(second.id(),scope,AgentBridge.Access.READ).checked(other,AgentBridge.Access.DRAFTS);
            check(data.pull().title().equals("Secondary") && data.drafts().isEmpty(), "second snapshot");
            var saved = other.saveDraft(data,null,null,"Other draft");
            check(saved.size()==1 && otherPending.size()==1 && pending.isEmpty(), "write only to OTHER/demo");
            check(reviews.lookup(test.id(),scope,AgentBridge.Access.READ).checked(api,AgentBridge.Access.READ)
                    .pull().title().equals("Review"), "first snapshot retained");
            mode = "stale";
            try { test.checked(api,AgentBridge.Access.READ); throw new AssertionError("Changed PR was accepted"); }
            catch (AgentBridge.Refused expected) { }
            mode = "";
            var changed = new AgentScope(connection,scope.settings().copy(),scope.selection());
            try { reviews.lookup(second.id(),changed,AgentBridge.Access.READ); throw new AssertionError("Old scope"); }
            catch (AgentBridge.Refused expected) { }
        }
    }

    private void checkHistory(Bitbucket api) throws IOException {
        int count = writes;
        for (String state : List.of("MERGED","DECLINED")) {
            var rows = api.pulls(state);
            check(rows.size()==1 && rows.getFirst().state().equals(state) && !rows.getFirst().open(), state);
        }
        expect("статус",() -> api.pulls("ANY"));
        mode = "history";
        var pull = api.pull(12);
        var commits = api.commits(pull);
        check(commits.size()==2 && commits.getFirst().id().equals(HEAD)
            && commits.getFirst().parent().equals(PREVIOUS) && commits.getLast().id().equals(PREVIOUS), "first parent and paging");
        var build = api.checks(pull).getFirst();
        check(build.name().equals("unit") && build.state().equals("SUCCESSFUL"),"CI for head");
        var range = api.changes(pull,commits.getLast());
        check(range.range() && range.from().equals(BASE) && range.to().equals(PREVIOUS),"selected commit");
        var diff = api.diff(pull,range,range.files().getFirst());
        check(diff.before().equals("старт\r\nold") && diff.after().equals("старт\r\na\nb"),"commit in fork");
        var first = new Changes(PREVIOUS,HEAD,range.files(),false,true);
        expect("изменился",() -> api.comment(pull,first,null,null,"no"));
        expect("родительского",() -> api.changes(pull,new ReviewCommit(BASE,"","root","test",0)));
        mode = "stale";
        expect("изменился",() -> api.changes(pull,commits.getLast()));
        check(writes==count,"history must be read only");
        mode = "";
        System.out.println("Bitbucket | states, CI, commit paging, parent comparison, fork, stale and read-only checks OK");
    }

    // Neither response is available until both requests arrive. Timeouts only guard against deadlock.
    private void checkParallelDiff(Bitbucket api, Pull p, Changes changes, Change file) throws Exception {
        for (boolean fail : List.of(false, true)) {
            var barrier = new RawGate(fail, new CountDownLatch(2), new CountDownLatch(1));
            gate = barrier;
            var task = new FutureTask<Boolean>(() -> {
                try {
                    api.diff(p, changes, file);
                    return false;
                } catch (InterruptedIOException ex) {
                    return !fail && Thread.currentThread().isInterrupted();
                } catch (ApiHttp.ApiStatusError ex) {
                    return fail && ex.status == 503;
                }
            });
            Thread caller = Thread.startVirtualThread(task);
            try {
                check(barrier.arrived().await(15, TimeUnit.SECONDS), "both raw GETs must arrive before either responds");
                if (!fail) caller.interrupt();
                check(task.get(15, TimeUnit.SECONDS), "cancel blocked requests and retain interruption or original error");
            } finally {
                gate = null;
                barrier.release().countDown();
            }
        }
        System.out.println("Diff | parallel raw reads, caller cancellation and fail-fast HTTP errors OK");
    }

    private void checkReadsAndWrites(Bitbucket api) throws Exception {
        int beforeList = requests;
        List<Pull> pulls = api.pulls();
        check(pulls.size() == 2 && pulls.get(1).id() == 13, "server nextPageStart");
        check(requests == beforeList + 2, "no extra requests for comment counts");
        check(pulls.getFirst().commentCount() == 4 && pulls.getFirst().created() == 33, "PR metadata");
        check(pulls.getLast().commentCount() == -1, "unknown count differs from zero");
        mode = "zeroComments";
        check(api.pull(12).commentCount() == 0, "explicit zero count");
        mode = "";
        Pull p = api.pull(12);
        check(p.targetHash().equals("target") && p.sourceHash().equals("head") && p.sourceRepo().equals("fork"), "refs");
        check(p.reviewers().getFirst().status().equals("NEEDS_WORK"), "reviewer");
        Changes changes = api.changes(p);
        Change file = changes.files().getFirst();
        check(changes.from().equals("base") && file.oldPath().equals("src/b.py") && file.beforeId().equals("blob1"), "changes");
        checkParallelDiff(api, p, changes, file);
        FileDiff f = api.diff(p,changes,file);
        check(f.before().equals("старт\r\nold") && f.after().equals("старт\r\na\nb"), "raw at exact SHA, fork, UTF-8");
        check(f.lines().size() == 5 && f.lines().get(2).side().equals("FROM") && f.lines().get(4).line() == 3, "line sides");
        int count = requests;
        var cache = new DiffCache();
        for (int i=0; i<3; i++) {
            var read = cache.agent(changes,file,() -> api.agentDiffs(p,changes),() -> api.diff(p,changes,file));
            check(read.equals(AgentDiff.from(f)), "the same ordered lines as the JSON file API");
        }
        check(requests==count+2,"one full patch and one PR revision check across pages");
        mode = "stale";
        expect("изменился",() -> api.agentDiffs(p,changes));
        mode = "404";
        check(api.agentDiffs(p,changes).isEmpty(),"unsupported patch endpoint");
        mode = "403";
        expect("403",() -> api.agentDiffs(p,changes));
        mode = "";
        count = requests;
        api.diff(p,changes,file,f.before(),f.after());
        check(requests == count + 2, "local files only require the patch and branch check");
        count = requests;
        check(api.diff(p,changes,file,null,f.after()).equals(f), "remote base and local head");
        check(api.diff(p,changes,file,f.before(),null).equals(f), "local base and remote head");
        check(requests == count + 6, "only missing sides fetched");
        mode = "truncated";
        FileDiff truncated = api.diff(p,changes,file,f.before(),f.after());
        check(truncated.truncated() && truncated.lines().isEmpty(), "truncated hunk");
        mode = "wrongSha";
        count = requests;
        expect("изменился", () -> api.diff(p,changes,file));
        check(requests == count + 1, "reject a stale patch before raw reads");
        mode = "";
        expect("Двоичный", () -> api.diff(p,changes,file,"binary\0",""));
        expect("сегмент", () -> api.diff(p,changes,new Change("../dir","","MODIFY","","")));
        Change add = new Change("x.py","x.py","ADD","","blob");
        Change delete = new Change("x.py","x.py","DELETE","blob","");
        FileDiff added = api.diff(p,changes,add,null,"new");
        FileDiff deleted = api.diff(p,changes,delete,"old",null);
        check(added.before().isEmpty() && added.after().equals("new"), "addition");
        check(deleted.before().equals("old") && deleted.after().isEmpty(), "deletion");
        expect("404", () -> api.diff(p,changes,delete));
        int beforeActivity = requests;
        Activity activity = api.activity(p);
        check(requests == beforeActivity + 2, "comments and events share pagination");
        check(activity.events().equals(List.of(
            new ReviewEvent(21,33,"Author","OPENED",""),
            new ReviewEvent(23,450,"author","RESCOPED","Коммиты +3 −1"),
            new ReviewEvent(24,500,"dev","REVIEWED",""),
            new ReviewEvent(25,550,"Reviewer","APPROVED",""))), "chronological, unique events without comments");
        List<Note> notes = activity.notes();
        Note root = notes.getFirst();
        check(notes.size() == 3 && root.replies().size() == 1 && root.replies().getFirst().text().equals("reply"), "reply deduplication");
        check(root.transitionable() && root.anchor().side().equals("FROM"), "root metadata");
        check(notes.get(1).anchor().orphaned() && notes.get(1).anchor().line() == 0 && notes.get(2).anchor() == null, "anchors");
        Person me = api.me();
        check(me.slug().equals("reviewer") && writes == 0, "read-only requests");
        mode = "stale";
        expect("изменился", () -> api.diff(p,changes,file,f.before(),f.after()));
        expect("изменился", () -> api.diff(p,changes,file));
        expect("изменился", () -> api.comment(p,changes,null,null,"don't send"));
        expect("изменился", () -> api.decision(p,me,"APPROVED"));
        check(writes == 0, "stale guard");
        mode = "";
        api.comment(p,changes,null,null,"общий");
        check(lastWrite.size() == 1 && lastWrite.get("text").getAsString().equals("общий"), "general");
        api.comment(p,changes,null,root,"reply");
        check(lastWrite.getAsJsonObject("parent").get("id").getAsLong() == 4 && !lastWrite.has("anchor"), "reply");
        api.comment(p,changes,new Anchor(file.path(),0,"","","base","head",false),null,"file");
        check(!lastWrite.getAsJsonObject("anchor").has("line"), "file-only");
        api.comment(p,changes,f.lines().get(2),null,"inline");
        JsonObject anchor = lastWrite.getAsJsonObject("anchor");
        check(anchor.get("fileType").getAsString().equals("FROM") && anchor.get("srcPath").getAsString().equals("src/b.py"), "rename");
        api.resolve(p,root,true);
        check(lastWrite.get("version").getAsInt() == 3 && lastWrite.get("threadResolved").getAsBoolean(), "resolve");
        for (String status : List.of("APPROVED","NEEDS_WORK")) {
            api.decision(p,me,status);
            check(lastWrite.get("lastReviewedCommit").getAsString().equals("head") && lastWrite.get("status").getAsString().equals(status), "decision");
        }
        mode = "uncertain";
        expect("перед повтором", () -> api.comment(p,changes,null,null,"once"));
        mode = "moved";
        expect("перед повтором", () -> api.comment(p,changes,f.lines().get(2),null,"wrong anchor"));
        check(writes == 9, "no unsafe retries");
        mode = "";
    }

    private void checkDrafts(Bitbucket api, Connection c) throws IOException {
        posted = null;
        Pull p = api.pull(12);
        var me = api.me();
        var changes = api.changes(p);
        var row = new Row(c,p,me);
        var notes = api.notes(p);
        var root = notes.getFirst();
        var closed = new Note(root.id(),4,root.author(),root.text(),root.created(),true,true,root.anchor(),root.replies());
        int before = writes;
        expect("обсуждение",() -> api.comment(p,changes,null,closed,"reply"));
        check(writes==before,"no reply to closed thread");
        api.resolve(p,closed,false);
        check(!lastWrite.get("threadResolved").getAsBoolean() && lastWrite.get("version").getAsInt()==4,"reopen");
        check(api.drafts(p,me).isEmpty(),"empty review");
        var empty = new ReviewData(row,changes,notes,List.of(),List.of(),true);
        expect("Нет подтверждённых", () -> api.publishReview(empty,""));
        expect("недоступны",() -> api.saveDraft(new ReviewData(row,changes,notes),null,null,"no"));
        var first = api.afterDraft(empty,api.saveDraft(empty,null,root,"Ответ без публикации"));
        check(first!=null && first.row()==row && first.changes()==changes && first.notes()==notes
            && first.events()==empty.events() && first.pendingReply(root) && first.drafts().size()==1,
            "a confirmed draft updates only the private review");
        check(lastWrite.get("state").getAsString().equals("PENDING") && lastWrite.has("parent"),"reply pending");
        var second = api.afterDraft(first,api.saveDraft(first,root.anchor(),null,"К строке"));
        check(second!=null && second.drafts().size()==2 && first.drafts().size()==1,"successive private snapshots");
        check(lastWrite.get("anchor").getAsJsonObject().get("line").getAsInt()==2,"anchored draft");
        var review = api.afterDraft(second,api.saveDraft(second,null,null,"К PR"));
        var drafts = review.drafts();
        check(drafts.size()==3 && drafts.getFirst().parentId()==4 && drafts.getFirst().anchor().equals(root.anchor())
            && drafts.get(1).anchor().equals(root.anchor()) && drafts.getLast().anchor()==null, "paged draft review");
        check(review.pendingReply(root) && review.canDecide(),"reply context");
        int count = writes;
        expect("Решение", () -> api.publishReview(review,"unknown"));
        mode = "draftChanged";
        expect("Состав", () -> api.publishReview(review,""));
        mode = "wrongOwner";
        expect("сверить", () -> api.publishReview(review,""));
        mode = "stale";
        check(api.afterDraft(review,drafts)==null,"reload instead of applying drafts to a changed PR");
        expect("изменился", () -> api.publishReview(review,""));
        check(writes==count,"no publication of changed drafts");
        mode = "";
        api.publishReview(review,"");
        check(writes==count+1 && lastWrite.size()==1 && lastWrite.get("lastReviewedCommit").getAsString().equals("head")
            && api.drafts(p,me).isEmpty(),"one request, no implicit decision");
        expect("Состав",() -> api.publishReview(review,""));
        check(writes==count+1,"no duplicate");
        api.saveDraft(empty,null,null,"Всё проверено");
        var ready = new ReviewData(row,changes,notes,List.of(),api.drafts(p,me),true);
        api.publishReview(ready,"APPROVED");
        check(lastWrite.get("participantStatus").getAsString().equals("APPROVED"),"explicit decision");
        api.saveDraft(empty,null,null,"Неподтверждённый");
        var last = new ReviewData(row,changes,notes,List.of(),api.drafts(p,me),true);
        count = writes;
        mode = "uncertain";
        expect("перед повтором", () -> api.publishReview(last,""));
        check(writes==count+1,"no replay of ambiguous review");
        mode = "";
        System.out.println("Draft review | save, reply, inline, verify, publish, no replay, reopen OK");
    }

    private void checkUpdateDraft(Bitbucket api, Connection connection) throws IOException {
        pending.clear();
        posted = null;
        Pull p = api.pull(12);
        Person me = api.me();
        var changes = api.changes(p);
        var row = new Row(connection,p,me);
        var notes = api.notes(p);
        var empty = new ReviewData(row,changes,notes,List.of(),List.of(),true);
        api.saveDraft(empty,null,notes.getFirst(),"Ответ");
        api.saveDraft(empty,notes.getFirst().anchor(),null,"К строке");
        pending.getLast().addProperty("version",7);
        var initial = api.drafts(p,me);
        var selected = initial.getLast();
        var data = new ReviewData(row,changes,notes,List.of(),initial,true);
        int count = writes;
        expect("Введите", () -> api.updateDraft(data,selected,"  "));
        expect("принадлежность", () -> api.updateDraft(empty,selected,"test"));
        mode = "stale";
        expect("изменился", () -> api.updateDraft(data,selected,"test"));
        mode = "wrongOwner";
        expect("сверить", () -> api.updateDraft(data,selected,"test"));
        mode = "draftVersion";
        expect("изменился", () -> api.updateDraft(data,selected,"test"));
        mode = "draftPublished";
        expect("Статус", () -> api.updateDraft(data,selected,"test"));
        mode = "draftProtected";
        expect("запретил", () -> api.updateDraft(data,selected,"test"));
        mode = "";
        api.updateDraft(data,selected,selected.text());
        check(count==writes,"no edits of stale, foreign, published, protected or unchanged drafts");

        mode = "editConflict";
        expect("409", () -> api.updateDraft(data,selected,"test"));
        mode = "editIgnored";
        expect("перед повтором", () -> api.updateDraft(data,selected,"test"));
        mode = "uncertain";
        expect("перед повтором", () -> api.updateDraft(data,selected,"test"));
        check(writes==count+3 && pending.size()==2,"no edit retry after conflict or uncertain result");
        mode = "";
        var modified = api.afterDraft(data,api.updateDraft(data,selected,"Поправка"));
        check(modified!=null && modified.drafts().getLast().version()==8,"new draft version available after editing");
        expect("изменился", () -> api.updateDraft(data,selected,"stale"));
        var edited = api.updateDraft(modified,initial.getFirst(),"Уточнение");
        check(writes==count+5 && edited.size()==2 && edited.getLast().version()==8
            && edited.getLast().id()==selected.id() && edited.getLast().anchor().equals(selected.anchor())
            && edited.getLast().text().equals("Поправка") && edited.getFirst().parentId()==notes.getFirst().id()
            && edited.getFirst().text().equals("Уточнение") && api.notes(p).equals(notes),
            "editing preserves inline location, reply parent and public comments");
        System.out.println("Draft edit | guarded PUT, version, pending reply, inline, post-check, no replay OK");
    }

    private void checkDeleteDraft(Bitbucket api, Connection connection) throws IOException {
        pending.clear();
        posted = null;
        Pull p = api.pull(12);
        Person me = api.me();
        var changes = api.changes(p);
        var row = new Row(connection,p,me);
        var notes = api.notes(p);
        var empty = new ReviewData(row,changes,notes,List.of(),List.of(),true);
        api.saveDraft(empty,null,notes.getFirst(),"Оставить ответ");
        api.saveDraft(empty,null,null,"Убрать один");
        pending.getLast().addProperty("version",7);
        List<Draft> initial = api.drafts(p,me);
        Draft reply = initial.getFirst();
        Draft selected = initial.getLast();
        var data = new ReviewData(row,changes,notes,List.of(),initial,true);
        int count = writes;
        expect("принадлежность", () -> api.deleteDraft(empty,selected));
        var wrongAccount = new ReviewData(new Row(connection,p,new Person("other","Other","")),
            changes,notes,List.of(),initial,true);
        expect("принадлежность", () -> api.deleteDraft(wrongAccount,selected));
        mode = "otherUser";
        expect("аккаунт", () -> api.deleteDraft(data,selected));
        mode = "stale";
        expect("изменился", () -> api.deleteDraft(data,selected));
        mode = "wrongOwner";
        expect("сверить", () -> api.deleteDraft(data,selected));
        mode = "draftChanged";
        expect("изменился", () -> api.deleteDraft(data,selected));
        mode = "draftVersion";
        expect("изменился", () -> api.deleteDraft(data,selected));
        mode = "draftPublished";
        expect("Статус", () -> api.deleteDraft(data,selected));
        mode = "draftHasReplies";
        expect("есть ответы", () -> api.deleteDraft(data,selected));
        mode = "draftProtected";
        expect("запретил", () -> api.deleteDraft(data,selected));
        check(count==writes && pending.size()==2,"no deletion of stale, foreign, published or protected comments");

        mode = "deleteConflict";
        expect("409", () -> api.deleteDraft(data,selected));
        mode = "deleteError";
        expect("перед повтором", () -> api.deleteDraft(data,selected));
        mode = "deleteWrongStatus";
        expect("перед повтором", () -> api.deleteDraft(data,selected));
        mode = "deleteIgnored";
        expect("перед повтором", () -> api.deleteDraft(data,selected));
        check(writes==count+4 && pending.size()==2,"no deletion retry after conflict or uncertain result");

        mode = "";
        api.saveDraft(empty,null,null,"Новый черновик в браузере");
        Draft other = api.drafts(p,me).getLast();
        var kept = api.afterDraft(data,api.deleteDraft(data,selected));
        check(kept!=null && kept.drafts().equals(List.of(reply,other)),"root deleted and all other drafts preserved");
        expect("изменился", () -> api.deleteDraft(data,selected));
        check(writes==count+6,"no second deletion of an absent draft");
        var remaining = api.afterDraft(kept,api.deleteDraft(kept,reply));
        check(remaining!=null && remaining.drafts().equals(List.of(other)) && !remaining.pendingReply(notes.getFirst())
            && api.notes(p).equals(notes),"reply deletion keeps public parent");

        api.saveDraft(empty,null,null,"Ещё один");
        var current = new ReviewData(row,changes,notes,List.of(),api.drafts(p,me),true);
        mode = "deleteChangedOther";
        expect("перед повтором", () -> api.deleteDraft(current,other));
        check(writes==count+9 && pending.size()==1,"detect concurrent edits to retained drafts");
        mode = "";
        System.out.println("Single draft | guarded DELETE, version, 204, replies, post-check, no replay OK");
    }

    private String reviewPage(String query) {
        JsonObject page = new JsonObject();
        var values = new com.google.gson.JsonArray();
        boolean more = !query.contains("start=66") && pending.size()>1;
        for (int i=query.contains("start=66")?1:0;i<(more?1:pending.size());i++) {
            var draft = pending.get(i).deepCopy();
            if (mode.equals("draftChanged")) draft.addProperty("text","different");
            if (mode.equals("wrongOwner")) draft.getAsJsonObject("author").addProperty("slug","someone");
            if (mode.equals("draftVersion")) draft.addProperty("version",8);
            if (mode.equals("draftPublished")) {
                draft.addProperty("pending",true);
                draft.addProperty("state","OPEN");
            }
            if (mode.equals("draftHasReplies")) draft.add("comments",JsonParser.parseString("[{\"id\":99,\"state\":\"OPEN\"}]"));
            if (mode.equals("draftProtected")) draft.add("permittedOperations",JsonParser.parseString("{\"deletable\":false,\"editable\":false}"));
            if (draft.has("parent")) {
                var thread = JsonParser.parseString(MORE_EVENTS).getAsJsonObject().getAsJsonArray("values").get(4).getAsJsonObject();
                var root = thread.getAsJsonObject("comment");
                root.add("anchor",thread.get("commentAnchor"));
                root.getAsJsonArray("comments").add(draft);
                values.add(root);
            } else values.add(draft);
        }
        page.add("values",values);
        page.addProperty("isLastPage",!more);
        if (more) page.addProperty("nextPageStart",66);
        return page.toString();
    }

    private void checkErrors(Bitbucket api) throws IOException {
        for (String code : List.of("401","403","404","407","409","302")) {
            mode = code;
            expect(code,api::pulls);
        }
        mode = "html";
        expect("SSO",api::pulls);
        mode = "loop";
        expect("неполный",api::pulls);
        mode = "";
    }

    private void checkAttachments(Bitbucket api, Connection c) throws IOException {
        var pull=api.pull(12);
        check(pull.repositoryId()==11,"attachment references use target repository, not fork");
        var file=Attachment.parse(c,pull.repositoryId(),"attachment:11/22");
        int before=requests;
        expect("номер",() -> api.attachment(new Attachment("../other","test.png")));
        check(requests==before,"no requests for invalid input");
        check(Arrays.equals(api.attachment(file),BINARY),"binary download");
        mode="html";
        expect("SSO",() -> api.attachment(file));
        mode="binaryLogin";
        expect("SSO",() -> api.attachment(file));
        mode="partial";
        expect("неполное",() -> api.attachment(file));
        mode="302";
        expect("302",() -> api.attachment(file));
        mode="overflow";
        expect("размер",() -> api.attachment(file));
        mode="chunkedOverflow";
        expect("размер",() -> api.attachment(file));
        mode="";
        System.out.println("Attachments | scoped bytes, size, partial responses, SSO and redirects OK");
    }

    private static String lastPage(String... values) {
        return "{\"values\":[" + String.join(",", values) + "],\"isLastPage\":true}";
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            synchronized (this) { requests++; }
            String path = exchange.getRequestURI().getRawPath();
            String query = exchange.getRequestURI().getRawQuery();
            if (!path.startsWith("/ctx/")) escaped++;
            check(AUTH.equals(exchange.getRequestHeaders().getFirst("Authorization")), "basic auth");
            check(exchange.getRequestHeaders().getFirst("Cookie") == null, "cookie leaked");
            var headers = exchange.getResponseHeaders();
            if (mode.equals("otherUser")) headers.set("X-AUSERNAME","other");
            else if (mode.equals("onlyId")) headers.set("X-AUSERID","51");
            else if (!mode.equals("withoutHeaders") && !mode.equals("whoami")) headers.set("X-AUSERNAME","reviewer");
            headers.set("Set-Cookie","ignored=yes");
            headers.set("Content-Type","application/json");
            RawGate barrier = gate;
            if (barrier != null && path.contains("/raw/")) {
                barrier.arrived().countDown();
                try {
                    if (barrier.fail() && path.endsWith(FILE)) {
                        check(barrier.arrived().await(15,TimeUnit.SECONDS), "base request missing");
                        send(exchange,503,"unavailable");
                    } else {
                        check(barrier.release().await(20,TimeUnit.SECONDS), "client did not cancel pending request");
                    }
                } catch (InterruptedException ex) {
                    throw new AssertionError(ex);
                }
            } else if (mode.matches("[0-9]+")) {
                if (mode.equals("429")) headers.set("Retry-After","90");
                headers.set("Location","/outside");
                send(exchange,Integer.parseInt(mode),"sample-token");
            } else if (path.equals(PR+".diff") || path.equals(OTHER_PR+".diff")) {
                check("text/plain".equals(exchange.getRequestHeaders().getFirst("Accept")), "plain patch");
                headers.set("Content-Type","text/plain");
                send(exchange,200,"diff --git src://src/b.py dst://dir/a +.py\nindex 12345678..abcdef01 100644\n"+
                    "--- src://src/b.py\n+++ dst://dir/a +.py\n@@ -1,2 +1,3 @@\n старт\n-old\n+a\n+b\n");
            } else if (mode.equals("html")) {
                headers.set("Content-Type","text/html");
                send(exchange,200,"<html>sample-token</html>");
            } else if (path.equals(REPO+"/attachments/22")) {
                check(exchange.getRequestMethod().equals("GET") && query==null,"attachment download by ID only");
                headers.set("Content-Type","application/octet-stream");
                if (mode.equals("binaryLogin")) send(exchange,200,"\uFEFF  <!DOCTYPE html><html>sample-token</html>");
                else if (mode.equals("overflow") || mode.equals("chunkedOverflow")) {
                    exchange.sendResponseHeaders(200,mode.equals("overflow") ? Bitbucket.MAX_ATTACHMENT_BYTES+1 : 0);
                    try { exchange.getResponseBody().write(new byte[Bitbucket.MAX_ATTACHMENT_BYTES+1]); }
                    catch (IOException ignored) { /* The client cancels an oversized response. */ }
                } else {
                    exchange.sendResponseHeaders(mode.equals("partial") ? 206 : 200,BINARY.length);
                    exchange.getResponseBody().write(BINARY);
                }
            } else if (path.equals(REPO+"/raw/x.py")) {
                send(exchange,404,"missing");
            } else if (exchange.getRequestMethod().equals("DELETE")) {
                writes++;
                check(exchange.getRequestBody().read()==-1,"DELETE without body");
                var target = pending.stream().filter(d -> path.equals(PR+"/comments/"+Bitbucket.number(d,"id")))
                    .findFirst().orElseThrow(() -> new AssertionError("only DELETE an existing draft by ID"));
                check(query.equals("version="+Bitbucket.number(target,"version")),"current draft version");
                switch (mode) {
                    case "deleteConflict" -> send(exchange,409,"version conflict");
                    case "deleteError" -> send(exchange,503,"unavailable");
                    case "deleteWrongStatus" -> send(exchange,200,"{}");
                    case "deleteIgnored" -> exchange.sendResponseHeaders(204,-1);
                    default -> {
                        pending.remove(target);
                        if (mode.equals("deleteChangedOther")) pending.getFirst().addProperty("version",42);
                        exchange.sendResponseHeaders(204,-1);
                    }
                }
            } else if (!exchange.getRequestMethod().equals("GET")) {
                writes++;
                JsonObject body = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), UTF_8)).getAsJsonObject();
                lastWrite = body.deepCopy();
                if (mode.equals("uncertain")) {
                    send(exchange,503,"sample-token");
                    return;
                }
                if (path.equals(PR+"/comments") || path.equals(OTHER_PR+"/comments")) {
                    check(exchange.getRequestMethod().equals("POST"), "comment endpoint");
                    if ("PENDING".equals(Bitbucket.str(body,"state"))) {
                        body.addProperty("id",nextId++);
                        body.addProperty("version",0);
                        body.add("author",JsonParser.parseString(USER));
                        (path.equals(OTHER_PR+"/comments") ? otherPending : pending).add(body);
                        send(exchange,201,body.toString());
                        return;
                    }
                    body.addProperty("id",10);
                    body.add("author",JsonParser.parseString(USER));
                    JsonObject event = new JsonObject();
                    event.add("comment",body);
                    if (body.has("anchor")) event.add("commentAnchor",body.remove("anchor"));
                    if (mode.equals("moved")) event.getAsJsonObject("commentAnchor").addProperty("line",15);
                    posted = event.toString();
                } else if (path.equals(PR+"/review")) {
                    check(exchange.getRequestMethod().equals("PUT"),"complete review endpoint");
                    if (body.has("participantStatus")) decision = Bitbucket.str(body,"participantStatus");
                    var published = new java.util.ArrayList<String>();
                    for (var draft : pending) {
                        draft.addProperty("state","OPEN");
                        var event = new JsonObject();
                        event.add("comment",draft);
                        published.add(event.toString());
                    }
                    posted = String.join(",",published);
                    pending.clear();
                    send(exchange,200,String.valueOf(published.size()));
                    return;
                } else if (path.equals(PR+"/participants/reviewer")) {
                    check(exchange.getRequestMethod().equals("PUT"), "participant endpoint");
                    body.add("user",JsonParser.parseString(USER));
                } else if (path.equals(PR+"/comments/4")) {
                    check(exchange.getRequestMethod().equals("PUT"), "resolve endpoint");
                    body.addProperty("id",4);
                    if (mode.equals("demo")) resolved = body.get("threadResolved").getAsBoolean();
                } else if (path.startsWith(PR+"/comments/")) {
                    var target = pending.stream().filter(d -> path.equals(PR+"/comments/"+Bitbucket.number(d,"id")))
                        .findFirst().orElseThrow(() -> new AssertionError("only PUT an existing draft by ID"));
                    long version = Bitbucket.number(target,"version");
                    check(exchange.getRequestMethod().equals("PUT") && body.size()==3
                        && Bitbucket.number(body,"version")==version && "PENDING".equals(Bitbucket.str(body,"state"))
                        && !Bitbucket.str(body,"text").isBlank(),"versioned draft text edit");
                    if (mode.equals("editConflict")) {
                        send(exchange,409,"version conflict");
                        return;
                    }
                    var updated = mode.equals("editIgnored") ? target.deepCopy() : target;
                    updated.addProperty("version",version+1);
                    updated.add("text",body.get("text"));
                    send(exchange,200,updated.toString());
                    return;
                } else throw new AssertionError("Unexpected write");
                send(exchange,200,body.toString());
            } else {
                String response = switch (path) {
                    case API+"/projects" -> mode.equals("missingCursor") ? "{\"values\":[],\"isLastPage\":false}"
                        : lastPage("{\"key\":\"TEST\"}", "{\"key\":\"OTHER\"}");
                    case API+"/repos", API+"/projects/TEST/repos", API+"/projects/OTHER/repos" -> lastPage(
                        "{\"project\":{\"key\":\"TEST\"},\"slug\":\"demo\"}", "{\"project\":{\"key\":\"OTHER\"},\"slug\":\"demo\"}");
                    case API+"/dashboard/pull-requests" -> {
                        if (mode.equals("mixed")) {
                            check(query.contains("state=MERGED"), "dashboard state");
                            String merged = OTHER_PULL.replace("OPEN", "MERGED");
                            yield lastPage(PULL.replace("OPEN", "MERGED"), OTHER_PULL, merged.replace("demo", "another"),
                                merged.replace("\"id\":12", "\"id\":15"));
                        }
                        yield query.contains("role=AUTHOR")
                            ? lastPage(PULL.replace("\"slug\":\"author\"", "\"slug\":\"reviewer\""), OTHER_PULL)
                            : lastPage(PULL, OTHER_PULL);
                    }
                    case OTHER_PRS -> lastPage(OTHER_PULL);
                    case OTHER_PR -> OTHER_PULL;
                    case OTHER_PR+"/review" -> lastPage(otherPending.stream().map(JsonObject::toString).toArray(String[]::new));
                    case OTHER_PR+"/activities" -> query.contains("start=77") ? MORE_EVENTS : EVENTS;
                    case PRS -> mode.equals("demo")
                        ? "{\"values\":[" + (query.contains("state=OPEN") ? PULL.replace("NEEDS_WORK", decision) : "") + "],\"isLastPage\":true}"
                        : !query.contains("state=OPEN")
                        ? "{\"values\":["+PULL.replace("OPEN",query.contains("state=MERGED") ? "MERGED" : "DECLINED")+"],\"isLastPage\":true}"
                        : query.contains("start=10")
                        ? "{\"values\":["+ PULL.replace("\"id\":12","\"id\":13").replace("\"commentCount\":4,","") +"],\"isLastPage\":true}"
                        : "{\"values\":[" + PULL + "],\"isLastPage\":false,\"nextPageStart\":" + (mode.equals("loop")?0:10) + "}";
                    case API+"/users/reviewer" -> USER;
                    case "/ctx/plugins/servlet/applinks/whoami" -> mode.equals("whoami") ? "reviewer" : "anonymous";
                    case "/ctx/rest/api/latest/application-properties" -> "{\"version\":\"8.19.0\"}";
                    case PR -> switch (mode) {
                        case "stale" -> PULL.replace("\"target\"","\"new-target\"");
                        case "history" -> PULL.replace("head",HEAD);
                        case "zeroComments" -> PULL.replace("\"commentCount\":4","\"commentCount\":0");
                        default -> PULL.replace("NEEDS_WORK",decision);
                    };
                    case PR+"/review" -> reviewPage(query);
                    case PR+"/commits", OTHER_PR+"/commits" -> query.contains("start=15")
                        ? "{\"values\":[{\"id\":\""+PREVIOUS+"\",\"parents\":[{\"id\":\""+BASE+"\"}]}],\"isLastPage\":true}"
                        : "{\"values\":[{\"id\":\""+HEAD+"\",\"parents\":[{\"id\":\""+PREVIOUS+"\"},{\"id\":\""+BASE+"\"}]}],\"isLastPage\":false,\"nextPageStart\":15}";
                    case "/ctx/rest/build-status/1.0/commits/"+HEAD, "/ctx/rest/build-status/1.0/commits/head" ->
                        "{\"values\":[{\"key\":\"unit\",\"state\":\"SUCCESSFUL\",\"url\":\"https://build.invalid\"}],\"isLastPage\":true}";
                    case PR+"/changes", OTHER_PR+"/changes" -> {
                        if (!query.contains("changeScope=RANGE")) yield CHANGES;
                        check(query.contains("sinceId="+BASE) && query.contains("untilId="+PREVIOUS),"range query");
                        yield CHANGES.replace("base",BASE).replace("head",PREVIOUS);
                    }
                    case PR+"/diff/x.py" -> "{\"fromHash\":\"base\",\"toHash\":\"head\",\"diffs\":[{}]}";
                    case PR+"/diff/"+FILE, OTHER_PR+"/diff/"+FILE -> {
                        if (mode.equals("history")) {
                            check(query.equals("srcPath=src%2Fb.py&sinceId="+BASE+"&untilId="+PREVIOUS+"&withComments=false"),"commit diff");
                            yield DIFF.replace("base",BASE).replace("head",PREVIOUS);
                        }
                        check(query.equals("srcPath=src%2Fb.py"), "encoded old path");
                        yield mode.equals("wrongSha") ? DIFF.replace("head","changed") : mode.equals("truncated")
                            ? DIFF.replace("\"segments\"","\"truncated\":true,\"segments\"") : DIFF;
                    }
                    case REPO+"/raw/src/b.py", OTHER_REPO+"/raw/src/b.py" -> {
                        check(query.equals("at=base"), "base ref");
                        yield "старт\r\nold";
                    }
                    case API+"/projects/~dev/repos/fork/raw/src/b.py" -> {
                        check(query.equals("at="+BASE),"parent in fork");
                        yield "старт\r\nold";
                    }
                    case API+"/projects/~dev/repos/fork/raw/"+FILE -> {
                        check(query.equals("at="+(mode.equals("history") ? PREVIOUS : "head")), "fork ref");
                        yield "старт\r\na\nb";
                    }
                    case PR+"/activities" -> query.contains("start=77") ? MORE_EVENTS.replace("\"threadResolved\":false", "\"threadResolved\":" + resolved)
                        : posted == null ? EVENTS : EVENTS.replace("\"values\":[","\"values\":[" + posted + ",");
                    default -> throw new AssertionError("Unexpected request " + path);
                };
                send(exchange,200,response);
            }
        } catch (Throwable ex) {
            ex.printStackTrace();
            serverFailure = ex;
            throw ex;
        }
    }

    private static void send(HttpExchange exchange, int status, String text) throws IOException {
        byte[] response = text.getBytes(UTF_8);
        exchange.sendResponseHeaders(status, response.length);
        exchange.getResponseBody().write(response);
    }

    private record LocalCertificate(SSLContext context, java.security.cert.Certificate certificate) {
        AutoCloseable trustLocally() throws Exception {
            var store = KeyStore.getInstance("JKS");
            store.load(null, null);
            store.setCertificateEntry("test", certificate);
            var file = Files.createTempFile("bb-trust-", ".jks");
            try (var out = Files.newOutputStream(file)) { store.store(out, new char[0]); }
            String previous = System.setProperty("javax.net.ssl.trustStore", file.toString());
            return () -> {
                if (previous == null) System.clearProperty("javax.net.ssl.trustStore");
                else System.setProperty("javax.net.ssl.trustStore", previous);
                Files.deleteIfExists(file);
            };
        }
    }

    private static LocalCertificate localCertificate() throws Exception {
        Path dir = Files.createTempDirectory("bb-api-");
        Path store = dir.resolve("test.p12");
        try {
            String keytool = Path.of(System.getProperty("java.home"),"bin",
                java.io.File.separatorChar == '\\' ? "keytool.exe" : "keytool").toString();
            Process process = new ProcessBuilder(keytool,"-genkeypair","-alias","test","-keystore",store.toString(),
                "-storetype","PKCS12","-storepass","localtests","-keyalg","EC","-dname","CN=localhost",
                "-validity","1","-ext","san=IP:127.0.0.1","-noprompt").redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), UTF_8);
            check(process.waitFor() == 0, output);
            KeyStore keys = KeyStore.getInstance(store.toFile(), "localtests".toCharArray());
            KeyManagerFactory managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            managers.init(keys, "localtests".toCharArray());
            TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(keys);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(managers.getKeyManagers(), trust.getTrustManagers(), null);
            return new LocalCertificate(context, keys.getCertificate("test"));
        } finally {
            Files.deleteIfExists(store);
            Files.deleteIfExists(dir);
        }
    }

    @FunctionalInterface private interface Call { void run() throws IOException; }
    private static void expect(String part, Call call) {
        try { call.run(); }
        catch (IOException ex) {
            check(!ex.getMessage().contains("sample-token") && ex.getMessage().contains(part), "Expected " + part + ", got " + ex);
            return;
        }
        throw new AssertionError("Expected failure " + part);
    }

    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
    }
}
