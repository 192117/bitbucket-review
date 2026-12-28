package dev.bbreview;

import java.util.List;

public final class ReviewDataTest {
    private static final Person AUTHOR = new Person("ao","Автор","AUTHOR");
    private static final Person ME = new Person("alice","Алиса","APPROVED");
    private static final Connection SERVER = new Connection("https://example.invalid","T","repo","alice",false,"","origin");
    private static final Change FILE = new Change("dir/now.py","dir/old.py","MOVE","blob1","blob2");
    private static final Anchor LINE = new Anchor(FILE.path(),1,"TO","ADDED","base","head",false);

    private static Note note(int id, Anchor anchor) {
        return new Note(id,0,"Name","text",1000,false,false,anchor,List.of());
    }

    private static Pull pull(String head, String target, String branch, boolean draft) {
        return new Pull(41, 5, "Рефакторинг", "", "OPEN", draft, AUTHOR, List.of(ME),
            "task-10",branch,head,target,"~ao","demo",10000,"");
    }

    private static ReviewData review(Connection c, String head, String base) {
        return new ReviewData(new Row(c, pull(head, "target","main",false), ME),
            new Changes(base, head, List.of(FILE),false),
            List.of(note(1,null),note(2,LINE),
                note(3,new Anchor(FILE.path(),0,"","","base","head",false)),
                note(4,new Anchor(FILE.path(),1,"TO","ADDED","base","head",true)),
                note(5,new Anchor(FILE.path(),1,"TO","ADDED","base","previous",false))));
    }

    public static void main(String[] args) {
        ReviewData data = review(SERVER,"head","base");
        assert ReviewData.shortName("Иванова Анна Петровна").equals("Иванова А. П.");
        assert ReviewData.shortName("Build Bot").equals("Build Bot");
        assert ReviewData.shortName("bot_01").equals("bot_01");
        assert data.shortPlace(LINE).equals("now.py:1 · справа");
        var duplicate = new Change("other/now.py","other/now.py","ADD","","z");
        var two = new ReviewData(data.row(),new Changes("base","head",List.of(FILE,duplicate),false),List.of());
        assert two.shortPlace(LINE).equals("dir/now.py:1 · справа");
        assert ReviewData.place(LINE).equals("dir/now.py:1 · справа");
        Row row = data.row();
        for (String token : List.of("РЕФАКТОРИНГ","#41","41","ao","автор","Алиса","alice","task-10","MAIN","repo"))
            assert ReviewData.matches(row,token,0) : token;
        assert !ReviewData.matches(row,"#4",0);
        assert !ReviewData.matches(row,"",2);
        assert ReviewData.matches(row,"",1);
        assert ReviewData.matches(new Row(SERVER,row.pull(),AUTHOR),"",2);
        assert !ReviewData.matches(new Row(SERVER,row.pull(),AUTHOR),"",1);
        assert !ReviewData.matches(new Row(SERVER,row.pull(),null),"",1);
        assert !ReviewData.matches(new Row(SERVER,row.pull(),null),"",2);
        assert data.forFile(FILE).stream().map(Note::id).toList().equals(List.of(2L,3L));
        assert data.current(LINE);
        var single = new ReviewData(row,new Changes("base","head",List.of(FILE),false,true),data.notes());
        assert !single.current(LINE) && single.forFile(FILE).isEmpty();
        assert !data.sameVersions(single) && !data.markKey(FILE).equals(single.markKey(FILE));
        assert data.file(null) == null && !data.current(null);
        assert data.file(new Anchor("dir/old.py",1,"FROM","REMOVED","base","head",false)).equals(FILE);
        assert !data.current(new Anchor(FILE.path(),1,"TO","ADDED","","",false));
        assert ReviewData.sameCommits(row.pull(),data.pull());
        assert !ReviewData.sameCommits(row.pull(),pull("head","changed","main",false));
        assert !ReviewData.sameCommits(row.pull(),pull("head","target","other",false));
        assert !ReviewData.sameCommits(row.pull(),pull("head","target","main",true));
        ReviewData changed = review(SERVER,"next","otherBase");
        assert !changed.sameVersions(data);
        assert !review(SERVER,"head","otherBase").sameVersions(data);
        assert !review(SERVER,"next","base").sameVersions(data);
        assert data.markKey(FILE).equals(changed.markKey(FILE));
        assert !data.markKey(FILE).equals(changed.markKey(new Change(FILE.path(),FILE.oldPath(),"MOVE","blob1","blob3")));
        Change added = new Change("new","new","ADD","","blob");
        Change lost = new Change("old","old","DELETE","blob","");
        Change unknown = new Change("new","new","MODIFY","","");
        assert data.markKey(added).equals(changed.markKey(added));
        assert data.markKey(lost).equals(changed.markKey(lost));
        assert !data.markKey(unknown).equals(changed.markKey(unknown));
        for (Connection other : List.of(new Connection("https://other.invalid","T","repo","alice",false,"","origin"),
            new Connection(SERVER.server(),"T","repo","bob",false,"","origin"),
            new Connection(SERVER.server(),"X","repo","alice",false,"","origin"))) {
            ReviewData independent = review(other,"head","base");
            assert !data.sameVersions(independent);
            assert !data.markKey(FILE).equals(independent.markKey(FILE));
        }
        System.out.println("ReviewDataTest OK");
    }
}
