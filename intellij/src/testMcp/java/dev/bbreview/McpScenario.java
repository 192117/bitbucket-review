package dev.bbreview;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.credentialStore.Credentials;
import com.intellij.ide.passwordSafe.PasswordSafe;
import com.intellij.mcpserver.ClientInfo;
import com.intellij.mcpserver.McpSessionInvocationMode;
import com.intellij.mcpserver.McpToolCallResult;
import com.intellij.mcpserver.McpToolCallResultContent;
import com.intellij.mcpserver.McpToolFilter;
import com.intellij.mcpserver.McpToolInvocationMode;
import com.intellij.mcpserver.impl.McpServerService;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlinx.coroutines.BuildersKt;
import kotlinx.serialization.json.Json;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/** Loaded only in the isolated 263 desktop test. The IDE Driver handles the real confirmation dialogs. */
public final class McpScenario {
    private static final Set<String> TOOLS = Set.of("bb_list_pull_requests","bb_open_pull_request","bb_get_current_pr",
        "bb_list_projects","bb_list_repositories","bb_search_pull_requests","bb_get_pull_request","bb_list_threads",
        "bb_get_pr_diff","bb_get_file_diff","bb_create_draft_comment","bb_list_drafts","bb_update_draft","bb_delete_draft",
        "bb_submit_review");
    private static volatile String result = "";
    private final Project project = ProjectManager.getInstance().getOpenProjects()[0];
    private final McpServerService mcp = McpServerService.Companion.getInstance();
    private final McpServerService.McpSessionOptions session = new McpServerService.McpSessionOptions(
        McpServerService.AskCommandExecutionMode.ASK, new McpToolFilter.AllowList(TOOLS),
        null, McpSessionInvocationMode.DIRECT);

    public static String result() { return result; }

    public static void start() {
        // Leave the Driver free to inspect and interact with modal dialogs while callTool is suspended.
        Thread.ofPlatform().daemon().start(() -> {
            try {
                new McpScenario().run();
                result = "ok";
            } catch (Throwable failure) {
                failure.printStackTrace();
                result = failure.toString();
            }
        });
    }

    private void run() throws Exception {
        var tools = mcp.getMcpTools(session.getToolFilter(),true,null,session,McpToolInvocationMode.DIRECT)
            .stream().map(t -> t.getDescriptor().getName()).toList();
        check(tools.containsAll(TOOLS), "Missing Bitbucket tools: " + tools);
        denied("bb_list_pull_requests", Map.of(), "Access disabled");
        denied("bb_list_projects", Map.of(), "Access disabled");

        var api = new ApiTest();
        var server = api.openDemo();
        try {
            configure("https://127.0.0.1:" + server.getAddress().getPort() + "/ctx");
            await(panel -> !panel.incompleteList(), "PR list");
            var pr = first(call("bb_list_pull_requests",Map.of("state","OPEN")));
            String id = pr.get("reviewId").getAsString();
            var review = Map.of("reviewId",id);
            call("bb_open_pull_request",review);
            await(panel -> panel.selected()!=null && panel.selected().fullReview(), "selected PR");
            var current = call("bb_get_current_pr",Map.of());
            check(current.get("id").getAsInt()==12 && current.get("reviewId").getAsString().equals(id)
                && !current.get("canDraft").getAsBoolean(), current);
            String path = first(call("bb_get_pr_diff",review)).get("path").getAsString();
            var diff = call("bb_get_file_diff",Map.of("reviewId",id,"path",path));
            check(path.equals("dir/a +.py") && diff.toString().contains("\"old\""),diff);
            checkOtherProject(id,path);

            var draft = Map.of("reviewId",id,"text","First","path",path,"side","TO","line",2);
            denied("bb_create_draft_comment",draft,"Access disabled");
            check(api.writeCount()==0,"Unexpected write before granting draft access");
            ApplicationManager.getApplication().invokeAndWait(() ->
                AgentBridge.Access.DRAFTS.set(Settings.get().getState(),Settings.scope(project),true));
            status(call("bb_create_draft_comment",draft),"draft_saved");
            var saved = first(call("bb_list_drafts",review));
            long draftId = saved.get("id").getAsLong();
            check(saved.get("text").getAsString().equals("First"),saved);
            status(call("bb_update_draft", Map.of("reviewId",id,"draftId",draftId,
                "version",saved.get("version").getAsInt(),"text","Edited")),"draft_updated");
            var edited = call("bb_list_drafts",Map.of("reviewId",id,"draftId",draftId));
            check(edited.get("text").getAsString().equals("Edited"),edited);
            status(call("bb_delete_draft",Map.of("reviewId",id,"draftId",draftId,
                "version",edited.get("version").getAsInt())),"draft_deleted");
            check(call("bb_list_drafts",review).getAsJsonArray("items").size()==0,"Draft was not deleted");

            setScope(AgentScope.ALL);
            var second = call("bb_get_pull_request",Map.of("project","OTHER","repository","demo","id",12));
            String otherId = second.get("reviewId").getAsString();
            status(call("bb_create_draft_comment",Map.of("reviewId",otherId,"text","Only OTHER")),"draft_saved");
            var otherDraft = first(call("bb_list_drafts",Map.of("reviewId",otherId)));
            check(otherDraft.get("text").getAsString().equals("Only OTHER"),otherDraft);
            var submit = Map.of("reviewId",otherId,"decision","COMMENTS");
            denied("bb_submit_review",submit,"Access disabled");
            ApplicationManager.getApplication().invokeAndWait(() ->
                AgentBridge.Access.PUBLISH.set(Settings.get().getState(),Settings.scope(project),true));
            status(call("bb_submit_review",submit),"cancelled");
            check(api.writeCount()==4,"Cancelled publication must not write");
            check(call("bb_get_current_pr",Map.of()).get("reviewId").getAsString().equals(id),"Background write changed selected PR");

            api.advanceTarget();
            denied("bb_create_draft_comment",Map.of("reviewId",id,"text","Stale"),"Unconfirmed operation");
            check(api.writeCount()==4,"Unexpected write after target revision changed");
        } finally {
            server.stop(0);
        }
    }

