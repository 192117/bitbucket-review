package dev.bbreview;

import com.intellij.dvcs.repo.VcsRepositoryManager;
import com.intellij.icons.AllIcons;
import com.intellij.ide.impl.TrustedProjects;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.collaboration.ui.codereview.list.ReviewListComponentFactory;
import com.intellij.ui.CollectionListModel;
import com.intellij.ui.ColoredListCellRenderer;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.fields.ExtendableTextField;
import com.intellij.util.ui.UIUtil;
import kotlin.Unit;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.CoroutineScopeKt;
import kotlinx.coroutines.flow.FlowKt;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentFactory;
import com.intellij.ui.content.ContentManagerEvent;
import com.intellij.ui.content.ContentManagerListener;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.ui.components.*;
import com.intellij.util.ui.JBFont;
import com.intellij.util.ui.JBUI;
import git4idea.repo.GitRepository;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import java.awt.*;
import java.io.IOException;
import java.util.List;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

import static dev.bbreview.Ui.*;
import static dev.bbreview.ReviewStyle.*;

final class ReviewPanel extends JPanel implements Disposable {
    private static final Key<ReviewPanel> PANEL = Key.create("dev.bbreview.panel");
    private static final String ALL = "Все репозитории";
    final Project project;
    final ToolWindow window;
    private final ComboBox<Object> source = new ComboBox<>();
    private final JPanel picker = new JPanel(new BorderLayout());
    final ReviewEditors editors;
    final AgentReviews agentReviews = new AgentReviews();
    private final CoroutineScope uiScope = CommentEditor.uiScope();
    private final PullList.Filters filters = new PullList.Filters(uiScope);
    private PullList.State state = PullList.State.OPEN;
    private final ExtendableTextField query;
    private final CollectionListModel<Row> listModel = new CollectionListModel<>();
    private final JBList<Row> list = new ReviewListComponentFactory<>(listModel)
        .create(row -> PullList.present(row,scope().size()>1));
    private final Notice status = new Notice();
    private final Map<ReviewDetail,Content> tabs = new LinkedHashMap<>();
    private final ContentManagerListener changeListener = new ContentManagerListener() {
        @Override public void selectionChanged(ContentManagerEvent event) {
            if (!alive()) return;
            Content selected = window.getContentManager().getSelectedContent();
            if (selected == null) return;
            ReviewDetail next = selected.getComponent() instanceof ReviewDetail detail ? detail : null;
            if (next != current) {
                if (read!=null) message("",false);
                cancelRead();
                current = next;
                if (current == null) message(listStatus,listError);
                actions();
            }
        }
    };
    private Content home;
    private final JPanel body = new JPanel(new BorderLayout());
    private final JPanel inbox;
    private List<Connection> connections = List.of();
    private List<Row> rows = List.of();
    private ReviewDetail current;
    private Future<?> read;
    private int generation;
    boolean switchingBranch;
    private boolean changing;
    private boolean disposed;
    private String listStatus = "";
    private boolean listError;
    private boolean listLoaded;

    static final class Notice extends JPanel {
        private final JLabel warning = new JLabel(AllIcons.General.Warning);
        private final JBTextArea message = text("");

        Notice() {
            super(new BorderLayout(px(GAP),0));
            warning.setVerticalAlignment(SwingConstants.TOP);
            add(warning,BorderLayout.WEST);
            add(message);
            setVisible(false);
        }

        void update(String value, boolean warn) {
            warning.setVisible(warn);
            message.setForeground(warn ? WARNING : UIUtil.getContextHelpForeground());
            message.setText(value.length()>360 ? value.substring(0,357)+"…" : value);
            message.setCaretPosition(0);
            message.getAccessibleContext().setAccessibleName(warn ? "Предупреждение" : "Статус загрузки");
            setVisible(!value.isBlank());
            revalidate();
        }
    }

