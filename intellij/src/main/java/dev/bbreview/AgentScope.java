package dev.bbreview;

import java.util.Arrays;
import java.util.List;

/** Snapshot for one IDE project and Bitbucket account. Applying settings invalidates existing handles. */
record AgentScope(Connection base, Settings.Data settings, String selection) {
    static final String ALL = "*";
    static final String KEYS = "keys:";

    static AgentScope current(ReviewPanel panel) {
        var sources = panel.scope();
        if (sources.size() != 1)
            throw new AgentBridge.Refused("Select one repository in Bitbucket Pull Requests to choose the account.");
        return forConnection(panel, sources.getFirst());
    }

    static boolean permits(ReviewPanel panel, Connection connection) {
        return forConnection(panel, connection).allows(connection.project(), connection.repo());
    }

    private static AgentScope forConnection(ReviewPanel panel, Connection base) {
        var settings = Settings.get().getState();
        var account = settings.account(base.server(), base.login());
        var key = Settings.scope(panel.project);
        String scope = account == null ? "" : settings.agentScopes.getOrDefault(key + "/" + account.id, "");
        if (scope.startsWith(KEYS)) scope = String.join(",", parseKeys(scope.substring(KEYS.length())));
        else if (!scope.isEmpty() && !scope.equals(ALL)) throw new AgentBridge.Refused("Check the MCP project scope.");
        return new AgentScope(base, settings, scope);
    }

    static List<String> parseKeys(String input) {
        var keys = Arrays.stream(input.split(",", -1)).map(String::strip).distinct().toList();
        if (keys.stream().anyMatch(key -> key.length() > 128 || !Mapping.validPart(key)))
            throw new IllegalArgumentException("Invalid Bitbucket project keys");
        return keys;
    }

    boolean local() { return selection.isEmpty(); }
    boolean all() { return ALL.equals(selection); }
    List<String> projects() {
        if (all()) return List.of();
        return local() ? List.of(base.project()) : List.of(selection.split(","));
    }

    boolean allowsProject(String key) {
        return key.length() <= 128 && Mapping.validPart(key) &&
            (all() || projects().stream().anyMatch(key::equalsIgnoreCase));
    }

    boolean allows(String project, String repository) {
        return allowsProject(project) && repository.length() <= 256 && Mapping.validPart(repository) &&
            (!local() || base.repo().equalsIgnoreCase(repository));
    }

    Connection target(String project, String repository) {
        if (!allows(project, repository))
            throw new AgentBridge.Refused("Repository outside the allowed MCP scope.");
        return new Connection(base.server(), project, repository, base.login(), base.insecure(), "", "");
    }
}
