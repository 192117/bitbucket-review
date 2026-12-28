package dev.bbreview;

import com.intellij.vcs.log.impl.HashImpl;
import git4idea.GitLocalBranch;
import git4idea.GitStandardRemoteBranch;
import git4idea.branch.GitBrancher;
import git4idea.branch.GitBranchesCollection;
import git4idea.repo.GitBranchTrackInfo;
import git4idea.repo.GitRemote;
import git4idea.repo.GitRepository;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;

/** Exercise the IDE's branch model without running Git or changing the workspace. */
final class BranchSmoke {
    private static final String NAME = "feature/PR-1", HEAD = "a".repeat(40), OLD = "b".repeat(40);
    private static final GitRemote ORIGIN = remote("origin");
    private static final GitStandardRemoteBranch TRACKING = new GitStandardRemoteBranch(ORIGIN,NAME);

    private static GitRemote remote(String name) {
        return new GitRemote(name,List.of("ssh://example.invalid/team/"+name+".git"),List.of(),List.of(),List.of());
    }

    private static GitBranchTrackInfo tracks(String local,GitRemote remote) {
        return new GitBranchTrackInfo(new GitLocalBranch(local),new GitStandardRemoteBranch(remote,NAME),false);
    }

    private static GitRepository repo(String current,String local,GitBranchTrackInfo... tracking) {
        var branches = new GitBranchesCollection(local==null ? Map.of() : Map.of(new GitLocalBranch(local),HashImpl.build(OLD)),
            Map.of(TRACKING,HashImpl.build(HEAD)),List.of());
        return (GitRepository)Proxy.newProxyInstance(BranchSmoke.class.getClassLoader(),new Class[]{GitRepository.class},
            (self,method,args) -> switch (method.getName()) {
                case "getBranches" -> branches;
                case "getBranchTrackInfos" -> List.of(tracking);
                case "getBranchTrackInfo" -> List.of(tracking).stream().filter(it ->
                    it.getLocalBranch().getName().equals(args[0])).findFirst().orElse(null);
                case "getCurrentBranchName" -> current;
                case "getCurrentRevision" -> OLD;
                default -> throw new AssertionError(method);
            });
    }

    private static void operation(ReviewCheckout.Plan plan, GitRepository repo, String method, Object... prefix) {
        int[] calls = {0};
        var git = (GitBrancher)Proxy.newProxyInstance(BranchSmoke.class.getClassLoader(),new Class[]{GitBrancher.class},
            (self,called,args) -> {
                check(called.getName().equals(method) && args.length==prefix.length+2);
                for (int i=0;i<prefix.length;i++) check(prefix[i].equals(args[i]));
                check(args[prefix.length] instanceof List<?> roots && roots.size()==1 && roots.getFirst()==repo);
                ((Runnable)args[prefix.length+1]).run();
                return null;
            });
        plan.checkout(git,repo,() -> calls[0]++);
        check(calls[0]==1);
    }

    static void run(Connection connection,Pull pull) {
        check(ReviewCheckout.sameRepo(connection,pull));
        check(!ReviewCheckout.sameRepo(new Connection(connection.server(),"~fork","demo","alice",false,"",""),pull));
        check(ReviewCheckout.validName(NAME));
        for (String invalid : List.of("","-f","HEAD","@","@{1}","refs/heads/ab","a:b","a..b","ab.lock",
            "../main","a?","feature/*","a\nb","a b","a\\b","x\u202Eabc"))
            if (ReviewCheckout.validName(invalid)) throw new AssertionError("Invalid branch accepted: "+invalid);
        check(ReviewCheckout.refspec("origin",NAME).equals("refs/heads/feature/PR-1:refs/remotes/origin/feature/PR-1"));
        var repo = repo("develop",null);
        check(ReviewCheckout.plan(repo,ORIGIN,NAME,OLD)==null);
        check(ReviewCheckout.plan(repo,ORIGIN,"missing",HEAD)==null);
        var create = ReviewCheckout.plan(repo,ORIGIN,NAME,HEAD);
        check(create!=null && create.revision().equals(HEAD) && !create.matches(repo));
        operation(create,repo,"checkoutNewBranchStartingFrom",NAME,"refs/remotes/origin/"+NAME,false);
        var other = remote("fork");
        check(ReviewCheckout.sameRemote(ORIGIN,remote("origin")));
        check(!ReviewCheckout.sameRemote(ORIGIN,new GitRemote("origin",other.getUrls(),List.of(),List.of(),List.of())));
        check(ReviewCheckout.plan(repo("develop",NAME,tracks(NAME,other)),ORIGIN,NAME,HEAD)==null);
        check(ReviewCheckout.localName(repo("main","one",tracks("one",ORIGIN),tracks("two",ORIGIN)),ORIGIN,NAME)==null);
        var alias = repo("develop","review",tracks("review",ORIGIN));
        var existing = ReviewCheckout.plan(alias,ORIGIN,NAME,HEAD);
        check(existing!=null && existing.revision().equals(OLD));
        operation(existing,alias,"checkout","review",false);
        check(!existing.matches(alias)); // Brancher also calls the callback on cancellation.
        check(existing.matches(repo("review","review",tracks("review",ORIGIN))));
        check(!create.matches(repo(NAME,NAME))); // Branch name alone is insufficient.
        System.out.println("BranchSmoke: refs, fork, tracking, collisions, stale head, safe checkout and cancellation OK");
    }

    private static void check(boolean value) {
        if (!value) throw new AssertionError("Branch checkout");
    }
}
