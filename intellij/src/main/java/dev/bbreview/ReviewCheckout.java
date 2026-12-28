package dev.bbreview;

import com.intellij.dvcs.repo.Repository;
import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vcs.changes.ChangeListManager;
import git4idea.GitStandardRemoteBranch;
import git4idea.branch.GitBrancher;
import git4idea.fetch.GitFetchSupport;
import git4idea.repo.GitRemote;
import git4idea.repo.GitRepository;
import git4idea.repo.GitRepositoryManager;
import git4idea.validators.GitRefNameValidator;

import java.util.List;
import java.util.Objects;

/** Git operations are explicit, scoped to the mapped root and never use the Bitbucket HTTP token. */
final class ReviewCheckout {
    private static final String TITLE = "Ветка pull request";
    private final ReviewDetail detail;
    private final ReviewPanel owner;

    ReviewCheckout(ReviewDetail detail) {
        this.detail = detail;
        owner = detail.owner;
    }

    private GitRepository repository() {
        return repository(owner.project,detail.data.connection());
    }

    static GitRepository repository(Project project,Connection connection) {
        var root = connection.root();
        if (root.isBlank() || project.isDisposed() || !TrustedProjects.isProjectTrusted(project)) return null;
        for (var repo : GitRepositoryManager.getInstance(project).getRepositories())
            if (repo.getRoot().getPath().equals(root) && !repo.isDisposed()) return repo;
        return null;
    }

    // GitRemote.equals only compares the name.
    static boolean sameRemote(GitRemote expected,GitRemote actual) {
        return expected.equals(actual) && expected.getUrls().equals(actual.getUrls());
    }

    static boolean sameRepo(Connection c, Pull p) {
        return c.project().equalsIgnoreCase(p.sourceProject()) && c.repo().equalsIgnoreCase(p.sourceRepo());
    }

    static boolean validName(String name) {
        return name!=null && !name.isBlank() && !name.startsWith("-") && !name.startsWith("refs/")
            && !name.equalsIgnoreCase("HEAD") && !name.equals("@") && !name.contains(":")
            && name.codePoints().noneMatch(n -> Character.isISOControl(n) || Character.getType(n)==Character.FORMAT)
            && GitRefNameValidator.getInstance().checkInput(name);
    }

    private GitRemote source(GitRepository repo) {
        var c = detail.data.connection();
        var p = detail.data.pull();
        if (!validName(p.sourceBranch()) || !p.sourceHash().matches("(?i)[0-9a-f]{40}([0-9a-f]{24})?")) return null;
        String name = c.remote();
        // A fork must have its own, already configured remote on this exact root.
        if (!sameRepo(c,p)) {
            var matches = Settings.connections(owner.project).stream().filter(other ->
                c.root().equals(other.root()) && c.server().equals(other.server()) &&
                c.login().equals(other.login()) && sameRepo(other,p)).toList();
            if (matches.size()!=1) return null;
            name = matches.getFirst().remote();
        }
        if (!validName(name)) return null;
        for (var r : repo.getRemotes()) if (r.getName().equals(name) && r.getUrls().size()==1) return r;
        return null;
    }

    // Prefer the actual tracking branch, including a locally renamed one. Never reset a namesake.
    static String localName(GitRepository repo,GitRemote remote,String source) {
        String tracked = null;
        int count = 0;
        for (var info : repo.getBranchTrackInfos()) {
            if (!remote.getName().equals(info.getRemote().getName()) ||
                !source.equals(info.getRemoteBranch().getNameForRemoteOperations())) continue;
            String name = info.getLocalBranch().getName();
            if (name.equals(repo.getCurrentBranchName())) return validName(name) ? name : null;
            count++;
            if (tracked==null || name.equals(source)) tracked = name;
        }
        if (tracked!=null) return (count==1 || tracked.equals(source)) && validName(tracked) ? tracked : null;
        var local = repo.getBranches().findLocalBranch(source);
        if (local!=null && (!source.equals(local.getName()) || repo.getBranchTrackInfo(source)!=null)) return null;
        return source;
    }

