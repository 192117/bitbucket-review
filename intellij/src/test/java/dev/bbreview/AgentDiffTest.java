package dev.bbreview;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class AgentDiffTest {
    private static final Change FILE = new Change("x y","x y","MODIFY","a".repeat(40),"b".repeat(40));
    private static final String PATCH = "diff --git a/x y b/x y\nindex aaaa..bbbb 100644\n--- a/x y\t\n+++ b/x y\t\n"+
        "@@ -1 +1,2 @@ fn\n-a\n+b\n+c\n@@ -5 +6 @@\n-d\n+e\n\\ No newline at end of file\n";
    private static final Change NEW = new Change("z","z","ADD","","b".repeat(40));
    private static final String ADDED = "diff --git src://z dst://z\nnew file mode 100644\nindex 0000..bbbb\n"+
        "--- /dev/null\n+++ dst://z\n@@ -0,0 +1 @@\n+z\n";

    @Test void bothFormatsMovesAndPages() {
        var deleted = new Change("old","old","DELETE","b".repeat(40),"");
        String removal = "diff --git a/old b/old\ndeleted file mode 100644\nindex bbbb..0000\n"+
            "--- a/old\n+++ /dev/null\n@@ -1 +0,0 @@\n-x\n";
        var files = AgentDiff.parse(List.of(FILE,NEW,deleted),PATCH+ADDED+removal);
        assertEquals(3,files.size());
        assertEquals(new AgentDiff.Line(1,"FROM","REMOVED","x"),files.get(deleted).lines().getFirst());
        assertEquals(new AgentDiff.Line(1,"TO","ADDED","z"),files.get(NEW).lines().getFirst());
        var page = AgentRead.diff(files.get(FILE),4).getAsJsonArray("items");
        assertEquals(1,page.size());
        assertEquals(6,page.get(0).getAsJsonObject().get("line").getAsInt());
    }

    @Test void skipsOnlyUnverifiedBlocks() {
        for (String invalid : List.of(PATCH+PATCH,PATCH.replace("bbbb","cccc"),PATCH.replace("+++ b/x","+++ b/other"),
                PATCH.replace("-5 +6","-5 +7"),PATCH.replace("-5 +6","-1 +2"),PATCH.replace("+1,2","+1,5"),
                PATCH.replace("+e\n",""),PATCH.replace("-5 +6","-0 +0"),PATCH.replace("+e","Binary files differ"))) {
            var files = AgentDiff.parse(List.of(FILE,NEW),invalid+ADDED);
            assertEquals(List.of(NEW),List.copyOf(files.keySet()));
        }
        assertTrue(AgentDiff.parse(List.of(FILE),PATCH.stripTrailing()).isEmpty());
    }

    @Test void retriesFailedReadsAndReusesFallbackOnlyOnSuccess() throws Exception {
        var cache = new DiffCache();
        var changes = new Changes("a","b", List.of(FILE),false);
        assertThrows(IOException.class,() -> cache.agent(changes,FILE,
            () -> { throw new IOException(); },() -> fail("no fallback after transport errors")));
        var diff = new FileDiff(FILE,"a","b",List.of(),false);
        assertEquals(AgentDiff.from(diff),cache.agent(changes,FILE,Map::of,() -> diff));
        assertEquals(AgentDiff.from(diff),cache.agent(changes,FILE,() -> fail("no second patch"),() -> fail("cached")));
        var range = new Changes("a","c",List.of(FILE),false,true);
        var other = new FileDiff(FILE,"x","y",List.of(),true);
        assertTrue(cache.agent(range,FILE,() -> fail("no patch for a commit"),() -> other).truncated());
    }

    @Test void acceptsSecondsAndHttpDate() {
        assertEquals(45,ApiHttp.retrySeconds("45",0));
        assertEquals(60,ApiHttp.retrySeconds("Thu, 01 Jan 1970 00:01:00 GMT",500));
        assertEquals(30,ApiHttp.retrySeconds("",0));
        assertEquals(30,ApiHttp.retrySeconds("invalid",0));
    }
}
