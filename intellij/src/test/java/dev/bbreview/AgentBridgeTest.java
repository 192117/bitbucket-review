package dev.bbreview;

import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.bbreview.AgentBridge.Access.*;
import static org.junit.jupiter.api.Assertions.*;

final class AgentBridgeTest {
    @Test void accessIsOptInScopedAndRevocable() {
        var state = new Settings.Data();
        for (var access : values()) assertFalse(access.allowed(state,"a"));
        DRAFTS.set(state,"a",true);
        READ.set(state,"a",true);
        assertFalse(DRAFTS.allowed(state,"a"));
        DRAFTS.set(state,"a",true);
        READ.set(state,"b",true);
        assertFalse(DRAFTS.allowed(state.copy(),"b"));
        assertTrue(DRAFTS.allowed(state.copy(),"a"));
        assertFalse(PUBLISH.allowed(state,"a"));
        assertFalse(LOCAL.allowed(state,"a"));
        var copy = state.copy();
        READ.set(copy,"a",false);
        READ.set(copy,"a",true);
        assertFalse(DRAFTS.allowed(copy,"a"));
        assertTrue(DRAFTS.allowed(state,"a"));
        assertTrue(READ.allowed(copy,"b"));
    }

    private static Row row(String root, String login, int version, String head, String target) {
        var c = new Connection("https://example.invalid","TEST","demo",login,false,root,"origin");
        var p = new Pull(42,version,"Title","","OPEN",false,new Person("bob","Bob",""),List.of(),
            "feature","main",head,target,"TEST","demo",1,"");
        return new Row(c,p,null);
    }

    @Test void reviewHandleBindsEditorAccountAndRevisions() {
        String key = AgentBridge.key(row("/a","alice",3,"head","target"));
        assertEquals(key,AgentBridge.key(row("/a","alice",3,"head","target")));
        for (var other : List.of(row("/a","alice",3,"new","target"), row("/a","alice",3,"head","new"),
            row("/b","alice",3,"head","target"), row("/a","eve",3,"head","target"),
            row("/a","alice",4,"head","target"))) assertNotEquals(key,AgentBridge.key(other));
    }

    @Test void onlyExactCurrentServerLinesCanBeCommented() {
        var file = new Change("x.py","x.py","MODIFY","a","b");
        var data = new ReviewData(row("/a","alice",3,"head","target"),
            new Changes("base","head",List.of(file),false), List.of());
        var line = new Anchor("x.py",1,"TO","ADDED","base","head",false);
        var diff = new FileDiff(file,"old","new",List.of(line),false);
        assertEquals(line,AgentBridge.line(data,diff,"TO",1));
        for (String side : List.of("FROM","","to"))
            assertThrows(AgentBridge.Refused.class, () -> AgentBridge.line(data,diff,side,1));
        for (int n : List.of(0,2,-1))
            assertThrows(AgentBridge.Refused.class, () -> AgentBridge.line(data,diff,"TO",n));
        for (var invalid : List.of(new FileDiff(file,"old","new",List.of(line),true),
            new FileDiff(file,"old","new",List.of(new Anchor("x.py",1,"TO","ADDED","base","previous",false)),false)))
            assertThrows(AgentBridge.Refused.class, () -> AgentBridge.line(data,invalid,"TO",1));
    }

    @Test void replacementRequiresExactTextForTruncatedDrafts() {
        var small = new Draft(1, 0, "me", "x".repeat(4096), "NORMAL", 0, "", null);
        var longDraft = new Draft(1, 0, "me", small.text()+"!", "NORMAL", 0, "", null);
        var huge = new Draft(1, 0, "me", "x".repeat(32769), "NORMAL", 0, "", null);
        assertEquals("new", AgentBridge.replacement(small, "new", ""));
        assertEquals("new", AgentBridge.replacement(longDraft, "new", longDraft.text()));
        assertThrows(AgentBridge.Refused.class, () -> AgentBridge.replacement(small, "new", "stale"));
        assertThrows(AgentBridge.Refused.class, () -> AgentBridge.replacement(longDraft, "new", ""));
        assertThrows(AgentBridge.Refused.class, () -> AgentBridge.replacement(longDraft, "new", small.text()));
        assertThrows(AgentBridge.Refused.class, () -> AgentBridge.replacement(huge, "new", huge.text()));
    }

    @Test void validatesCommentWithoutSilentlyChangingIt() {
        for (String value : List.of(" ","\n","a\0b","x".repeat(32769)))
            assertThrows(AgentBridge.Refused.class, () -> AgentBridge.text(value));
        assertEquals("   code\n",AgentBridge.text("   code\n"));
    }
}