    record Plan(String local,String startPoint,String revision) {
        boolean matches(GitRepository repo) {
            return unchanged(repo,local,revision);
        }

        void checkout(GitBrancher git,GitRepository repo,Runnable after) {
            if (startPoint==null) git.checkout(local,false,List.of(repo),after);
            else git.checkoutNewBranchStartingFrom(local,startPoint,false,List.of(repo),after);
        }
    }

    static Plan plan(GitRepository repo,GitRemote remote,String source,String head) {
        var tracking = new GitStandardRemoteBranch(remote,source);
        var branches = repo.getBranches();
        var hash = branches.getHash(tracking);
        if (hash==null || !head.equalsIgnoreCase(hash.asString())) return null;
        String local = localName(repo,remote,source);
        if (local==null) return null;
        var existing = branches.findLocalBranch(local);
        if (existing==null) return new Plan(local,tracking.getFullName(),hash.asString());
        var revision = branches.getHash(existing);
        return revision==null ? null : new Plan(local,null,revision.asString());
    }

    boolean checkedOut() {
        var repo = repository();
        var remote = repo==null ? null : source(repo);
        return remote!=null && repo.getCurrentBranchName()!=null &&
            repo.getCurrentBranchName().equals(localName(repo,remote,detail.data.pull().sourceBranch()));
    }

    boolean canCheckout() {
        var repo = repository();
        return repo!=null && source(repo)!=null && detail.data.pull().open();
    }

    private void info(String text) {
        if (!owner.project.isDisposed()) Messages.showInfoMessage(owner.project,text,TITLE);
    }

    private boolean active(ReviewData data,GitRepository repo) {
        return owner.active(detail) && data==detail.data && repo==repository()
            && Settings.connections(owner.project).contains(data.connection());
    }

