package dev.bbreview;

import com.intellij.collaboration.ui.codereview.CodeReviewProgressTreeModelFromDetails;
import com.intellij.collaboration.ui.codereview.changes.CodeReviewChangeListComponentFactory;
import com.intellij.collaboration.ui.codereview.details.model.CodeReviewChangeDetails;
import com.intellij.collaboration.ui.codereview.details.model.CodeReviewChangeListViewModel;
import com.intellij.collaboration.util.ChangesSelection;
import com.intellij.collaboration.util.RefComparisonChange;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.changes.ui.AsyncChangesTree;
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
import com.intellij.openapi.vcs.changes.ui.ChangesGroupingSupport;
import com.intellij.openapi.vcs.changes.ui.VcsTreeModelData;
import com.intellij.vcsUtil.VcsUtil;
import git4idea.GitRevisionNumber;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.CoroutineScopeKt;
import kotlinx.coroutines.channels.BufferOverflow;
import kotlinx.coroutines.flow.*;

import javax.swing.tree.TreeSelectionModel;
import java.awt.EventQueue;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.lang.reflect.Proxy;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

import static kotlinx.coroutines.flow.StateFlowKt.MutableStateFlow;

final class ReviewTree implements CodeReviewChangeListViewModel.WithDetails,
        CodeReviewChangeListViewModel.WithGrouping, Disposable {
    private final Project project;
    private final Runnable preview;
    private final Runnable pin;
    private final BiConsumer<List<Change>, Boolean> mark;
    private final CoroutineScope scope = CommentEditor.uiScope();
    private final MutableStateFlow<Map<RefComparisonChange, CodeReviewChangeDetails>> details = MutableStateFlow(Map.of());
    private final MutableStateFlow<Set<String>> grouping = MutableStateFlow(Set.of(ChangesGroupingSupport.DIRECTORY_GROUPING));
    private final MutableStateFlow<ChangesSelection> selection = MutableStateFlow(null);
    private final MutableSharedFlow<SelectionRequest> requests =
        SharedFlowKt.MutableSharedFlow(0, 1, BufferOverflow.DROP_OLDEST);
    final WithDetails model;
    private final AsyncChangesTree tree;
    // The platform reads the list on a worker thread. Publish one complete immutable snapshot per refresh.
    private volatile List<RefComparisonChange> changes = List.of();
    private final Map<RefComparisonChange, Change> files = new LinkedHashMap<>();
    private final Map<String, RefComparisonChange> byPath = new HashMap<>();
    private Map<Change, Integer> counts = Map.of();
    private Predicate<Change> viewed = f -> false;
    private String pendingPath;
    private int generation;
    private volatile boolean ready;
    private boolean disposed;

    ReviewTree(Project project, Runnable preview, Runnable pin, BiConsumer<List<Change>, Boolean> mark) {
        this.project = project;
        this.preview = preview;
        this.pin = pin;
        this.mark = mark;
        model = withViewedState();
        var progress = new CodeReviewProgressTreeModelFromDetails(scope, model);
        tree = CodeReviewChangeListComponentFactory.INSTANCE.createIn(scope, model, progress, "Нет подходящих файлов");
        tree.getAccessibleContext().setAccessibleName("Изменённые файлы PR");
        tree.setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
        tree.setHorizontalAutoScrollingEnabled(false);
        tree.setDoubleClickHandler(event -> {
            if (selected() == null) return false;
            showDiff();
            return true;
        });
        tree.addMouseMotionListener(new MouseAdapter() {
            @Override public void mouseMoved(MouseEvent e) {
                int row = tree.getClosestRowForLocation(e.getX(), e.getY());
                var bounds = row < 0 ? null : tree.getRowBounds(row);
                Change f = bounds != null && e.getY() >= bounds.y && e.getY() < bounds.y + bounds.height
                    ? file(tree.getPathForRow(row).getLastPathComponent()) : null;
                tree.setToolTipText(f == null ? null : "Путь · " + (f.oldPath().equals(f.path()) || f.oldPath().isBlank()
                    ? "" : f.oldPath() + " → ") + f.path());
            }
        });
    }

    AsyncChangesTree tree() { return tree; }
    boolean ready() { return ready; }
    @Override public Project getProject() { return project; }
    @Override public List<RefComparisonChange> getChanges() { return changes; }
    @Override public StateFlow<Map<RefComparisonChange, CodeReviewChangeDetails>> getDetailsByChange() { return details; }
    @Override public StateFlow<Set<String>> getGrouping() { return grouping; }
    @Override public void setGrouping(Collection<String> keys) { grouping.setValue(Set.copyOf(keys)); }
    @Override public SharedFlow<SelectionRequest> getSelectionRequests() { return requests; }
    @Override public StateFlow<ChangesSelection> getChangesSelection() { return selection; }
    @Override public void updateSelectedChanges(ChangesSelection value) { selection.setValue(value); }
    @Override public void showDiffPreview() { if (selected() != null) preview.run(); }
    @Override public void showDiff() { if (selected() != null) pin.run(); }

    // The native row checkbox is opt-in since 2025.3. Earlier trees show the unread icon
    // and still support marking the selection via the footer and Space.
    private WithDetails withViewedState() {
        for (Class<?> type : CodeReviewChangeListViewModel.class.getDeclaredClasses()) {
            if (!type.getSimpleName().equals("WithViewedState")) continue;
            return (WithDetails) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type, WithGrouping.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("setViewedState")) {
                        setViewedState((Iterable<?>) args[0], (Boolean) args[1]);
                        return null;
                    }
                    if (method.getName().equals("equals")) return proxy == args[0];
                    return PlatformApi.call(method, this, args);
                });
        }
        return this;
    }

    void setViewedState(Iterable<?> targets, boolean read) {
        if (!ready) return;
        // The native checkbox shares the row with the single-click preview handler.
        if (EventQueue.getCurrentEvent() instanceof MouseEvent e && e.getSource() == tree) e.consume();
        List<Change> items = new ArrayList<>();
        for (var target : targets) {
            Change f = files.get(target);
            if (f != null) items.add(f);
        }
        if (!items.isEmpty()) mark.accept(items, read);
    }

    void refreshDetails() {
        var next = new HashMap<RefComparisonChange, CodeReviewChangeDetails>();
        files.forEach((ref, file) -> next.put(ref, new CodeReviewChangeDetails(viewed.test(file), counts.getOrDefault(file, 0))));
        details.setValue(Map.copyOf(next));
    }

    void update(Connection connection, Changes revisions, List<Change> visible, Map<Change, Integer> counts,
                Predicate<Change> viewed, Runnable complete) {
        if (disposed) return;
        int request = ++generation;
        Change previous = selected();
        if (previous != null) pendingPath = previous.path();
        ready = false;
        this.viewed = viewed;
        this.counts = counts;
        files.clear();
        byPath.clear();
        var before = new GitRevisionNumber(revisions.from());
        var after = new GitRevisionNumber(revisions.to());
        for (Change file : visible) {
            String old = file.oldPath().isBlank() ? file.path() : file.oldPath();
            FilePath left = "ADD".equals(file.type()) || "COPY".equals(file.type()) ? null : path(connection.root(), old);
            FilePath right = "DELETE".equals(file.type()) ? null : path(connection.root(), file.path());
            var ref = new RefComparisonChange(before, left, after, right);
            files.put(ref, file);
            byPath.put(file.path(), ref);
        }
        changes = List.copyOf(files.keySet());
        selection.setValue(null);
        refreshDetails();
        tree.requestRefresh(() -> {
            if (disposed || generation != request) return;
            ready = true;
            var target = byPath.get(pendingPath);
            pendingPath = null;
            if (target == null && !changes.isEmpty()) {
                var ordered = VcsTreeModelData.all(tree).userObjects(RefComparisonChange.class);
                if (!ordered.isEmpty()) target = ordered.getFirst();
            }
            if (target == null) tree.clearSelection();
            else tree.setSelectedChanges(List.of(target));
            complete.run();
        });
    }

    static FilePath path(String root, String relative) {
        // A detached review must never resolve paths relative to an unrelated open project.
        if (!root.isBlank() && !relative.contains("\\") && !relative.contains(":")) {
            try {
                Path base = Path.of(root).normalize();
                Path part = Path.of(relative);
                // A drive-relative or root-relative Windows path may have a root without being absolute.
                if (base.isAbsolute() && part.getRoot() == null && part.normalize().equals(part)
                        && !part.startsWith("..") && !part.toString().isBlank())
                    return VcsUtil.getFilePath(base.resolve(part), false);
            } catch (InvalidPathException ignored) {
                // A repository can contain names that are invalid paths on this platform.
            }
        }
        return VcsUtil.getFilePathOnNonLocal(relative, false);
    }

    private Change file(Object node) {
        return ready && node instanceof ChangesBrowserNode<?> n ? files.get(n.getUserObject()) : null;
    }

    Change selected() { return file(tree.getLastSelectedPathComponent()); }

    List<Change> ordered() {
        if (!ready) return List.copyOf(files.values());
        return VcsTreeModelData.all(tree).userObjects(RefComparisonChange.class).stream()
            .map(files::get).filter(Objects::nonNull).toList();
    }

    void select(Change file) {
        if (disposed) return;
        if (!ready) {
            pendingPath = file == null ? null : file.path();
        } else if (file == null) {
            tree.clearSelection();
        } else {
            var ref = byPath.get(file.path());
            if (ref != null) tree.setSelectedChanges(List.of(ref));
        }
    }

    @Override public void dispose() {
        if (disposed) return;
        disposed = true;
        ready = false;
        tree.shutdown();
        CoroutineScopeKt.cancel(scope, (CancellationException)null);
    }
}
