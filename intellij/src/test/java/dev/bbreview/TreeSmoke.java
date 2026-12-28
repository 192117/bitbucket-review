package dev.bbreview;

import com.intellij.collaboration.ui.codereview.CodeReviewProgressRenderer;
import com.intellij.collaboration.ui.codereview.details.model.CodeReviewChangeListViewModel;
import com.intellij.collaboration.util.RefComparisonChange;
import com.intellij.collaboration.util.RefComparisonChangeKt;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.FileStatus;
import com.intellij.openapi.vcs.changes.ui.ChangesGroupingSupport;
import com.intellij.util.ui.JBUI;

import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class TreeSmoke {
    private static final Change MOVED = new Change("src/domain/core/a_long_file_name_that_will_not_fit_into_a_small_tree.py",
        "src/legacy/prior.py", "RENAME", "1", "2");
    private static final Change ADDED = new Change("src/domain/core/b.py", "", "ADD", "", "3");
    private static final Change REMOVED = new Change("README.md", "README.md", "DELETE", "4", "");
    private static final Changes CHANGES = new Changes("base", "head", List.of(REMOVED, ADDED, MOVED), false);
    private static final Connection CONNECTION = new Connection("https://example.invalid", "TEST", "demo", "alice", false, "", "");
    private static final Set<Change> viewed = new HashSet<>();
    private static volatile ReviewTree files;
    private static int previews, pins, refreshes;

    public static void start(Project project) {
        viewed.clear();
        previews = pins = refreshes = 0;
        files = new ReviewTree(project, () -> previews++, () -> pins++, (changes, read) -> {
            if (read) viewed.addAll(changes);
            else viewed.removeAll(changes);
            files.refreshDetails();
        });
        files.tree().setSize(JBUI.scale(210), JBUI.scale(180));
        files.update(CONNECTION, CHANGES, CHANGES.files(), Map.of(MOVED, 2), viewed::contains, () -> refreshes++);
    }

    public static boolean ready() { return files != null && files.ready(); }

    public static void check() {
        var tree = files.tree();
        require(ready() && refreshes == 1, "Await native model before inspecting it");
        require(files.model instanceof CodeReviewChangeListViewModel.WithGrouping, "Review grouping model");
        require(tree.getGroupingSupport().getGroupingKeys().contains(ChangesGroupingSupport.DIRECTORY_GROUPING),
            "Native directory grouping");
        require(files.ordered().size() == 3 && files.selected() != null, "First visible file selected");
        require(files.ordered().containsAll(CHANGES.files()), "No missing or extra changes");
        RefComparisonChange renamed = null;
        for (var ref : files.getChanges()) {
            var path = RefComparisonChangeKt.getFilePath(ref);
            require(path.isNonLocal() && path.getVirtualFile() == null, "No local resolution of detached data");
            require(ref.getRevisionNumberBefore().asString().equals("base")
                && ref.getRevisionNumberAfter().asString().equals("head"), "Selected comparison range");
            if (path.getPath().equals(MOVED.path())) {
                renamed = ref;
                require(ref.getFilePathBefore().getPath().equals(MOVED.oldPath()), "Original name");
                require(RefComparisonChangeKt.getFileStatus(ref) == FileStatus.MODIFIED, "Modified status");
            } else if (path.getPath().equals(ADDED.path())) {
                require(ref.getFilePathBefore() == null && RefComparisonChangeKt.getFileStatus(ref) == FileStatus.ADDED,
                    "Added status");
            } else if (path.getPath().equals(REMOVED.path())) {
                require(ref.getFilePathAfter() == null && RefComparisonChangeKt.getFileStatus(ref) == FileStatus.DELETED,
                    "Deleted status");
            } else throw new AssertionError(path.getPath());
        }
        require(renamed != null, "Rename found");
        String root = java.nio.file.Path.of("synthetic checkout").toAbsolutePath().toString().replace('\\','/');
        require(!ReviewTree.path(root, "src/demo.py").isNonLocal(), "Checkout file must be local");
        for (String unsafe : List.of("../outside.py", "/outside.py", "C:/outside.py", "D:outside.py",
            "dir\\outside.py", "//server/share/demo.py", "file.py:stream"))
            require(ReviewTree.path(root, unsafe).isNonLocal(), "Unsafe checkout path " + unsafe);
        files.select(REMOVED);
        files.select(MOVED);
        require(files.selected() == MOVED && files.getChangesSelection().getValue() != null, "Native selection flow");
        int row = tree.getLeadSelectionRow();
        var node = tree.getPathForRow(row).getLastPathComponent();
        var component = tree.getCellRenderer().getTreeCellRendererComponent(tree, node, true, false, true, row, false);
        require(tree.getCellRenderer() instanceof CodeReviewProgressRenderer, "JetBrains progress renderer");
        component.setSize(JBUI.scale(155), JBUI.scale(24));
        component.doLayout();
        var details = files.getDetailsByChange().getValue().get(renamed);
        require(!details.isRead() && details.getDiscussions() == 2, "Discussion count and unread marker");
        var viewedState = Arrays.stream(CodeReviewChangeListViewModel.class.getDeclaredClasses())
            .filter(type -> type.getSimpleName().equals("WithViewedState")).findFirst().orElse(null);
        if (viewedState == null) {
            files.setViewedState(List.of(renamed), true);
        } else {
            require(viewedState.isInstance(files.model), "Enable the native per-file checkbox when available");
            var toggle = PlatformApi.require(viewedState, "setViewedState", Iterable.class, boolean.class);
            PlatformApi.call(toggle, files.model, List.of(renamed), true);
        }
        require(viewed.contains(MOVED) && files.getDetailsByChange().getValue().get(renamed).isRead(), "Mark by reference");
        files.setViewedState(List.of(renamed), false);
        require(!viewed.contains(MOVED), "Unmark by reference");
        tree.getEnterKeyHandler().process(new KeyEvent(tree, KeyEvent.KEY_PRESSED, 1, 0, KeyEvent.VK_ENTER, '\n'));
        tree.getDoubleClickHandler().process(new MouseEvent(tree, MouseEvent.MOUSE_CLICKED, 1, 0, 60,
            tree.getRowBounds(row).y + 3, 2, false, MouseEvent.BUTTON1));
        require(previews == 1 && pins == 1, "Native Enter preview and double-click pin");
        files.update(CONNECTION, CHANGES, List.of(REMOVED), Map.of(), viewed::contains, () -> refreshes++);
        files.update(CONNECTION, CHANGES, List.of(MOVED, ADDED), Map.of(), viewed::contains, () -> refreshes++);
        files.select(ADDED);
    }

    public static void finish() {
        require(ready() && refreshes == 2, "Ignore a superseded asynchronous refresh");
        require(files.selected() == ADDED && files.ordered().size() == 2 && !files.ordered().contains(REMOVED),
            "Filter and selection applied together");
        files.dispose();
        require(!files.ready(), "No interaction after disposal");
        files = null;
        System.out.println("ReviewTree | native review model, grouping, detached paths, gestures, filtering OK");
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }
}