    ReviewPanel(Project project, ToolWindow window) {
        super(new BorderLayout(0, px(GAP)));
        this.project = project;
        this.window = window;
        project.putUserData(PANEL, this);
        editors = new ReviewEditors(project);
        picker.setBorder(JBUI.Borders.empty(GAP,inset(),0,inset()));
        picker.add(source);
        source.getAccessibleContext().setAccessibleName("Репозиторий Bitbucket");
        source.addActionListener(e -> { if (!changing) reloadList(); });
        source.setRenderer(new ColoredListCellRenderer<>() {
            @Override protected void customizeCellRenderer(JList<?> l, Object value, int i, boolean selected, boolean focus) {
                if (value instanceof Connection c) {
                    append(c.project()+"/"+c.repo());
                    append(" · "+c.login()+(i<0 ? "" : " @ "+c.server()),SimpleTextAttributes.GRAYED_ATTRIBUTES);
                    if (c.insecure()) setIcon(AllIcons.General.Warning);
                } else append(Objects.toString(value,""));
            }
        });
        Ui.activate(list, this::openSelection);
        list.getAccessibleContext().setAccessibleName("Список PR");
        JComponent search = new PullList(filters,this).create(uiScope);
        query = Objects.requireNonNull(UIUtil.findComponentOfType(search,ExtendableTextField.class));
        query.getEmptyText().setText("Номер, автор, ветка…");
        query.getAccessibleContext().setAccessibleName("Поиск PR по номеру, автору, заголовку или ветке");
        query.addActionListener(e -> openNumber());
        query.getDocument().addDocumentListener(new DocumentAdapter() {
            @Override protected void textChanged(DocumentEvent e) {
                filter();
                // The platform search submits on Enter. Keep the quick-filter reset in
                // sync with local type-ahead without changing the document in its listener.
                SwingUtilities.invokeLater(() -> {
                    if (alive() && !query.getText().equals(Objects.toString(filters.value().query(),"")))
                        filters.getQueryState().setValue(query.getText());
                });
            }
        });
        var scroll = scroll(list);
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        list.setVisibleRowCount(-1);
        list.addListSelectionListener(event -> {
            Row row=list.getSelectedValue();
            if (row!=null) list.getAccessibleContext().setAccessibleDescription("#"+row.pull().id()+" · "+row.pull().title());
        });
        // ReviewListSearchPanelFactory and ReviewListCellRenderer already provide side insets.
        var top = new JPanel(new BorderLayout());
        top.add(picker,BorderLayout.NORTH);
        top.add(search);
        inbox = box(top,scroll,null);
        FlowKt.launchIn(FlowKt.onEach(filters.getSearchState(), (selection, continuation) -> {
            if (state!=selection.state()) {
                state = selection.state();
                reloadList();
            } else filter();
            return Unit.INSTANCE;
        }),uiScope);
        add(body);
        status.setBorder(JBUI.Borders.empty(0,inset(),GAP,inset()));
        add(status,BorderLayout.SOUTH);
        var bus = project.getMessageBus().connect(this);
        bus.subscribe(GitRepository.GIT_REPO_CHANGE, repo -> mappingChanged());
        bus.subscribe(VcsRepositoryManager.VCS_REPOSITORY_MAPPING_UPDATED, this::mappingChanged);
    }

    void attach(Content content) {
        home = content;
        home.setPreferredFocusableComponent(query);
        window.getContentManager().addContentManagerListener(changeListener);
        configure();
    }

    private void actions() {
        if (window == null || !alive()) return;
        List<AnAction> buttons = new ArrayList<>();
        if (current != null ? current.data.connection().insecure() : scope().stream().anyMatch(Connection::insecure)) {
            buttons.add(DumbAwareAction.create("Проверка SSL отключена. Настройки Bitbucket", AllIcons.General.Warning,
                e -> ReviewWindow.configure(project)));
        }
        buttons.add(read == null
            ? DumbAwareAction.create("Обновить",AllIcons.Actions.Refresh, e -> refresh(current))
            : DumbAwareAction.create("Отменить загрузку",AllIcons.Actions.Cancel, e -> stop()));
        buttons.add(DumbAwareAction.create("Настройки Bitbucket",AllIcons.General.Settings, e -> ReviewWindow.configure(project)));
        window.setTitleActions(buttons);
    }

