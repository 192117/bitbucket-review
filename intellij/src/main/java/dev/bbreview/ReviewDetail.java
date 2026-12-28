package dev.bbreview;

import com.intellij.icons.AllIcons;
import com.intellij.ide.BrowserUtil;
import com.intellij.ide.impl.TrustedProjects;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.SystemInfoRt;
import kotlin.Unit;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.ui.SearchTextField;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.*;
import com.intellij.util.ui.JBFont;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import git4idea.config.GitExecutableManager;

import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.util.List;
import java.util.*;
import java.util.function.Consumer;
import java.util.concurrent.Future;

import static dev.bbreview.Ui.*;
import static dev.bbreview.ReviewData.place;
import static dev.bbreview.ReviewStyle.*;

final class ReviewDetail extends JPanel {
    private static final String SEEN = "dev.bbreview.viewed";
    final ReviewPanel owner;
    ReviewData data;
    private final PropertiesComponent store;
    private final Set<String> seen = new LinkedHashSet<>();
    private final List<Runnable> listeners = new ArrayList<>();
    final ReviewHeader header;
    final ReviewCheckout checkout;
    private volatile ReviewData comparison;
    private Future<?> extras;
    private boolean threadsAvailable;
    private List<ReviewCommit> commits;
    private List<BuildCheck> checks;
    private final ActionLink combined = link("Общий дифф", this::openCombined);
    private final JLabel commitMode = plain("Отдельный коммит · только просмотр");
    private final JLabel progress = plain("");
    private final ActionLink history = link("Обсуждения и события",this::timeline);
    private final SearchTextField search = searchBox("Найти файл…", this::tree);
    final ReviewTree files;
    private final JBCheckBox viewed = new JBCheckBox("Просмотрено");
    private final JButton fileNote = icon(AllIcons.General.Balloon,"Комментарий к файлу",this::commentFile);
    private final JButton compose = icon(AllIcons.General.Balloon,"Комментарий к PR",() -> comment(null));
    private final JButton decide = Ui.action("Ревью…",this::decision);
    private final JLabel mode = plain("");
    private final ActionLink access = Ui.link("Настроить…",this::accessSettings);
    private final ReviewPanel.Notice notice = new ReviewPanel.Notice();
    private volatile DiffCache diffs;
    private int loading = -1;
    private Change loadingFile;
    private boolean pinOnOpen;
    private List<Change> visible = List.of();
    private Map<Change,Integer> counts = Map.of();
    private volatile boolean detached;
    private boolean refreshRequired;
    private boolean writing;
    private final JPanel input = new JPanel(new BorderLayout());
    final Map<CommentEditor.Target,String> unsent = new HashMap<>();
    private Note focusAfterRefresh;

    private void accessSettings() { ReviewWindow.configure(owner.project); }

    ReviewDetail(ReviewPanel owner, ReviewData data) {
        super(new BorderLayout(0,px(GAP)));
        this.owner = owner;
        this.data = data;
        store = PropertiesComponent.getInstance(owner.project);
        reloadMarks();
        setBorder(JBUI.Borders.empty(GAP,inset()));
        checkout = new ReviewCheckout(this);
        header = new ReviewHeader(this,history);
        files = new ReviewTree(owner.project,() -> openSelected(false),() -> openSelected(true),this::mark);
        combined.setIcon(AllIcons.Actions.Diff);
        combined.setToolTipText("Открыть все файлы из дерева в одной вкладке и перейти к выбранному");
        if (!ReviewCombined.supported()) {
            combined.setText("Открыть файл");
            combined.setToolTipText("Открыть дифф выбранного файла. Для общего диффа обновите PyCharm до 2025.1.1 или новее.");
        }
        commitMode.setForeground(UIUtil.getContextHelpForeground());
        commitMode.setToolTipText("Изменения относительно первого родителя. Для комментария к строке выберите все коммиты.");
        var web = icon(AllIcons.General.Web,"Открыть PR в Bitbucket",this::browse);
        var back = link("← К списку PR",owner::showInbox);
        back.setToolTipText("Вернуться к списку, сохранив фильтры и вкладку PR");
        back.getAccessibleContext().setAccessibleName("К списку PR");
        var refresh = icon(AllIcons.Actions.Refresh,"Обновить PR",() -> owner.refresh(this));
        var nav = bar(back,null,row(refresh,web));
        add(box(nav,header.top,commitMode),BorderLayout.NORTH);

        bindNavigation();
        var find = icon(AllIcons.Actions.Search,"Поиск по пути файла",() -> toggleSearch(!search.isVisible()));
        search.setVisible(false);
        var collapse = icon(AllIcons.Actions.Collapseall,"Свернуть или развернуть папки",this::collapseOrExpand);
        var tools = row(find,collapse,fileNote);
        var title = plain("Файлы");
        title.setFont(JBFont.label().asBold());
        progress.setForeground(UIUtil.getContextHelpForeground());
        search.getTextEditor().getAccessibleContext().setAccessibleName("Поиск по пути файла");
        var heading = box(bar(title,progress,tools),null,search);
        var scroll = scroll(files.tree());
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        add(box(heading,scroll,null));

        viewed.addActionListener(e -> mark());
        viewed.setToolTipText("Отметить выбранный файл или снять отметку (пробел)");
        access.setToolTipText("Настроить доступ к комментариям и ревью");
        mode.setForeground(UIUtil.getContextHelpForeground());
        var controls = bar(null,mode,row(access,compose,decide));
        var footer = box(bar(null,viewed,combined),header.statuses(),controls);
        footer.setBorder(JBUI.Borders.emptyTop(RELATED));
        input.setVisible(false);
        add(box(notice,footer,input), BorderLayout.SOUTH);
        update(data);
    }

