package dev.bbreview;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.util.Locale;
import java.util.Set;

import static dev.bbreview.Bitbucket.*;

/** One server page per call. Only project keys, repository slugs and public summaries leave the IDE. */
final class AgentCatalog {
    private AgentCatalog() {}

    static JsonObject projects(Bitbucket api, AgentScope scope, String query, int offset) throws IOException {
        return directory(api, scope, "", query, offset, true);
    }

    static JsonObject repositories(Bitbucket api, AgentScope scope, String project, String query, int offset)
            throws IOException {
        return directory(api, scope, project, query, offset, false);
    }

    private static JsonObject directory(Bitbucket api, AgentScope scope, String project, String query, int offset,
                                        boolean projects) throws IOException {
        check(scope, project, query, offset);
        JsonArray items = new JsonArray();
        if (scope.local()) {
            Connection base = scope.base();
            if (offset == 0) entry(items, base.project(), projects ? "" : base.repo(), "", query);
            return result(items, null, offset);
        }
        String path = projects ? "/projects" : project.isEmpty() ? "/repos?permission=REPO_READ" :
            "/projects/" + segment(project) + "/repos";
        JsonObject page = api.catalogPage(path, offset);
        for (var value : array(page, "values")) {
            JsonObject row = value.getAsJsonObject();
            String key = str(projects ? row : obj(row, "project"), "key");
            String slug = projects ? "" : str(row, "slug");
            if (projects ? !scope.allowsProject(key) : !scope.allows(key, slug)) continue;
            if (!project.isEmpty() && !project.equalsIgnoreCase(key)) continue;
            entry(items, key, slug, str(row, "name"), query);
        }
        return result(items, page, offset);
    }

    private static void entry(JsonArray items, String project, String repo, String name, String query) {
        String key = repo.isEmpty() ? project : repo;
        if (!matches(query, key, name)) return;
        JsonObject out = new JsonObject();
        out.addProperty("project", project);
        if (!repo.isEmpty()) out.addProperty("repository", repo);
        out.addProperty("name", name.isBlank() || name.length() > 256 ? key : name);
        items.add(out);
    }

    static JsonObject search(Bitbucket api, AgentScope scope, String project, String repository, String query,
                             String filter, String state, int offset) throws IOException {
        check(scope, project, query, offset);
        if (!Set.of("OPEN", "MERGED", "DECLINED").contains(state) ||
            !Set.of("ALL", "MINE", "AWAITING_MY_REVIEW", "PARTICIPATING").contains(filter) ||
            filter.equals("AWAITING_MY_REVIEW") && !state.equals("OPEN"))
            throw new AgentBridge.Refused("Invalid filter or state. AWAITING_MY_REVIEW requires OPEN.");
        if (repository.isEmpty() && scope.local()) {
            project = scope.base().project();
            repository = scope.base().repo();
        }
        if (!repository.isEmpty()) scope.target(project, repository);
        if (repository.isEmpty() && filter.equals("ALL"))
            throw new AgentBridge.Refused("List bb_list_repositories and supply project and repository for each search.");

        boolean dashboard = repository.isEmpty() || filter.equals("PARTICIPATING");
        String path = dashboard ? "/dashboard/pull-requests" : repoPath(project, repository) + "/pull-requests";
        path += "?state=" + state;
        if (dashboard && filter.equals("MINE")) path += "&role=AUTHOR";
        if (dashboard && filter.equals("AWAITING_MY_REVIEW")) path += "&role=REVIEWER&participantStatus=UNAPPROVED";
        JsonObject page = api.catalogPage(path, offset);
        Person me = filter.equals("ALL") ? null : api.me();
        if (me == null && !filter.equals("ALL")) throw new AgentBridge.Refused("Cannot verify the current Bitbucket user.");
        JsonArray items = new JsonArray();
        for (var value : array(page, "values")) {
            JsonObject row = value.getAsJsonObject();
            JsonObject target = obj(obj(row, "toRef"), "repository");
            String key = str(obj(target, "project"), "key");
            String slug = str(target, "slug");
            if (!scope.allows(key, slug) || !project.isEmpty() && !project.equalsIgnoreCase(key) ||
                !repository.isEmpty() && !repository.equalsIgnoreCase(slug)) continue;
            Connection connection = scope.target(key, slug);
            Pull pull = parsePull(row, connection);
            if (!state.equals(pull.state()) || !matches(query, "#" + pull.id(), pull.title(), pull.description(),
                                                        pull.sourceBranch(), pull.targetBranch())) continue;
            JsonObject summary = AgentRead.summary(new Row(connection, pull, me));
            if (filter.equals("MINE") && !flag(summary, "authoredByMe") ||
                filter.equals("AWAITING_MY_REVIEW") && !flag(summary, "awaitingMyReview")) continue;
            summary.remove("reviewId"); // Only bb_get_pull_request issues a background review handle.
            summary.addProperty("updated", pull.updated());
            items.add(summary);
        }
        return result(items, page, offset);
    }

    private static void check(AgentScope scope, String project, String query, int offset) {
        if (offset < 0 || query.length() > 512 || !project.isEmpty() && !scope.allowsProject(project))
            throw new AgentBridge.Refused("Check the project key, MCP scope, search text and page offset.");
    }

    private static boolean matches(String query, String... values) {
        String needle = query.strip().toLowerCase(Locale.ROOT);
        for (String value : values) if (value.toLowerCase(Locale.ROOT).contains(needle)) return true;
        return false;
    }

    private static JsonObject result(JsonArray items, JsonObject page, int offset) {
        JsonObject out = new JsonObject();
        out.add("items", items);
        out.addProperty("offset", offset);
        if (page != null && !flag(page, "isLastPage")) out.addProperty("nextOffset", number(page, "nextPageStart"));
        return out;
    }
}
