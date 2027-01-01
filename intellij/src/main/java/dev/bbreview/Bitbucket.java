package dev.bbreview;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Synchronous, background-thread-only client for Bitbucket Server/Data Center 8.19. */
final class Bitbucket implements AutoCloseable {
    static final int MAX_FILE_BYTES = 5 * 1024 * 1024;
    static final int MAX_ATTACHMENT_BYTES = 10 * 1024 * 1024;
    // Shared across clients and combined diff blocks. Each load makes at most two concurrent requests.
    private static final Semaphore DIFF_LOADS = new Semaphore(2, true);
    private static final String API = "/rest/api/1.0";
    private static final String REFRESH = "PR изменился. Обновите его и проверьте новую версию.";
    private final Connection connection;
    private final String repo;
    private final String pulls;
    private final ApiHttp http;

    Bitbucket(Connection connection, String token) throws IOException {
        this.connection = connection;
        repo = repoPath(connection.project(), connection.repo());
        pulls = API + repo + "/pull-requests";
        http = new ApiHttp(connection, token);
    }

    @Override public void close() { http.close(); }

    byte[] attachment(Attachment file) throws IOException {
        if (file==null || !Attachment.validId(file.id())) throw new IOException("Некорректный номер вложения.");
        return http.attachment(API+repo+"/attachments/"+file.id(),MAX_ATTACHMENT_BYTES);
    }

    String testConnection() throws IOException {
        JsonObject first = http.get(pulls + "?limit=5");
        requirePage(first);
        Person user;
        try {
            user = me();
        } catch (IOException ignored) {
            user = null;
        }
        String version = "";
        try {
            JsonObject info = http.get("/rest/api/latest/application-properties");
            version = str(info, "version");
        } catch (IOException ignored) {
            // Version information is optional and can be restricted by the administrator.
        }
        return "Bitbucket " + version + " · " + connection.project() + "/" + connection.repo()
            + "\nСписок PR доступен. Получено " + array(first, "values").size()
            + "\n" + (user == null ? "Личность аккаунта не подтверждена." : "Аккаунт " + user.name() + " (" + user.slug() + ")")
            + (connection.insecure() ? "\n⚠ Проверка SSL отключена." : "");
    }

    Person me() throws IOException {
        // A public profile by itself is not proof of the identity behind a token.
        String login = connection.login();
        JsonObject profile = null;
        try {
            profile = http.get(API + "/users/" + segment(login));
        } catch (ApiHttp.ApiStatusError ex) {
            if (ex.status == 401 || ex.status == 429) throw ex;
        }
        String actual = http.authenticatedUser();
        if (profile != null && !str(profile,"slug").isBlank()) {
            String name = str(profile, "name");
            String slug = str(profile, "slug");
            if (login.equalsIgnoreCase(name) || login.equalsIgnoreCase(slug)) {
                if (!actual.isBlank()) return matches(actual, name, slug) ? person(profile, "") : null;
                String id = http.authenticatedId();
                if (!id.isBlank() && (matches(id, name, slug) || id.equals(str(profile,"id")))) return person(profile,"");
            }
        }
        if (actual.isBlank()) {
            try {
                actual = http.text("/plugins/servlet/applinks/whoami", 4096).strip();
            } catch (IOException ignored) {
                return null;
            }
        }
        if (actual.isBlank() || actual.equalsIgnoreCase("anonymous")) return null;
        if (profile != null && matches(actual, str(profile, "name"), str(profile, "slug"))
            && matches(login, str(profile, "name"), str(profile, "slug"))) return person(profile, "");
        return login.equalsIgnoreCase(actual) ? new Person(actual, actual, "") : null;
    }

    private static boolean matches(String value, String name, String slug) {
        return value.equalsIgnoreCase(name) || value.equalsIgnoreCase(slug);
    }

    List<Pull> pulls() throws IOException { return pulls("OPEN"); }

    List<Pull> pulls(String state) throws IOException {
        if (!Set.of("OPEN","MERGED","DECLINED").contains(state)) throw new IOException("Неизвестный статус PR.");
        Map<Integer, Pull> results = new LinkedHashMap<>();
        pages(pulls + "?state="+state, page -> {
            for (JsonElement item : array(page, "values")) {
                Pull pull = parsePull(item.getAsJsonObject(), connection);
                if (state.equals(pull.state())) results.put(pull.id(), pull);
            }
        });
        return List.copyOf(results.values());
    }