    private void bindNavigation() {
        files.tree().addTreeSelectionListener(e -> selection());
        files.tree().addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                if (e.isConsumed() || !SwingUtilities.isLeftMouseButton(e) || e.isControlDown() || e.isMetaDown() || e.isShiftDown()) return;
                int row = files.tree().getClosestRowForLocation(e.getX(),e.getY());
                Rectangle bounds = row<0 ? null : files.tree().getRowBounds(row);
                if (bounds==null || e.getY()>=bounds.y+bounds.height || !files.tree().isRowSelected(row) || files.selected()==null) return;
                if (e.getClickCount()==1) openSelected(false);
            }
        });
        bind(files.tree(),KeyStroke.getKeyStroke(KeyEvent.VK_ENTER,InputEvent.SHIFT_DOWN_MASK),"pin",() -> openSelected(true));
        bind(files.tree(),KeyStroke.getKeyStroke(KeyEvent.VK_SPACE,0),"seen",this::mark);
        int menuKey = SystemInfoRt.isMac ? InputEvent.META_DOWN_MASK : InputEvent.CTRL_DOWN_MASK;
        bind(files.tree(),KeyStroke.getKeyStroke(KeyEvent.VK_F,menuKey),"find",() -> toggleSearch(true));
        bind(search.getTextEditor(),KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE,0),"hide",() -> toggleSearch(false));
        search.getTextEditor().addActionListener(e -> openSelected(false));
    }

    private static void bind(JComponent component, KeyStroke key, String name, Runnable fn) {
        component.getInputMap().put(key,name);
        component.getActionMap().put(name,new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { fn.run(); }
        });
    }

    private void collapseOrExpand() {
        boolean expanded = false;
        for (int i=0;i<files.tree().getRowCount();i++) if (files.tree().isExpanded(i)) { expanded=true; break; }
        if (expanded) {
            for (int i=files.tree().getRowCount()-1;i>=0;i--) files.tree().collapseRow(i);
        } else {
            for (int i=0;i<files.tree().getRowCount();i++) files.tree().expandRow(i);
        }
    }

    private void toggleSearch(boolean on) {
        if (!on) search.setText("");
        search.setVisible(on);
        revalidate();
        (on ? search.getTextEditor() : files.tree()).requestFocusInWindow();
    }

    private void reloadMarks() {
        seen.clear();
        List<String> saved = store.getList(SEEN);
        if (saved != null) seen.addAll(saved);
    }

    void update(ReviewData next) {
        refreshRequired = false;
        threadsAvailable = true;
        commits = null;
        checks = null;
        closeInput();
        if (!Objects.equals(data.row().me(),next.row().me())) unsent.clear();
        if (extras!=null) extras.cancel(true);
        if (comparison!=null && (!comparison.sameVersions(next) || !Objects.equals(comparison.row().me(),next.row().me())))
            owner.editors.closeCombined(data);
        if (diffs==null || !data.sameVersions(next) || !Objects.equals(data.row().me(),next.row().me()))
            diffs = new DiffCache();
        comparison = data = next;
        header.update(next.pull());
        commitMode.setVisible(false);
        reloadMarks();
        history.setText("Обсуждения и события"+(data.notes().isEmpty() ? "" : " · "+data.notes().size()));
        history.setToolTipText("Описание, события и обсуждения PR #"+data.pull().id());
        counts = new HashMap<>();
        for (Note n : data.notes()) {
            Change f = data.file(n.anchor());
            if (f!=null && !n.resolved() && data.current(n.anchor())) counts.merge(f,1,Integer::sum);
        }
        refreshActions();
        tree();
        List.copyOf(listeners).forEach(Runnable::run);
    }

    // Null means the optional endpoint is still loading or unavailable. A successful empty list is distinct.
    List<ReviewCommit> commits() { return commits; }
    List<BuildCheck> checks() { return checks; }
    boolean threadsAvailable() { return threadsAvailable; }

    void setCommits(List<ReviewCommit> items) {
        commits = List.copyOf(items);
        header.setCommits(commits);
    }

    void setChecks(List<BuildCheck> items) {
        checks = List.copyOf(items);
        header.setChecks(checks);
    }

    void loadExtras(boolean threadsAvailable) {
        this.threadsAvailable = threadsAvailable;
        var snapshot = data;
        var app = ApplicationManager.getApplication();
        extras = app.executeOnPooledThread(() -> {
            try (Bitbucket api = ReviewPanel.client(snapshot.connection())) {
                try {
                    var history = api.commits(snapshot.pull());
                    app.invokeLater(() -> { if (!detached && data.row()==snapshot.row()) setCommits(history); });
                } catch (IOException ignored) { /* Commit access is optional. */ }
                if (Thread.currentThread().isInterrupted() || detached) return;
                var checks = api.checks(snapshot.pull());
                app.invokeLater(() -> { if (!detached && data.row()==snapshot.row()) setChecks(checks); });
            } catch (IOException ignored) { /* No build status provider or permission. */ }
        });
    }

    void chooseCommit(ReviewCommit commit) {
        if (detached || writing) return;
        if (commit==null) {
            owner.cancelRead();
            showComparison(null,data.changes());
            return;
        }
        var snapshot = data;
        owner.activate(this);
        owner.loadAsync("Изменения "+ReviewData.shortHash(commit.id())+"…",() -> {
            try (var api=ReviewPanel.client(snapshot.connection())) {
                return api.changes(snapshot.pull(),commit);
            }
        }, changes -> {
            if (owner.active(this) && snapshot==data) showComparison(commit,changes);
        });
    }

    void showComparison(ReviewCommit commit,Changes changes) {
        comparison = commit==null ? data : new ReviewData(data.row(),changes,List.of());
        header.setCommit(commit);
        commitMode.setVisible(commit!=null);
        refreshActions();
        tree();
        List.copyOf(listeners).forEach(Runnable::run);
        message(changes.truncated() ? "Список изменений неполный." : "",changes.truncated());
    }

    boolean writable() {
        return !detached && !refreshRequired && data.pull().open() && Settings.writeEnabled(data.connection());
    }

    void requireRefresh() {
        refreshRequired = true;
        refreshActions();
        selection();
        message("Обновите PR и проверьте результат перед следующей отправкой.",true);
    }

    private void refreshActions() {
        Pull p = data.pull();
        boolean pending = !data.drafts().isEmpty();
        access.setVisible(p.open() && !refreshRequired && !Settings.writeEnabled(data.connection()));
        decide.setText(pending ? "Черновики · "+data.drafts().size() : "Ревью…");
        decide.setToolTipText(pending ? "Просмотреть черновики и опубликовать ревью" : "Одобрить или запросить правки");
        compose.setVisible(writable());
        fileNote.setVisible(writable() && !comparison.changes().range());
        decide.setVisible(!comparison.changes().range() && writable() && (pending || data.canDecide()));
        mode.setText(!p.open() ? "PR закрыт" : refreshRequired ? "Обновите PR" : !writable() ? "Только просмотр" : data.connection().login());
        mode.setIcon(!writable() ? AllIcons.Diff.Lock : null);
        mode.setToolTipText(!p.open() ? "Закрытый PR доступен только для чтения" :
            refreshRequired ? "Обновите PR и проверьте результат последней отправки" :
            !writable() ? "Запись включается в настройках аккаунта Bitbucket" :
            data.row().me()==null ? "Аккаунт не подтверждён. Решения недоступны." : data.connection().toString());
    }

    void message(String value, boolean warn) {
        notice.update(value,warn);
    }

    private void tree() {
        String q = search.getText().strip().toLowerCase(Locale.ROOT);
        visible = comparison.changes().files().stream()
            .filter(f -> f.path().toLowerCase(Locale.ROOT).contains(q) || f.oldPath().toLowerCase(Locale.ROOT).contains(q))
            .toList();
        var changes = comparison.changes();
        var empty = files.tree().getEmptyText();
        if (q.isEmpty()) empty.setText("Нет изменённых файлов");
        else {
            empty.setText("Файлы не найдены");
            empty.appendLine("Сбросить поиск",SimpleTextAttributes.LINK_ATTRIBUTES,e -> toggleSearch(false));
        }
        files.update(data.connection(),changes,visible,changes.range() ? Map.of() : counts,this::viewed,() -> {
            visible = files.ordered();
            selection();
            owner.editors.refreshCombined(comparison,visible,files.selected(),
                writable() && !changes.range(),combinedSource(comparison));
        });
        combined.setEnabled(!visible.isEmpty());
        progress();
        selection();
    }

    Set<String> viewedKeys() { return Set.copyOf(seen); }
    private boolean viewed(Change f) { return seen.contains(comparison.markKey(f)); }

    private void selection() {
        Change file = files.selected();
        viewed.setEnabled(file!=null);
        viewed.setSelected(file!=null && viewed(file));
        fileNote.setEnabled(file!=null);
    }

    private void progress() {
        int total = comparison.changes().files().size();
        boolean filtered = !search.getText().isBlank();
        int count = filtered ? visible.size() : total-remaining();
        String label = (filtered ? "Найдено " : "Просмотрено ")+count+" из "+total+
            (comparison.changes().truncated() ? " · список неполный" : "");
        progress.setIcon(filtered ? AllIcons.Actions.Search : AllIcons.Actions.Show);
        progress.setText(count+"/"+total+(comparison.changes().truncated() ? "+" : ""));
        progress.setToolTipText(label);
        progress.getAccessibleContext().setAccessibleName(label);
    }

    private int remaining() {
        return (int)comparison.changes().files().stream().filter(c -> !viewed(c)).count();
    }

    private void mark() {
        Change file=files.selected();
        if (file==null) return;
        mark(List.of(file),!viewed(file));
    }

    private void mark(List<Change> selected,boolean read) {
        reloadMarks();
        for (Change file : selected) {
            String id = comparison.markKey(file);
            if (read) seen.add(id);
            else seen.remove(id);
        }
        while (seen.size()>3000) seen.remove(seen.iterator().next());
        store.setList(SEEN,List.copyOf(seen));
        files.refreshDetails();
        List.copyOf(listeners).forEach(Runnable::run);
        selection();
        progress();
    }

    void browse() { BrowserUtil.browse(data.pull().url(), owner.project); }
    void timeline() { timeline(null); }

    JComponent newTimeline() {
        Note focus = focusAfterRefresh;
        focusAfterRefresh = null;
        return new ReviewTimeline(this, focus);
    }

    private void timeline(Note focus) {
        if (owner.active(this)) owner.editors.timeline(data,() -> new ReviewTimeline(this,focus));
    }

    boolean fullReview() {
        return !detached && !writing && !refreshRequired && comparison==data && !data.changes().range();
    }

    private boolean canNavigate() {
        return fullReview() && !owner.switchingBranch && owner.selected()==this;
    }

    boolean openFile(Change file) {
        if (!canNavigate() || !data.changes().files().contains(file)) return false;
        revealFile(file,null,true);
        return true;
    }

    boolean openThread(Note root) {
        if (!canNavigate() || !threadsAvailable || !data.notes().contains(root)) return false;
        timeline(root);
        return true;
    }

    boolean markViewed(Change file, boolean read) {
        if (!canNavigate() || !data.changes().files().contains(file)) return false;
        mark(List.of(file),read);
        return true;
    }

    boolean requestCheckout() {
        if (!canNavigate() || !checkout.canCheckout()) return false;
        checkout.request(null);
        return true;
    }

    void jump(Note note) {
        if (!owner.active(this) || !data.current(note.anchor())) return;
        if (comparison.changes().range()) chooseCommit(null);
        Change file = data.file(note.anchor());
        if (file!=null) revealFile(file,note.anchor(),false);
    }

    private void revealFile(Change file, Anchor focus, boolean pin) {
        if (!visible.contains(file)) search.setText("");
        files.select(file);
        open(file,focus,pin);
    }

    private void commentFile() {
        Change f = files.selected();
        if (!comparison.changes().range() && f!=null) comment(new Anchor(f.path(),0,"","",data.changes().from(),data.changes().to(),false));
    }

    private void openSelected(boolean pin) {
        Change f=files.selected();
        if (f!=null) open(f,null,pin);
    }

    private DiffCache cacheFor(ReviewData snapshot) throws IOException {
        var cache = diffs;
        if (detached || !snapshot.sameVersions(comparison) || !TrustedProjects.isTrusted(owner.project)
            || !Settings.connections(owner.project).contains(snapshot.connection()))
            throw new IOException("Подключение изменилось. Обновите PR.");
        return cache;
    }

    FileDiff loadDiff(ReviewData snapshot, Change f) throws IOException, InterruptedException {
        return cacheFor(snapshot).load(snapshot.changes(),f,() -> readDiff(snapshot,f));
    }

    AgentDiff loadAgentDiff(ReviewData snapshot, Change f) throws IOException, InterruptedException {
        return cacheFor(snapshot).agent(snapshot.changes(),f,() -> {
            try (var api = ReviewPanel.client(snapshot.connection())) {
                return api.agentDiffs(snapshot.pull(),snapshot.changes());
            }
        },() -> readDiff(snapshot,f));
    }

    private FileDiff readDiff(ReviewData snapshot, Change f) throws IOException, InterruptedException {
        Connection c=snapshot.connection();
        String git = c.root().isBlank() ? "" : GitExecutableManager.getInstance().getPathToGit(owner.project);
        String before = GitBlob.read(git,c.root(),f.beforeId(),Bitbucket.MAX_FILE_BYTES);
        String after = GitBlob.read(git,c.root(),f.afterId(),Bitbucket.MAX_FILE_BYTES);
        try (Bitbucket api=ReviewPanel.client(c)) {
            return api.diff(snapshot.pull(),snapshot.changes(),f,before,after);
        }
    }

    private ReviewCombined.Source combinedSource(ReviewData snapshot) {
        return new ReviewCombined.Source() {
            @Override public FileDiff load(Change change) throws IOException,InterruptedException {
                if (detached || !snapshot.sameVersions(comparison) || !TrustedProjects.isTrusted(owner.project))
                    throw new IOException("Откройте актуальную версию PR.");
                return loadDiff(snapshot,change);
            }
            @Override public ReviewDiff.Actions actions(Change change) { return diffActions(snapshot,change); }
            @Override public void selected(Change change) {
                if (snapshot.sameVersions(comparison) && visible.contains(change) && !change.equals(files.selected())
                    && owner.editors.combinedSelected(comparison)) files.select(change);
            }
            @Override public void unavailable() {
                if (owner.active(ReviewDetail.this) && snapshot.sameVersions(comparison))
                    message("Не удалось открыть общий дифф. Повторите попытку или откройте файл двойным щелчком.",true);
            }
        };
    }

    private void cancelPreview() {
        if (owner.loading(loading)) {
            owner.cancelRead();
            message("",false);
        }
    }

    private void openCombined() {
        if (visible.isEmpty() || !owner.active(this)) return;
        owner.activate(this);
        cancelPreview();
        var selected = files.selected();
        if (selected==null || !visible.contains(selected)) {
            selected = visible.getFirst();
            files.select(selected);
        }
        if (ReviewCombined.supported()) {
            owner.editors.combined(comparison,visible,selected,writable() && !comparison.changes().range(),
                combinedSource(comparison));
        } else {
            open(selected,null,true);
        }
    }

    private void open(Change f, Anchor focus, boolean pin) {
        if (!owner.active(this)) return;
        owner.activate(this);
        ReviewData snapshot=comparison;
        boolean write = writable() && !snapshot.changes().range();
        if (!pin && focus==null && visible.contains(f) && owner.editors.combinedSelected(snapshot)) {
            cancelPreview();
            owner.editors.refreshCombined(snapshot,visible,f,write,combinedSource(snapshot));
            return;
        }
        // The second click pins the first click's request, including while it is still loading.
        if (focus==null && f.equals(loadingFile) && owner.loading(loading)) {
            pinOnOpen |= pin;
            return;
        }
        if (focus==null && owner.editors.reveal(snapshot,f,pin,write)) {
            cancelPreview();
            return;
        }
        loadingFile = focus==null ? f : null;
        pinOnOpen = pin;
        String title = "#"+data.pull().id()+(snapshot.changes().range() ? " · "+ReviewData.shortHash(snapshot.changes().to()) : "");
        var actions = diffActions(snapshot,f);
        loading = owner.loadAsync("Загрузка "+f.path()+"…", () -> {
            var diff = loadDiff(snapshot,f);
            return ReviewDiff.request(owner.project,title,diff,snapshot.forFile(f),focus,write,actions);
        }, request -> {
            if (!actions.active() || comparison.changes()!=snapshot.changes()) return;
            boolean truncated = request.getUserData(ReviewDiff.SESSION).truncated();
            owner.message(truncated ? "Сервер вернул неполный патч. Комментарии к строкам отключены." : "",truncated);
            owner.editors.diff(comparison,f,request,pinOnOpen);
        });
    }

    private ReviewDiff.Actions diffActions(ReviewData snapshot,Change f) {
        return new ReviewDiff.Actions() {
                @Override public ReviewData data() { return comparison; }
                @Override public void edit(Runnable open) { if (active()) checkout.request(open); }
                @Override public void deleteDraft(Draft draft) {
                    if (active() && !snapshot.changes().range()) ReviewDetail.this.deleteDraft(draft);
                }
                @Override public boolean active() { return !detached && owner.active(ReviewDetail.this) && snapshot.sameVersions(comparison) && Objects.equals(snapshot.row().me(),data.row().me()); }
                @Override public JComponent compose(Anchor a, Note n, Runnable close) {
                    return active() && !snapshot.changes().range() && canSend() ? new CommentEditor(ReviewDetail.this,a,n,close) : null;
                }
                @Override public void resolve(Note n) { if (active()) ReviewDetail.this.resolve(n); }
                @Override public boolean pendingReply(Note n) { return data.pendingReply(n); }
                @Override public void open(Note n) {
                    if (active()) timeline(n);
                }
                @Override public String position() {
                    List<Change> choices = visible.contains(f) ? visible : comparison.changes().files();
                    int index = choices.indexOf(f);
                    return index<0 ? "" : (index+1)+" / "+choices.size();
                }
                @Override public boolean viewed() { return ReviewDetail.this.viewed(f); }
                @Override public void toggleViewed() {
                    if (!active()) return;
                    if (!visible.contains(f)) search.setText("");
                    files.select(f);
                    mark(List.of(f),!viewed());
                }
                @Override public void adjacent(int delta) {
                    if (!active()) return;
                    List<Change> choices = visible.contains(f) ? visible : comparison.changes().files();
                    if (choices.size() < 2) return;
                    int i = Math.floorMod(choices.indexOf(f)+delta,choices.size());
                    Change next = choices.get(i);
                    if (!visible.contains(next)) search.setText("");
                    files.select(next);
                    ReviewDetail.this.open(next,null,false);
                }
                @Override public Runnable observe(Consumer<List<Note>> callback) {
                    Runnable update = () -> callback.accept(active() ? comparison.forFile(f) : List.of());
                    update.run();
                    if (!active()) return () -> {};
                    listeners.add(update);
                    return () -> listeners.remove(update);
                }
        };
    }

    void detach() {
        detached=true;
        diffs=new DiffCache();
        if (extras!=null) extras.cancel(true);
        header.dispose();
        files.dispose();
        closeInput();
        unsent.clear();
        List.copyOf(listeners).forEach(Runnable::run);
        listeners.clear();
    }

    void comment(Anchor a) {
        if (!canSend()) return;
        closeInput();
        var editor = new CommentEditor(this,a,null,this::closeInput);
        input.add(editor);
        input.setVisible(true);
        revalidate();
        SwingUtilities.invokeLater(editor::requestFocusInWindow);
    }

    private void closeInput() {
        if (input.getComponentCount()==0) return;
        Disposer.dispose((CommentEditor)input.getComponent(0));
        input.removeAll();
        input.setVisible(false);
        revalidate();
    }

    // Private writes return the verified /review list. Public writes need a full refresh.
    interface Mutation { List<Draft> run(Bitbucket api, ReviewData snapshot) throws IOException; }

    boolean writing() { return writing; }

    private boolean canWrite(ReviewData snapshot) {
        return data==snapshot && owner.active(this) && writable() && TrustedProjects.isTrusted(owner.project)
            && Settings.connections(owner.project).contains(snapshot.connection());
    }

    // One write at a time per PR. Never retry a write with an uncertain result.
    CompletableFuture<Unit> submit(ReviewData snapshot, Note focus, Mutation action) {
        if (writing || !canWrite(snapshot))
            return CompletableFuture.failedFuture(new IOException(writing ? "Дождитесь окончания отправки." :
                "Изменился PR или подключение. Обновите PR и проверьте результат."));
        writing = true;
        owner.beforeWrite(this);
        var done = new CompletableFuture<Unit>();
        var app = ApplicationManager.getApplication();
        app.executeOnPooledThread(() -> {
            String error = null;
            ReviewData updated = null;
            try (Bitbucket api = ReviewPanel.client(snapshot.connection())) {
                var drafts = action.run(api,snapshot);
                if (drafts!=null) updated = api.afterDraft(snapshot,drafts);
            } catch (Exception ex) { error = ReviewPanel.failure(ex); }
            String problem = error;
            var next = updated;
            app.invokeLater(() -> {
                writing = false;
                boolean current = canWrite(snapshot);
                if (problem==null && next!=null && current) {
                    data = next;
                    if (comparison==snapshot) comparison = next;
                    owner.editors.draftsUpdated(snapshot,next);
                    refreshActions();
                    done.complete(Unit.INSTANCE);
                    focusAfterRefresh = focus;
                    owner.editors.refreshTimeline(next,this::newTimeline);
                    List.copyOf(listeners).forEach(Runnable::run);
                    return;
                }
                if (owner.active(this) && data==snapshot) requireRefresh();
                if (problem!=null) {
                    done.completeExceptionally(new IOException(problem));
                    return;
                }
                done.complete(Unit.INSTANCE);
                if (current) {
                    focusAfterRefresh = focus;
                    owner.afterWrite(this);
                }
            }, ModalityState.any());
        });
        return done;
    }

    void deleteDraft(Draft draft) {
        if (!canSend() || !data.drafts().contains(draft)) return;
        Note focus = data.notes().stream().filter(n -> n.id()==draft.parentId()).findFirst().orElse(null);
        submit(data,focus,(api,s) -> api.deleteDraft(s,draft)).whenComplete((done,error) -> {
            if (error!=null && owner.active(this)) com.intellij.openapi.ui.Messages.showErrorDialog(
                owner.project,error.getMessage(),"Не удалось подтвердить удаление");
        });
    }

    void resolve(Note n) {
        if (n==null || !n.transitionable() || data.pendingReply(n) || !canSend()) return;
        resolutionDialog(n).show();
    }

    PublishDialog resolutionDialog(Note n) {
        String title = n.resolved() ? "Открыть обсуждение" : "Решить обсуждение";
        return new PublishDialog(this,title,n.author()+" · "+place(n.anchor())+"\n"+n.text()+
            "\n\nИзменение сразу увидят участники PR. Статус ревьюера сохранится.",n,
            (api,s,text) -> { api.resolve(s.pull(),n,!n.resolved()); return null; });
    }

    private static String decisionLabel(String code) {
        return code.equals("APPROVED") ? "Одобрить (Approve)" : "Запросить правки (Needs work)";
    }

    PublishDialog decisionDialog(String code) {
        return new PublishDialog(this,decisionLabel(code),"Осталось просмотреть файлов: "+remaining()+
            (comparison.changes().truncated() ? " · список неполный" : ""),null,
            (api,s,text) -> { api.decision(s.pull(),s.row().me(),code); return null; });
    }

    void decision() {
        if (!canSend()) return;
        if (!data.drafts().isEmpty()) {
            new PublishDialog(this).show();
            return;
        }
        if (!data.canDecide()) return;
        JPopupMenu menu = new JPopupMenu();
        for (String code : List.of("APPROVED","NEEDS_WORK")) {
            var item = new JMenuItem(decisionLabel(code));
            item.addActionListener(e -> {
                if (canSend() && data.canDecide() && data.drafts().isEmpty())
                    decisionDialog(code).show();
            });
            menu.add(item);
        }
        menu.show(decide,0,decide.getHeight());
    }

    private boolean canSend() {
        if (refreshRequired && owner.active(this)) {
            owner.window.activate(() -> { owner.activate(this); requireRefresh(); });
            return false;
        }
        return !writing && writable() && owner.active(this);
    }
}
