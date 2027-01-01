package dev.bbreview;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class AgentScopeTest {
    private final Connection base = new Connection("https://example.invalid/ctx","TEST","demo","alice",false,"/a","origin");
    private final Settings.Data settings = new Settings.Data();

    @Test void scopeNeverChangesServerAccountOrAttachesGitToBackgroundReviews() {
        var local = new AgentScope(base,settings,"");
        assertTrue(local.allows("test","demo"));
        assertFalse(local.allows("OTHER","demo"));
        assertFalse(local.allows("TEST","client"));
        var selected = new AgentScope(base,settings,"API,WEB");
        assertFalse(selected.allows("TEST","demo"));
        assertTrue(selected.allows("web","client"));
        assertEquals(new Connection(base.server(),"API","demo","alice",false,"",""),selected.target("API","demo"));
        assertThrows(AgentBridge.Refused.class, () -> selected.target("OTHER","demo"));
        var any = new AgentScope(base,settings,AgentScope.ALL);
        assertTrue(any.allows("OTHER","demo"));
        for (String invalid : List.of("", ".", "..", "*", "x/y", "x%2Fy", "https://example.invalid", "a?b")) {
            assertFalse(any.allows("API",invalid));
            assertFalse(any.allows(invalid,"demo"));
            assertThrows(IllegalArgumentException.class, () -> AgentScope.parseKeys("API," + invalid));
        }
        assertEquals(List.of("API","WEB"),AgentScope.parseKeys("API, WEB, API"));
    }

    @Test void removingAnAccountRevokesItsScopesInEveryProject() {
        var account = new Settings.Account(base.server(),base.login(),false);
        settings.accounts.add(account);
        settings.agentScopes.put("project/" + account.id,AgentScope.ALL);
        settings.agentScopes.put("another/" + account.id,AgentScope.KEYS + "TEST");
        var edited = settings.copy();
        edited.remove(account);
        assertTrue(edited.agentScopes.isEmpty());
        assertEquals(2,settings.agentScopes.size());
    }
}