    private void mappingChanged() {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (!alive()) return;
            if (!Settings.connections(project).equals(connections)) configure();
            else for (var tab : tabs.keySet()) tab.header.updateBranch();
        });
    }

    static void settingsChanged(Project project) {
        if (project == null || project.isDisposed()) return;
        var panel = project.getUserData(PANEL);
        if (panel != null && panel.alive()) panel.configure();
    }

    void configure() {
        if (!alive()) return;
        agentReviews.clear();
        cancelRead();
        if (home != null) {
            var manager = window.getContentManager();
            manager.setSelectedContent(home);
            for (Content tab : List.copyOf(tabs.values())) manager.removeContent(tab,true);
        }
        editors.clear();
        changing = true;
        try {
            var previous = source.getSelectedItem();
            connections = Settings.connections(project);
            source.removeAllItems();
            if (connections.size() > 1) source.addItem(ALL);
            for (Connection c : connections) source.addItem(c);
            if (!connections.isEmpty()) source.setSelectedItem(previous != null && connections.contains(previous) ? previous : connections.getFirst());
            picker.setVisible(connections.size() > 1);
        } finally { changing = false; }
        reloadList();
    }

    private boolean alive() { return !disposed && !project.isDisposed(); }

    boolean active(ReviewDetail detail) { return alive() && tabs.containsKey(detail); }

    // Agent tools operate on the project's existing tool window, never on a global "last PR".
    static ReviewPanel find(Project project) {
        ApplicationManager.getApplication().assertIsDispatchThread();
        if (project.isDisposed() || !TrustedProjects.isTrusted(project)) return null;
        var panel = project.getUserData(PANEL);
        return panel!=null && panel.alive() && panel.home!=null
            && panel.connections.equals(Settings.connections(project)) ? panel : null;
    }

    ReviewDetail selected() {
        if (current==null || !active(current) || read!=null) return null;
        return window.getContentManager().getSelectedContent()==tabs.get(current) ? current : null;
    }

    List<Row> loadedRows() { return List.copyOf(rows); }
    String loadedState() { return state.name(); }
    boolean incompleteList() { return !listLoaded || listError; }

    boolean openLoaded(Row row) {
        if (!alive() || read!=null || switchingBranch || !rows.contains(row) || !Settings.connections(project).contains(row.connection()))
            return false;
        var target = existing(row);
        if (target!=null && target.writing()) return false;
        if (!window.isVisible()) window.show(null);
        load(row,null);
        return true;
    }

    List<Connection> scope() {
        return source.getSelectedItem() instanceof Connection c ? List.of(c) : connections;
    }

    private void display(JComponent view) {
        body.removeAll();
        body.add(view);
        body.revalidate();
        body.repaint();
    }

    void showInbox() {
        if (!alive() || home == null) return;
        window.getContentManager().setSelectedContent(home, false);
        (list.isEmpty() ? query : list).requestFocusInWindow();
    }

    void activate(ReviewDetail detail) {
        if (!active(detail)) return;
        window.getContentManager().setSelectedContent(tabs.get(detail),false);
    }

    void beforeWrite(ReviewDetail detail) {
        if (current==detail) cancelRead();
    }

    void afterWrite(ReviewDetail detail) {
        if (!active(detail)) return;
        if (current==detail) refresh(detail);
        else if (read==null && Settings.connections(project).equals(connections)) load(detail.data.row(),detail);
    }

    void refresh(ReviewDetail detail) {
        if (!Settings.connections(project).equals(connections)) { configure(); return; }
        if (detail != null) {
            if (!active(detail) || detail.writing()) return;
            activate(detail);
            load(detail.data.row(),detail);
        } else reloadList();
    }

    private void showDetail(ReviewData data) {
        var detail = new ReviewDetail(this,data);
        var content = ContentFactory.getInstance().createContent(detail, "#"+data.pull().id(), false);
        content.setCloseable(true);
        content.setDescription(data.connection()+" · #"+data.pull().id()+" · "+data.pull().title());
        tabs.put(detail,content);
        content.setDisposer(() -> {
            tabs.remove(detail);
            detail.detach();
            if (alive()) editors.close(detail.data);
        });
        window.getContentManager().addContent(content);
        activate(detail);
        detail.timeline();
    }

    private ReviewDetail existing(Row row) {
        for (ReviewDetail d : tabs.keySet()) if (d.data.isFor(row)) return d;
        return null;
    }

    private Object lastSource;
    private record Inbox(List<Row> rows, List<String> info) {}

    private void reloadList() {
        cancelRead();
        Connection currentSource = source.getSelectedItem() instanceof Connection value ? value : null;
        source.setToolTipText(currentSource == null ? ALL : currentSource.toString());
        if (home != null) {
            home.setDisplayName(currentSource == null ? (connections.isEmpty() ? "Bitbucket" : ALL) : currentSource.repo());
            home.setDescription(currentSource == null ? "Bitbucket Pull Requests" : currentSource.toString());
        }
        if (!Objects.equals(lastSource,source.getSelectedItem())) {
            agentReviews.clear();
            filters.clearPeople();
            lastSource = source.getSelectedItem();
        }
        actions();
        rows = List.of();
        listStatus = "";
        listLoaded = false;
        listError = false;
        filters.updatePeople(rows);
        listModel.removeAll();
        list.setEmptyText("Загрузка…");
        List<Connection> selected = scope();
        if (selected.isEmpty()) {
            var heading = plain("Bitbucket Review");
            heading.setFont(JBFont.h3().asBold());
            var prompt = text(TrustedProjects.isTrusted(project)
                ? "Свяжите Git-репозиторий с Bitbucket, чтобы просматривать изменения и обсуждения прямо в PyCharm."
                : "Подключение доступно только в доверенном проекте.");
            var setup = box(heading,prompt,TrustedProjects.isTrusted(project)
                ? Ui.action("Связать репозиторий…",() -> ReviewWindow.configure(project)) : null);
            setup.setBorder(JBUI.Borders.empty(SECTION,inset()));
            display(box(setup,null,null));
            message("",false);
            return;
        }
        display(inbox);
        PullList.State requestedState = state;
        loadAsync("", () -> {
            List<Row> all = new ArrayList<>();
            List<String> info = new ArrayList<>();
            for (Connection c : selected) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                try (Bitbucket api = client(c)) {
                    List<Pull> pulls = api.pulls(requestedState.name());
                    Person me = identify(api);
                    if (me == null) info.add(c.repo() + " · аккаунт не подтверждён, личные фильтры недоступны");
                    for (Pull p : pulls) if (requestedState.name().equals(p.state())) all.add(new Row(c, p, me));
                } catch (IOException ex) {
                    info.add(c.repo() + " · " + ex.getMessage());
                }
            }
            all.sort(Comparator.comparingLong((Row r) -> r.pull().updated()).reversed());
            return new Inbox(all,info);
        }, result -> {
            rows = result.rows();
            listLoaded = true;
            filters.updatePeople(rows);
            listError = !result.info().isEmpty();
            listStatus = String.join("\n", result.info());
            filter();
        });
    }

    private void filter() {
        Row selected = list.getSelectedValue();
        String text = query.getText();
        PullList.Search selection = filters.value();
        List<Row> visible = rows.stream().filter(r -> selection.matches(r,text)).toList();
        listModel.replaceAll(visible);
        if (visible.isEmpty() && read==null) {
            var empty = list.getEmptyText();
            if (listError && rows.isEmpty()) {
                empty.setText("Проверьте подключение");
                empty.appendLine("Настройки Bitbucket",SimpleTextAttributes.LINK_ATTRIBUTES,e -> ReviewWindow.configure(project));
            } else if (!text.isBlank() || selection.author()!=null || selection.reviewer()!=null) {
                empty.setText("Нет подходящих PR");
                empty.appendLine("Сбросить поиск и фильтры",SimpleTextAttributes.LINK_ATTRIBUTES,
                    e -> filters.getSearchState().setValue(new PullList.Search(null,state,null,null)));
            } else {
                empty.setText(switch (state) {
                    case OPEN -> "Нет открытых PR";
                    case MERGED -> "Нет влитых PR";
                    case DECLINED -> "Нет отклонённых PR";
                });
                empty.appendLine("Обновить",SimpleTextAttributes.LINK_ATTRIBUTES,e -> reloadList());
            }
        }
        if (selected != null) list.setSelectedValue(selected,true);
        if (!visible.isEmpty() && list.getSelectedIndex() < 0) list.setSelectedIndex(0);
        if (!listError) listStatus = "";
        if (current == null && read == null) message(listStatus, listError);
    }

    private void openNumber() {
        String q = query.getText().strip();
        if (q.matches("#?[1-9][0-9]{0,8}") && list.getModel().getSize() == 0) {
            if (!(source.getSelectedItem() instanceof Connection c)) {
                message("Выберите репозиторий для поиска по номеру.",true); return;
            }
            int id = Integer.parseInt(q.replace("#",""));
            loadAsync("Поиск PR #" + id + "…", () -> {
                try (Bitbucket api = client(c)) {
                    Pull p = api.pull(id);
                    return new Row(c,p,identify(api));
                }
            }, row -> load(row,null));
        } else openSelection();
    }

    private void openSelection() {
        Row row = list.getSelectedValue();
        if (row != null) load(row,null);
        else if (list.getModel().getSize() == 0 && query.getText().strip().matches("#?[1-9][0-9]{0,8}")) openNumber();
    }

    static Bitbucket client(Connection c) throws IOException {
        return new Bitbucket(c,Settings.token(c));
    }

    private static Person identify(Bitbucket api) {
        try { return api.me(); } catch (IOException ex) { return null; }
    }

    record Snapshot(ReviewData data, boolean threadsAvailable, String warning) {}

    static Snapshot loadSnapshot(Bitbucket api, Connection c, int id, boolean includeDrafts) throws IOException {
        Pull p = api.pull(id);
        Person me = identify(api);
        Changes changes = api.changes(p);
        String warning = "";
        boolean threadsAvailable = true;
        Activity activity;
        try { activity = api.activity(p); }
        catch (IOException e) {
            activity = new Activity(List.of(),List.of());
            threadsAvailable = false;
            warning = "Обсуждения недоступны. " + e.getMessage();
        }
        List<Draft> drafts = List.of();
        boolean draftsAvailable = false;
        if (includeDrafts && p.open() && Settings.writeEnabled(c) && me != null) {
            try {
                drafts = api.drafts(p,me);
                draftsAvailable = true;
            } catch (IOException e) {
                warning += " Черновики недоступны. "+e.getMessage();
            }
        }
        Pull latest = api.pull(id);
        if (!ReviewData.sameCommits(p,latest))
            throw new IOException("PR изменился при загрузке. Обновите его ещё раз.");
        return new Snapshot(new ReviewData(new Row(c,latest,me),changes,activity.notes(),activity.events(),drafts,draftsAvailable),
            threadsAvailable,warning);
    }

    private void load(Row requested, ReviewDetail old) {
        if (old == null) {
            ReviewDetail open = existing(requested);
            if (open != null) {
                activate(open);
                // A PR may have been merged or declined while an older tab was open.
                if (!ReviewData.sameCommits(open.data.pull(),requested.pull())) load(requested,open);
                else open.timeline();
                return;
            }
        }
        Connection c = requested.connection();
        int id = requested.pull().id();
        loadAsync("Обновление PR #" + id + "…", () -> {
            try (Bitbucket api = client(c)) {
                return loadSnapshot(api,c,id,true);
            }
        }, result -> {
            ReviewData data = result.data();
            boolean same = old != null && data.sameVersions(old.data) && Objects.equals(old.data.row().me(),data.row().me());
            if (old == null) showDetail(data);
            else if (active(old)) {
                old.update(data);
                editors.refreshTimeline(data,old::newTimeline);
            } else return;
            var loaded = old == null ? existing(data.row()) : old;
            if (loaded != null) loaded.loadExtras(result.threadsAvailable());
            String warning = result.warning();
            if (data.changes().truncated()) warning += " Неполный список файлов. Сверьте с Bitbucket.";
            if (old != null && !same) warning += " Снимок обновлён. Откройте файлы заново.";
            message(warning.strip(),!warning.isBlank());
            rows = rows.stream().map(r -> r.connection().equals(c) && r.pull().id()==id ? data.row() : r)
                .filter(r -> state.name().equals(r.pull().state())).toList();
            filters.updatePeople(rows);
            filter();
        });
    }

    void message(String value, boolean warn) {
        if (current != null) {
            current.message(value,warn);
            return;
        }
        status.update(value,warn);
    }

    boolean loading(int id) { return read!=null && generation==id; }

    <T> int loadAsync(String label, Callable<T> operation, Consumer<T> done) {
        cancelRead();
        if (!TrustedProjects.isTrusted(project)) {
            message("Проект не является доверенным.",true);
            return -1;
        }
        int expected = generation;
        message(label,false);
        read = ApplicationManager.getApplication().executeOnPooledThread(() -> {
            T result = null;
            String error = null;
            try { result = operation.call(); }
            catch (Exception ex) { error = failure(ex); }
            T value = result;
            String problem = error;
            ApplicationManager.getApplication().invokeLater(() -> {
                if (!alive() || expected != generation) return;
                read = null;
                actions();
                message("",false);
                if (problem == null) done.accept(value);
                else message(problem,true);
            });
        });
        actions();
        return expected;
    }

    static String failure(Exception e) {
        if (e instanceof IOException && e.getMessage()!=null) return e.getMessage();
        if (e instanceof InterruptedException || e instanceof CancellationException) return "Загрузка отменена";
        return "Не удалось выполнить операцию (" + e.getClass().getSimpleName() + "). Проверьте подключение.";
    }

    void cancelRead() {
        generation++;
        if (read != null) {
            read.cancel(true);
            if (alive() && current==null && rows.isEmpty()) {
                list.getEmptyText().setText("Загрузка остановлена")
                    .appendLine("Обновить",SimpleTextAttributes.LINK_ATTRIBUTES,e -> reloadList());
            }
        }
        read = null;
        actions();
    }

    private void stop() {
        cancelRead();
        message("Загрузка отменена",false);
    }

    @Override public void dispose() {
        disposed = true;
        agentReviews.clear();
        CoroutineScopeKt.cancel(uiScope,(CancellationException)null);
        cancelRead();
        if (home != null && !project.isDisposed()) window.getContentManager().removeContentManagerListener(changeListener);
        List.copyOf(tabs.keySet()).forEach(ReviewDetail::detach);
        tabs.clear();
        editors.clear();
        if (project.getUserData(PANEL)==this) project.putUserData(PANEL,null);
    }
}