    Pull pull(int id) throws IOException {
        if (id <= 0) throw new IOException("Некорректный номер PR.");
        Pull result = parsePull(http.get(pulls + "/" + id), connection);
        if (result.id() != id) throw new IOException("Ответ Bitbucket относится к другому PR.");
        return result;
    }

    static Pull parsePull(JsonObject data, Connection connection) throws IOException {
        int id = (int) number(data, "id");
        JsonObject from = obj(data,"fromRef");
        JsonObject to = obj(data,"toRef");
        JsonObject source = obj(from,"repository");
        JsonObject target = obj(to,"repository");
        String targetProject = str(obj(target, "project"),"key");
        if (id <= 0 || str(data,"state").isBlank() || !data.has("version") ||
            str(from,"latestCommit").isBlank() || str(to,"latestCommit").isBlank() ||
            !connection.repo().equalsIgnoreCase(str(target,"slug")) ||
            !connection.project().equalsIgnoreCase(targetProject)) {
            throw new IOException("Проверьте проект и репозиторий. Ответ Bitbucket не соответствует ожидаемому PR.");
        }
        List<Person> reviewers = new ArrayList<>();
        for (JsonElement element : array(data,"reviewers")) {
            if (!element.isJsonObject()) continue;
            JsonObject r = element.getAsJsonObject();
            String status = str(r,"status");
            if (status.isBlank()) status = flag(r,"approved") ? "APPROVED" : "UNAPPROVED";
            reviewers.add(person(obj(r,"user"), status));
        }
        String url = connection.server() + repoPath(connection.project(), connection.repo()) + "/pull-requests/" + id + "/overview";
        return new Pull(id, (int) number(data,"version"), str(data,"title"), str(data,"description"),
            str(data,"state"), flag(data,"draft"), person(obj(obj(data,"author"),"user"), "AUTHOR"),
            List.copyOf(reviewers), branch(from), branch(to), str(from,"latestCommit"), str(to,"latestCommit"),
            str(obj(source,"project"),"key"), str(source,"slug"), number(data,"updatedDate"), url,
            commentCount(data), number(data,"createdDate"), number(target,"id"));
    }

