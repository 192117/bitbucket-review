package dev.bbreview;

import java.io.IOException;
import java.util.List;

public final class DiffCacheTest {
    public static void main(String[] args) throws Exception {
        var cache = new DiffCache();
        var file = new Change("a.py","a.py","MODIFY","a","b");
        var changes = new Changes("base","head",List.of(file),false);
        var diff = new FileDiff(file,"one","two",List.of(),false);
        var partial = new FileDiff(file,"one","two",List.of(),true);
        int[] reads = {0};
        DiffCache.Loader source = () -> { reads[0]++; return diff; };
        for (int i=0;i<100;i++) assert cache.load(changes,file,source)==diff;
        assert reads[0]==1 : "Repeated preview read the file again";
        assert cache.load(new Changes("base","head",List.of(file),false,true),file,source)==diff;
        assert cache.load(new Changes("base","changed",List.of(file),false),file,source)==diff;
        assert reads[0]==3 : "Crossed a comparison boundary";
        var fresh = new DiffCache();
        try {
            fresh.load(changes,file,() -> { throw new IOException("cancelled"); });
            throw new AssertionError("Swallowed failure");
        } catch (IOException expected) {}
        assert fresh.load(changes,file,() -> partial)==partial;
        assert fresh.load(changes,file,source)==diff;
        assert reads[0]==4 : "Retained an error or partial patch";
        for (int i=0;i<16;i++) {
            var other = new Change(i+".py",i+".py","ADD","","b");
            fresh.load(changes,other,() -> new FileDiff(other,"","sample",List.of(),false));
        }
        assert fresh.load(changes,file,source)==diff && reads[0]==5;
        var big = new FileDiff(file,"X".repeat(4*1024*1024),"x",List.of(),false);
        var large = new DiffCache();
        assert large.load(changes,file,() -> big)==big;
        assert large.load(changes,file,source)==diff && reads[0]==6;
        System.out.println("DiffCacheTest OK | 100 previews, 1 read, revisions, retry, count and size limits");
    }
}