    // With an editor continuation the user may deliberately stay on a different local branch.
    void request(Runnable edit) {
        var data = detail.data;
        var repo = repository();
        if (repo==null || !active(data,repo)) {
            info("Проверьте привязку к локальному репозиторию и обновите PR.");
            return;
        }
        if (owner.switchingBranch) { info("Дождитесь завершения переключения ветки."); return; }
        var p = data.pull();
        String current = repo.getCurrentBranchName();
        String head = repo.getCurrentRevision();
        var remote = source(repo);
        String local = remote==null ? null : localName(repo,remote,p.sourceBranch());
        boolean here = local!=null && local.equals(current);
        if (here && p.sourceHash().equalsIgnoreCase(head)) {
            if (edit!=null) edit.run();
            else info("Ветка PR уже открыта · "+current);
            return;
        }
        String label = (current==null ? "HEAD" : current)+" · "+(head==null ? "нет коммита" : ReviewData.shortHash(head));
        String context = "Рабочая копия   "+label+"\nPR #"+p.id()+"   "+p.sourceBranch()+" · "+ReviewData.shortHash(p.sourceHash())
            +"\n"+data.connection().root()+"\n\n";
        String reason = !p.open() ? "Этот PR закрыт."
            : remote==null ? "Для исходного репозитория PR нет подходящего Git remote."
            : local==null ? "Не удалось однозначно выбрать локальную ветку. Проверьте привязки веток в Git."
            : here ? "Ветка уже открыта, но локальный коммит отличается от PR. Автоматического обновления нет."
            : !ready(repo) ? "Сначала завершите текущую операцию Git." : null;
        if (reason!=null) {
            if (edit==null) info(context+reason);
            else if (Messages.showOkCancelDialog(owner.project,context+reason,TITLE,"Открыть в текущей","Отмена",
                    Messages.getQuestionIcon())==Messages.OK && active(data,repo) && unchanged(repo,current,head)) edit.run();
            return;
        }

        boolean create = repo.getBranches().findLocalBranch(local)==null;
        String prompt = "Получить "+remote.getName()+"/"+p.sourceBranch()+" и "+
            (create ? "создать локальную ветку «"+local+"» с переключением на неё?" : "переключиться на «"+local+"»?");
        if (!ChangeListManager.getInstance(owner.project).getChangesIn(repo.getRoot()).isEmpty())
            prompt += "\nЕсть локальные изменения. Они могут перейти в другую ветку.";
        String[] buttons = edit==null ? new String[]{"Переключиться","Отмена"} :
            new String[]{"Переключиться и открыть","Открыть в текущей","Отмена"};
        int answer = Messages.showDialog(owner.project,context+prompt,TITLE,buttons,buttons.length-1,Messages.getQuestionIcon());
        if (!active(data,repo) || !unchanged(repo,current,head)) return;
        if (edit!=null && answer==1) { edit.run(); return; }
        if (answer!=0 || owner.switchingBranch || !ready(repo)) return;

        owner.switchingBranch = true;
        new Task.Backgroundable(owner.project,"Получение ветки "+p.sourceBranch(),true) {
            boolean fetched;
            boolean started;

            @Override public void run(ProgressIndicator indicator) {
                indicator.checkCanceled();
                if (repo.isDisposed()) return;
                repo.update();
                indicator.checkCanceled();
                if (!ready(repo) || !unchanged(repo,current,head) || repo.getRemotes().stream()
                    .noneMatch(r -> sameRemote(remote,r))) return;
                var result = GitFetchSupport.fetchSupport(owner.project).fetch(repo,remote,refspec(remote.getName(),p.sourceBranch()));
                if (!result.isSuccessful()) {
                    result.showNotificationIfFailed();
                    return;
                }
                indicator.checkCanceled();
                repo.update();
                indicator.checkCanceled();
                fetched = true;
            }

            @Override public void onSuccess() {
                if (!fetched || !active(data,repo)) return;
                if (!ready(repo) || !unchanged(repo,current,head) || !sameRemote(remote,source(repo))) {
                    info("Состояние Git изменилось. Проверьте ветку и повторите действие.");
                    return;
                }
                var plan = plan(repo,remote,p.sourceBranch(),p.sourceHash());
                if (plan==null) {
                    info("Не удалось подтвердить коммит ветки PR. Обновите PR и повторите действие.");
                    return;
                }
                if (!plan.local().equals(local) || create!=(plan.startPoint()!=null)) {
                    info("Изменился список локальных веток. Повторите действие.");
                    return;
                }
                if (!plan.revision().equalsIgnoreCase(p.sourceHash())) {
                    if (Messages.showOkCancelDialog(owner.project,
                        "Локальная ветка «"+local+"» отличается от версии PR. Перейти на её текущий коммит "+
                        ReviewData.shortHash(plan.revision())+" без сброса и слияния?",TITLE,
                        "Перейти на локальную","Отмена",Messages.getQuestionIcon())!=Messages.OK) return;
                    if (!active(data,repo) || !unchanged(repo,current,head) || !ready(repo) ||
                        !sameRemote(remote,source(repo)) || !plan.equals(plan(repo,remote,p.sourceBranch(),p.sourceHash()))) return;
                }
                Runnable after = () -> {
                    owner.switchingBranch = false;
                    if (!active(data,repo)) return;
                    detail.header.updateBranch();
                    if (edit!=null && plan.matches(repo)) edit.run();
                };
                plan.checkout(GitBrancher.getInstance(owner.project),repo,after);
                started = true;
            }

            @Override public void onFinished() {
                if (!started) owner.switchingBranch = false;
            }
        }.queue();
    }

    static String refspec(String remote,String name) {
        return "refs/heads/"+name+":refs/remotes/"+remote+"/"+name;
    }

    private static boolean ready(GitRepository repo) {
        return !repo.isFresh() && (repo.getState()==Repository.State.NORMAL || repo.getState()==Repository.State.DETACHED);
    }

    static boolean unchanged(GitRepository repo,String branch,String revision) {
        return Objects.equals(branch,repo.getCurrentBranchName()) && Objects.equals(revision,repo.getCurrentRevision());
    }
}