    private static int commentCount(JsonObject data) {
        try {
            return Math.max(-1, Integer.parseInt(str(obj(data, "properties"), "commentCount")));
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private static String branch(JsonObject ref) {
        return str(ref,"displayId").isBlank() ? str(ref,"id").replaceFirst("^refs/heads/", "") : str(ref,"displayId");
    }

    static Person person(JsonObject user, String status) {
        String slug = str(user,"slug");
        if (slug.isBlank()) slug = str(user,"name");
        String display = str(user,"displayName");
        return new Person(slug, display.isBlank() ? slug : display, status);
    }

    List<ReviewCommit> commits(Pull pull) throws IOException {
        Map<String,ReviewCommit> result = new LinkedHashMap<>();
        pages(pulls+"/"+pull.id()+"/commits", page -> {
            for (var entry : array(page,"values")) {
                if (!entry.isJsonObject()) throw new IOException("Не удалось прочитать коммит.");
                var commit = entry.getAsJsonObject();
                String id = str(commit,"id");
                var parents = array(commit,"parents");
                String parent = parents.isEmpty() || !parents.get(0).isJsonObject() ? "" : str(parents.get(0).getAsJsonObject(),"id");
                if (!id.matches("[0-9a-fA-F]{40,64}") || (!parent.isEmpty() && !parent.matches("[0-9a-fA-F]{40,64}")))
                    throw new IOException("Неверный идентификатор коммита.");
                result.put(id,new ReviewCommit(id,parent,str(commit,"message"),
                    person(obj(commit,"author"),"").name(),number(commit,"authorTimestamp")));
            }
        });
        if (!result.isEmpty() && !result.containsKey(pull.sourceHash())) throw new IOException(REFRESH);
        return List.copyOf(result.values());
    }

    List<BuildCheck> checks(Pull pull) throws IOException {
        List<BuildCheck> result = new ArrayList<>();
        // Bitbucket 8.19's repository builds endpoint requires an individual build key.
        pages("/rest/build-status/1.0/commits/"+segment(pull.sourceHash()), page -> {
            for (var entry : array(page,"values")) {
                if (!entry.isJsonObject()) continue;
                var b = entry.getAsJsonObject();
                var name = str(b,"name");
                if (name.isBlank()) name = str(b,"key");
                if (!name.isBlank()) result.add(new BuildCheck(name,str(b,"state"),str(b,"url")));
            }
        });
        return List.copyOf(result);
    }

    Changes changes(Pull pull) throws IOException { return changes(pull,null); }

    Changes changes(Pull pull,ReviewCommit commit) throws IOException {
        String path = pulls + "/" + pull.id() + "/changes";
        if (commit!=null) {
            if (commit.parent().isBlank()) throw new IOException("Нет родительского коммита. Выберите все изменения PR.");
            path += "?changeScope=RANGE&sinceId="+segment(commit.parent())+"&untilId="+segment(commit.id());
        }
        Map<String, Change> files = new LinkedHashMap<>();
        String[] refs = new String[2];
        boolean[] truncated = {false};
        pages(path, page -> {
            String from = str(page,"fromHash");
            String to = str(page,"toHash");
            if (refs[0] == null) {
                refs[0] = from;
                refs[1] = to;
            }
            boolean expected = commit==null ? to.equals(pull.sourceHash()) : from.equals(commit.parent()) && to.equals(commit.id());
            if (!from.equals(refs[0]) || !to.equals(refs[1]) || !expected || from.isBlank()) {
                throw new IOException(REFRESH);
            }
            truncated[0] |= flag(page,"truncated");
            for (JsonElement value : array(page,"values")) {
                JsonObject f = value.getAsJsonObject();
                String filename = path(f, "path");
                String old = path(f, "srcPath");
                if (filename.isEmpty()) throw new IOException("Bitbucket вернул файл без пути.");
                String type = "SUBMODULE".equals(str(f,"nodeType")) ? "SUBMODULE" : str(f,"type");
                Change change = new Change(filename, old.isEmpty() ? filename : old, type,
                    str(f, "fromContentId"), str(f, "contentId"));
                files.put(filename, change);
            }
        });
        if (commit!=null && !ReviewData.sameCommits(pull,pull(pull.id()))) throw new IOException(REFRESH);
        return new Changes(refs[0], refs[1], List.copyOf(files.values()), truncated[0], commit!=null);
    }

    List<Note> notes(Pull pull) throws IOException {
        return activity(pull).notes();
    }

    Activity activity(Pull pull) throws IOException {
        ApiThreads threads = new ApiThreads();
        pages(pulls + "/" + pull.id() + "/activities", page -> {
            for (JsonElement event : array(page,"values")) {
                if (event.isJsonObject()) threads.accept(event.getAsJsonObject());
            }
        });
        return threads.result();
    }

    List<Draft> drafts(Pull pull, Person me) throws IOException {
        return drafts(pull,me,0,false);
    }

    private List<Draft> drafts(Pull pull, Person me, long target, boolean deleting) throws IOException {
        if (me==null || me.slug().isBlank()) throw new IOException("Аккаунт Bitbucket не подтверждён.");
        var reader = new ApiDrafts(me,target,deleting);
        pages(pulls+"/"+pull.id()+"/review", page -> {
            for (JsonElement value : array(page,"values")) reader.accept(value);
        });
        return reader.result();
    }

    private List<Draft> verifyDraft(ReviewData data, Draft draft, boolean deleting) throws IOException {
        Person me = data.row().me();
        if (!connection.equals(data.connection()) || !data.draftsAvailable() || me==null || draft==null
            || draft.id()<=0 || draft.version()<0 || !me.slug().equalsIgnoreCase(draft.author())
            || !data.drafts().contains(draft))
            throw new IOException("Не удалось подтвердить принадлежность черновика. Обновите PR.");
        Pull p = data.pull();
        verifyUser(me);
        checkCurrent(p);
        List<Draft> before = drafts(p,me,draft.id(),deleting);
        if (!before.contains(draft))
            throw new IOException("Черновик изменился или больше недоступен. Обновите PR.");
        return before;
    }

    // The write has already been confirmed by /review. A changed PR needs a full refresh, never a retry.
    ReviewData afterDraft(ReviewData data, List<Draft> confirmed) {
        try {
            if (checkCurrent(data.pull()).version()!=data.pull().version()) return null;
        } catch (IOException changed) { return null; }
        return new ReviewData(data.row(),data.changes(),data.notes(),data.events(),confirmed,true);
    }

    List<Draft> updateDraft(ReviewData data, Draft draft, String text) throws IOException {
        if (text==null || text.isBlank()) throw new IOException("Введите текст комментария.");
        if (data.changes().range() || !data.changes().to().equals(data.pull().sourceHash())
            || (draft!=null && draft.anchor()!=null && !data.current(draft.anchor()))) throw new IOException(REFRESH);
        List<Draft> before = verifyDraft(data,draft,false);
        if (draft.text().equals(text)) return before;
        JsonObject body = new JsonObject();
        body.addProperty("version",draft.version());
        body.addProperty("text",text);
        body.addProperty("state","PENDING");
        JsonObject receipt = write(data.pull(),"PUT","/comments/"+draft.id(),body);
        long version = number(receipt,"version");
        if (number(receipt,"id")!=draft.id() || version<=draft.version() || version>Integer.MAX_VALUE
            || !"PENDING".equals(str(receipt,"state")) || !text.equals(str(receipt,"text"))) throw uncertain();
        Draft updated = new Draft(draft.id(),(int)version,draft.author(),text,draft.severity(),
            draft.parentId(),draft.replyTo(),draft.anchor());
        var expected = before.stream().map(d -> d.id()==draft.id() ? updated : d).toList();
        try {
            if (!drafts(data.pull(),data.row().me(),draft.id(),false).equals(expected)) throw uncertain();
            return expected;
        } catch (IOException ex) { throw uncertain(); }
    }

    List<Draft> deleteDraft(ReviewData data, Draft draft) throws IOException {
        List<Draft> before = verifyDraft(data,draft,true);
        Pull p = data.pull();
        Person me = data.row().me();
        // DELETE /review would discard every draft, including those created in the browser.
        writeResult(p,"DELETE","/comments/"+draft.id()+"?version="+draft.version(),null);
        List<Draft> remaining = before.stream().filter(d -> d.id()!=draft.id()).toList();
        try {
            if (!drafts(p,me).equals(remaining)) throw uncertain();
            return remaining;
        } catch (IOException ex) { throw uncertain(); }
    }

    void verifyUser(Person expected) throws IOException {
        Person actual = me();
        if (actual == null || expected == null || expected.slug().isBlank()
            || !actual.slug().equalsIgnoreCase(expected.slug()))
            throw new IOException("Не удалось подтвердить аккаунт Bitbucket.");
    }

    // Bitbucket publishes all pending comments of the current user, including browser drafts.
    void publishReview(ReviewData data, String status) throws IOException {
        if (!connection.equals(data.connection()) || !data.draftsAvailable() || data.drafts().isEmpty())
            throw new IOException("Нет подтверждённых черновиков для этого PR.");
        if (!status.isEmpty() && (!data.canDecide() || !List.of("APPROVED","NEEDS_WORK").contains(status)))
            throw new IOException("Решение недоступно для этого PR или аккаунта.");
        Pull p = data.pull();
        Person me = data.row().me();
        verifyUser(me);
        checkCurrent(p);
        if (!drafts(p,me).equals(data.drafts()))
            throw new IOException("Состав черновиков изменился. Обновите PR и проверьте список перед публикацией.");
        JsonObject body = new JsonObject();
        body.addProperty("lastReviewedCommit",p.sourceHash());
        if (!status.isEmpty()) body.addProperty("participantStatus",status);
        JsonElement receipt = writeResult(p,"PUT","/review",body);
        try {
            if (receipt.isJsonPrimitive() && !receipt.getAsString().equals(String.valueOf(data.drafts().size()))) throw uncertain();
            if (!drafts(p,me).isEmpty()) throw uncertain();
            List<Note> published = notes(p);
            for (Draft draft : data.drafts()) {
                Note parent = draft.parentId()>0 ? find(published,draft.parentId()) : null;
                if (draft.parentId()>0 && parent==null) throw uncertain();
                Note sent = find(parent==null ? published : parent.replies(),draft.id());
                if (sent==null || !sent.text().equals(draft.text()) ||
                    (parent==null && !sameAnchor(draft.anchor(),sent.anchor()))) throw uncertain();
            }
            if (!status.isEmpty() && pull(p.id()).reviewers().stream().noneMatch(r ->
                me.slug().equalsIgnoreCase(r.slug()) && status.equals(r.status()))) throw uncertain();
        } catch (IOException ex) { throw uncertain(); }
    }

    private interface PageReader { void read(JsonObject page) throws IOException; }

    private static void requirePage(JsonObject page) throws IOException {
        if (!page.has("values") || !page.get("values").isJsonArray()) {
            throw new IOException("Не удалось получить список из Bitbucket. Проверьте адрес и права доступа.");
        }
    }

    // Catalog calls return one server page, even if none of its rows match the MCP scope.
    JsonObject catalogPage(String path, int offset) throws IOException {
        JsonObject page = http.get(API + path + (path.contains("?") ? "&" : "?") + "limit=10&start=" + offset);
        requirePage(page);
        if (!http.authenticatedUser().isBlank() && !connection.login().equalsIgnoreCase(http.authenticatedUser()))
            throw new IOException("Аккаунт Bitbucket изменился. Проверьте подключение.");
        int size = array(page, "values").size();
        long next = number(page, "nextPageStart");
        if (flag(page,"truncated") || size > 10 || page.has("size") && number(page,"size") != size ||
            page.has("start") && number(page,"start") != offset ||
            !flag(page,"isLastPage") && (next <= offset || next > Integer.MAX_VALUE))
            throw new IOException("Bitbucket вернул неполный список. Проверьте данные в браузере.");
        return page;
    }

    private void pages(String path, PageReader reader) throws IOException {
        Set<Long> visited = new HashSet<>();
        long start = 0;
        String separator = path.contains("?") ? "&" : "?";
        while (visited.add(start) && visited.size() <= 500) {
            JsonObject page = http.get(path + separator + "limit=50&start=" + start);
            requirePage(page);
            reader.read(page);
            if (flag(page,"isLastPage")) return;
            if (!page.has("nextPageStart")) break;
            start = number(page,"nextPageStart");
            if (start < 0) break;
        }
        throw new IOException("Bitbucket вернул неполный список. Проверьте данные в браузере.");
    }

    Map<Change,AgentDiff> agentDiffs(Pull pull, Changes changes) throws IOException {
        if (changes.range()) return Map.of();
        if (!changes.to().equals(pull.sourceHash())) throw new IOException(REFRESH);
        String patch = http.patch(pulls + "/" + pull.id() + ".diff");
        if (patch.isEmpty()) return Map.of();
        if (!ReviewData.sameCommits(pull,pull(pull.id()))) throw new IOException(REFRESH);
        return AgentDiff.parse(changes.files(),patch);
    }

    FileDiff diff(Pull pull, Changes changes, Change file) throws IOException {
        return diff(pull, changes, file, null, null);
    }

    FileDiff diff(Pull pull, Changes changes, Change file, String localBefore, String localAfter) throws IOException {
        try {
            DIFF_LOADS.acquire();
            try {
                return loadDiff(pull, changes, file, localBefore, localAfter);
            } finally {
                DIFF_LOADS.release();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Запрос отменён.");
        }
    }

    private FileDiff loadDiff(Pull pull, Changes changes, Change file, String localBefore, String localAfter)
        throws IOException, InterruptedException {
        if (!changes.range() && !changes.to().equals(pull.sourceHash())) throw new IOException(REFRESH);
        if ("SUBMODULE".equals(file.type())) throw new IOException("Это подмодуль Git. Откройте его в браузере.");
        String path = pulls + "/" + pull.id() + "/diff/" + filePath(file.path());
        if (!file.oldPath().equals(file.path())) path += "?srcPath=" + encode(file.oldPath());
        if (changes.range()) path += (path.contains("?") ? "&" : "?")+"sinceId="+segment(changes.from())+
            "&untilId="+segment(changes.to())+"&withComments=false";
        JsonObject patch = http.get(path);
        if (!changes.from().equals(str(patch,"fromHash")) || !changes.to().equals(str(patch,"toHash"))) {
            throw new IOException(REFRESH);
        }
        String before = "ADD".equals(file.type()) || "COPY".equals(file.type()) && file.oldPath().equals(file.path())
            ? "" : localBefore;
        String after = "DELETE".equals(file.type()) ? "" : localAfter;
        if (before == null && after == null) {
            try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
                var requests = new ExecutorCompletionService<String>(workers);
                var left = requests.submit(() -> beforeRaw(pull, changes, file));
                var right = requests.submit(() -> sourceRaw(pull, file.path(), changes.to()));
                try {
                    // Fail fast if either side fails, even while the other is still waiting for the server.
                    requests.take().get();
                    before = left.get();
                    after = right.get();
                } catch (ExecutionException ex) {
                    if (ex.getCause() instanceof IOException io) throw io;
                    if (ex.getCause() instanceof RuntimeException error) throw error;
                    if (ex.getCause() instanceof Error error) throw error;
                    throw new IOException("Не удалось получить содержимое файла.", ex.getCause());
                } finally {
                    workers.shutdownNow();
                }
            }
        } else if (before == null) {
            before = beforeRaw(pull, changes, file);
        } else if (after == null) {
            after = sourceRaw(pull, file.path(), changes.to());
        }
        checkText(before);
        checkText(after);
        List<Anchor> anchors = new ArrayList<>();
        JsonArray diffs = array(patch,"diffs");
        boolean truncated = flag(patch,"truncated") || diffs.size() != 1;
        if (diffs.size() == 1) {
            JsonObject diff = diffs.get(0).getAsJsonObject();
            String source = path(diff,"source"), destination = path(diff,"destination");
            if ((!source.isEmpty() && !source.equals(file.oldPath())) ||
                (!destination.isEmpty() && !destination.equals(file.path()))) throw new IOException(REFRESH);
            truncated |= flag(diff,"truncated");
            for (JsonElement part : array(diff,"hunks")) {
                JsonObject hunk = part.getAsJsonObject();
                truncated |= flag(hunk,"truncated");
                for (JsonElement partSegment : array(hunk,"segments")) {
                    JsonObject segment = partSegment.getAsJsonObject();
                    String type = str(segment,"type");
                    truncated |= flag(segment,"truncated");
                    for (JsonElement partLine : array(segment,"lines")) {
                        JsonObject line = partLine.getAsJsonObject();
                        truncated |= flag(line,"truncated");
                        if ("CONTEXT".equals(type) || "REMOVED".equals(type)) {
                            addAnchor(anchors, changes, file, number(line,"source"), "FROM", type);
                        }
                        if ("CONTEXT".equals(type) || "ADDED".equals(type)) {
                            addAnchor(anchors, changes, file, number(line,"destination"), "TO", type);
                        }
                    }
                }
            }
        }
        // A target-branch update may keep the merge base and therefore both patch hashes unchanged.
        if (!ReviewData.sameCommits(pull, pull(pull.id()))) throw new IOException(REFRESH);
        return new FileDiff(file, before, after, truncated ? List.of() : List.copyOf(anchors), truncated);
    }

    private static void addAnchor(List<Anchor> anchors, Changes changes, Change file, long line, String side, String type) {
        if (line > 0 && line <= Integer.MAX_VALUE) {
            anchors.add(new Anchor(file.path(), (int) line, side, type, changes.from(), changes.to(), false));
        }
    }

    private String beforeRaw(Pull pull, Changes changes, Change file) throws IOException {
        return changes.range() ? sourceRaw(pull, file.oldPath(), changes.from()) : raw(repo, file.oldPath(), changes.from());
    }

    private String sourceRaw(Pull pull, String path, String revision) throws IOException {
        if (!pull.sourceRepo().isBlank() && !pull.sourceProject().isBlank()) {
            String source = repoPath(pull.sourceProject(), pull.sourceRepo());
            if (!source.equals(repo)) {
                try {
                    return raw(source, path, revision);
                } catch (ApiHttp.ApiStatusError ex) {
                    if (ex.status != 403 && ex.status != 404) throw ex;
                }
            }
        }
        return raw(repo, path, revision);
    }

    private String raw(String repository, String path, String commit) throws IOException {
        return http.text(API + repository + "/raw/" + filePath(path) + "?at=" + encode(commit), MAX_FILE_BYTES);
    }

    private static void checkText(String text) throws IOException {
        if (text.indexOf(0) >= 0 || text.startsWith("version https://git-lfs.github.com/spec/")) {
            throw new IOException("Двоичный файл или указатель Git LFS. Откройте его в браузере.");
        }
        if (text.length() > MAX_FILE_BYTES) throw new IOException("Файл больше 5 МиБ. Откройте его в браузере.");
    }

    void comment(Pull pull, Changes changes, Anchor anchor, Note parent, String text) throws IOException {
        comment(pull,changes,anchor,parent,text,null);
    }

    List<Draft> saveDraft(ReviewData data, Anchor anchor, Note parent, String text) throws IOException {
        if (!connection.equals(data.connection()) || !data.draftsAvailable() || data.row().me()==null)
            throw new IOException("Черновики недоступны. Проверьте подключение и обновите PR.");
        verifyUser(data.row().me());
        return comment(data.pull(),data.changes(),anchor,parent,text,data.row().me());
    }

    private List<Draft> comment(Pull pull, Changes changes, Anchor anchor, Note parent, String text, Person draftOwner) throws IOException {
        if (text.isBlank()) throw new IOException("Введите текст комментария.");
        if (changes.range() || !changes.to().equals(pull.sourceHash())) throw new IOException(REFRESH);
        JsonObject body = new JsonObject();
        body.addProperty("text", text);
        if (draftOwner!=null) body.addProperty("state","PENDING");
        if (parent != null) {
            if (anchor != null || parent.id() <= 0 || parent.resolved()) throw new IOException("Выберите обсуждение для ответа.");
            JsonObject replyTo = new JsonObject();
            replyTo.addProperty("id", parent.id());
            body.add("parent", replyTo);
        } else if (anchor != null) {
            body.add("anchor", commentAnchor(changes, anchor));
        }
        checkCurrent(pull);
        JsonObject result = write(pull, "POST", "/comments", body);
        long id = number(result, "id");
        JsonObject author = obj(result, "author");
        if (id <= 0 || !matches(connection.login(), str(author,"name"), str(author,"slug"))) throw uncertain();

        if (draftOwner!=null) {
            if (!ApiThreads.pending(result)) throw new IOException(
                "Bitbucket не подтвердил статус черновика. Сообщение могло стать видимым. Проверьте PR перед повтором.");
            List<Draft> pending;
            try { pending = drafts(pull,draftOwner); }
            catch (IOException ex) { throw uncertain(); }
            for (Draft draft : pending) {
                if (draft.id()==id && draft.text().equals(text) && (parent!=null
                    ? draft.parentId()==parent.id() : draft.parentId()==0 && sameAnchor(anchor,draft.anchor()))) return pending;
            }
            throw uncertain();
        }
        if (ApiThreads.pending(result)) throw uncertain();
        List<Note> threads;
        try {
            threads = notes(pull);
        } catch (IOException ex) {
            throw uncertain();
        }
        if (parent != null) {
            Note thread = find(threads, parent.id());
            if (thread == null || find(thread.replies(), id) == null) throw uncertain();
            return null;
        } else {
            for (Note root : threads) {
                if (root.id() == id && sameAnchor(anchor, root.anchor())) return null;
            }
            throw uncertain();
        }
    }

    private static Note find(List<Note> notes, long id) {
        for (Note n : notes) {
            if (n.id() == id) return n;
            Note reply = find(n.replies(), id);
            if (reply != null) return reply;
        }
        return null;
    }

    private static boolean sameAnchor(Anchor expected, Anchor actual) {
        if (expected == null || actual == null) return expected == actual;
        if (expected.line() > 0) return expected.equals(actual);
        return !actual.orphaned() && actual.line() == 0 && expected.path().equals(actual.path())
            && expected.from().equals(actual.from()) && expected.to().equals(actual.to());
    }

    private JsonObject commentAnchor(Changes changes, Anchor a) throws IOException {
        if (a.orphaned() || !a.from().equals(changes.from()) || !a.to().equals(changes.to()) || a.line() < 0)
            throw new IOException(REFRESH);
        Change file = changes.files().stream().filter(c -> c.path().equals(a.path())).findFirst()
            .orElseThrow(() -> new IOException(REFRESH));
        JsonObject anchor = new JsonObject();
        anchor.addProperty("diffType", "EFFECTIVE");
        anchor.addProperty("fromHash", a.from());
        anchor.addProperty("toHash", a.to());
        anchor.addProperty("path", a.path());
        if (!file.oldPath().equals(file.path())) anchor.addProperty("srcPath", file.oldPath());
        if (a.line() > 0) {
            boolean from = "FROM".equals(a.side());
            if ((!from && !"TO".equals(a.side())) ||
                (!"CONTEXT".equals(a.type()) && !(from ? "REMOVED" : "ADDED").equals(a.type()))) {
                throw new IOException("Некорректная привязка к строке. Откройте дифф заново.");
            }
            anchor.addProperty("line", a.line());
            anchor.addProperty("fileType", a.side());
            anchor.addProperty("lineType", a.type());
        }
        return anchor;
    }

    void decision(Pull pull, Person me, String status) throws IOException {
        if (!"APPROVED".equals(status) && !"NEEDS_WORK".equals(status)) throw new IOException("Неизвестный статус ревью.");
        if (me == null || me.slug().isBlank() || me.slug().equalsIgnoreCase(pull.author().slug()) || pull.draft())
            throw new IOException("Решение недоступно для этого PR или аккаунта.");
        verifyUser(me);
        JsonObject body = new JsonObject();
        body.addProperty("status", status);
        body.addProperty("lastReviewedCommit", pull.sourceHash());
        checkCurrent(pull);
        JsonObject participant = write(pull, "PUT", "/participants/" + segment(me.slug()), body);
        String commit = str(participant, "lastReviewedCommit");
        if (!status.equals(str(participant, "status")) ||
            !me.slug().equalsIgnoreCase(str(obj(participant, "user"), "slug")) ||
            (!commit.isBlank() && !commit.equals(pull.sourceHash()))) throw uncertain();
    }

    void resolve(Pull pull, Note root, boolean resolved) throws IOException {
        if (!root.transitionable() || root.id() <= 0 || root.resolved() == resolved)
            throw new IOException("Действие недоступно для этого обсуждения.");
        JsonObject body = new JsonObject();
        body.addProperty("version", root.version());
        body.addProperty("threadResolved", resolved);
        checkCurrent(pull);
        JsonObject result = write(pull, "PUT", "/comments/" + root.id(), body);
        if (number(result, "id") != root.id() || !String.valueOf(resolved).equals(str(result, "threadResolved")))
            throw uncertain();
    }

    private Pull checkCurrent(Pull original) throws IOException {
        Pull fresh = pull(original.id());
        if (!fresh.open() || !ReviewData.sameCommits(original, fresh))
            throw new IOException(REFRESH);
        if (!http.authenticatedUser().isBlank() && !connection.login().equalsIgnoreCase(http.authenticatedUser()) && me() == null)
            throw new IOException("Аккаунт Bitbucket изменился. Проверьте подключение.");
        return fresh;
    }

    // Never replay a mutation on an ambiguous response, even if a subsequent read failed.
    private JsonObject write(Pull pull, String method, String path, JsonObject body) throws IOException {
        JsonElement result = writeResult(pull,method,path,body);
        if (!result.isJsonObject()) throw uncertain();
        return result.getAsJsonObject();
    }

    private JsonElement writeResult(Pull pull, String method, String path, JsonObject body) throws IOException {
        JsonElement result;
        try {
            result = http.response(method, pulls + "/" + pull.id() + path, body);
        } catch (ApiHttp.ApiStatusError ex) {
            if (ex.status < 500) throw ex;
            throw uncertain();
        } catch (IOException ex) {
            throw uncertain();
        }
        try {
            checkCurrent(pull);
        } catch (IOException ex) {
            throw uncertain();
        }
        return result;
    }

    private static IOException uncertain() {
        return new IOException("Не удалось подтвердить результат записи. Обновите PR и проверьте его в Bitbucket перед повтором.");
    }

    static String repoPath(String project, String slug) throws IOException {
        return "/projects/" + segment(project) + "/repos/" + segment(slug);
    }

    private static String filePath(String path) throws IOException {
        List<String> elements = new ArrayList<>();
        for (String part : path.split("/", -1)) elements.add(segment(part));
        return String.join("/", elements);
    }

    static String segment(String value) throws IOException {
        if (value.isEmpty() || value.equals(".") || value.equals("..") || value.contains("/") || value.contains("\\")
            || value.indexOf(0) >= 0) throw new IOException("Недопустимый сегмент адреса Bitbucket.");
        return encode(value);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, UTF_8).replace("+", "%20").replace("%7E", "~");
    }

    static String str(JsonObject object, String key) {
        JsonElement element = object.get(key);
        return element == null || !element.isJsonPrimitive() ? "" : element.getAsString();
    }

    static String path(JsonObject object, String key) {
        JsonObject path = obj(object,key);
        if (path.isEmpty()) return str(object,key);
        if (!str(path,"toString").isEmpty()) return str(path,"toString");
        List<String> components = new ArrayList<>();
        for (JsonElement element : array(path,"components")) {
            if (element.isJsonPrimitive()) components.add(element.getAsString());
        }
        return String.join("/", components);
    }

    static JsonObject obj(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : new JsonObject();
    }

    static JsonArray array(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : new JsonArray();
    }

    static boolean flag(JsonObject object, String key) { return "true".equalsIgnoreCase(str(object,key)); }
    static long number(JsonObject object, String key) {
        try { return Long.parseLong(str(object,key)); }
        catch (NumberFormatException ex) { return 0L; }
    }
}