    private void checkOtherProject(String selectedId, String path) throws InterruptedException {
        var target = Map.of("project","OTHER","repository","demo","id",12);
        denied("bb_get_pull_request",target,"outside the allowed MCP scope");
        check(first(call("bb_list_projects",Map.of())).get("project").getAsString().equals("TEST"),"Default scope");
        setScope(AgentScope.KEYS + "TEST,OTHER");
        var repos = call("bb_list_repositories",Map.of("project","OTHER"));
        check(first(repos).get("repository").getAsString().equals("demo"),repos);
        var found = first(call("bb_search_pull_requests",Map.of("filter","AWAITING_MY_REVIEW","query","TASK-42")));
        check(found.get("project").getAsString().equals("OTHER") && !found.has("reviewId"),found);
        var other = call("bb_get_pull_request",target);
        String otherId = other.get("reviewId").getAsString();
        check(other.get("id").getAsInt()==12 && other.get("title").getAsString().equals("Secondary")
            && !selectedId.equals(otherId) && !other.get("canDraft").getAsBoolean(),other);
        var test = call("bb_get_pull_request",Map.of("project","TEST","repository","demo","id",12));
        check(!test.get("reviewId").getAsString().equals(otherId),test);
        var background = Map.of("reviewId",otherId);
        check(first(call("bb_get_pr_diff",background)).get("path").getAsString().equals(path),"Background file");
        call("bb_get_file_diff",Map.of("reviewId",otherId,"path",path));
        call("bb_list_threads",background);
        denied("bb_create_draft_comment",Map.of("reviewId",otherId,"text","Blocked"),"Access disabled");
        check(call("bb_get_current_pr",Map.of()).get("reviewId").getAsString().equals(selectedId),"Selection changed");
        setScope("");
        denied("bb_get_pr_diff",background,"bb_get_pull_request");
    }

    private void setScope(String value) {
        ApplicationManager.getApplication().invokeAndWait(() -> {
            var settings = Settings.get().getState().copy();
            String key = Settings.scope(project) + "/" + settings.accounts.getFirst().id;
            if (value.isEmpty()) settings.agentScopes.remove(key);
            else settings.agentScopes.put(key,value);
            Settings.get().loadState(settings);
        });
    }

    private void configure(String base) {
        var settings = new Settings.Data();
        var account = new Settings.Account(base,"reviewer",true);
        settings.accounts.add(account);
        settings.insecureServers.add(base);
        var binding = new Settings.Binding();
        binding.scope = Settings.scope(project);
        binding.account = account.id;
        binding.projectKey = "TEST";
        binding.slug = "demo";
        binding.remote = "fixture";
        settings.bindings.add(binding);
        settings.enable(binding.scope,account);
        AgentBridge.Access.READ.set(settings,binding.scope,true);
        PasswordSafe.getInstance().set(Settings.attributes(account),new Credentials(account.login,"sample-token"),true);
        ApplicationManager.getApplication().invokeAndWait(() -> {
            Settings.get().loadState(settings);
            ReviewPanel.settingsChanged(project);
        });
    }

    private void await(Predicate<ReviewPanel> ready, String step) throws InterruptedException {
        long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime()<deadline) {
            var done = new boolean[1];
            ApplicationManager.getApplication().invokeAndWait(() -> {
                var panel = ReviewPanel.find(project);
                done[0] = panel != null && ready.test(panel);
            });
            if (done[0]) return;
            Thread.sleep(100);
        }
        throw new AssertionError("Timed out waiting for " + step);
    }

    private McpToolCallResult invoke(String name, Map<String,?> args) throws InterruptedException {
        var input = (kotlinx.serialization.json.JsonObject) Json.Default.parseToJsonElement(new Gson().toJson(args));
        return BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, (scope, continuation) ->
            mcp.callTool(session,project.getBasePath(),new ClientInfo("Bitbucket Review test","1"),
                name,input,null,continuation));
    }

    private JsonObject call(String name, Map<String,?> args) throws InterruptedException {
        var answer = invoke(name,args);
        check(!answer.isError(),name + " failed: " + answer);
        var text = (McpToolCallResultContent.Text) answer.getContent()[0];
        return JsonParser.parseString(text.getText()).getAsJsonObject();
    }

    private void denied(String name, Map<String,?> args, String reason) throws InterruptedException {
        var answer = invoke(name,args);
        check(answer.isError() && ((McpToolCallResultContent.Text)answer.getContent()[0]).getText().contains(reason),
            name + " should have failed with " + reason + ": " + answer);
    }

    private static JsonObject first(JsonObject page) {
        check(page.getAsJsonArray("items").size()==1,page);
        return page.getAsJsonArray("items").get(0).getAsJsonObject();
    }

    private static void status(JsonObject response, String expected) {
        check(response.get("status").getAsString().equals(expected),response);
    }

    private static void check(boolean ok, Object message) {
        if (!ok) throw new AssertionError(message);
    }
}
