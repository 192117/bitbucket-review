package dev.bbreview;

import com.intellij.diff.DiffManager;
import com.intellij.diff.DiffRequestPanel;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.fileEditor.*;
import com.intellij.openapi.fileEditor.impl.EditorTabTitleProvider;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.UserDataHolderBase;
import com.intellij.openapi.util.text.HtmlChunk;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.LightVirtualFile;

import javax.swing.*;
import java.awt.BorderLayout;
import java.beans.PropertyChangeListener;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** Ownership is local to one review window. All tab changes happen on the EDT. */
final class ReviewEditors {
    private final Project project;
    private final List<Tab> tabs = new ArrayList<>();

    ReviewEditors(Project project) { this.project = project; }

    private record Scope(String server, String login, String project, String repo, int number) {
        static Scope of(ReviewData data) {
            var c = data.connection();
            return new Scope(c.server(), c.login(), c.project(), c.repo(), data.pull().id());
        }
    }

    private Tab find(Scope scope, String path) {
        for (Tab tab : tabs)
            if (tab.combined == null && tab.scope.equals(scope) && Objects.equals(tab.path, path)) return tab;
        return null;
    }

    // An already open file can retain scroll, caret and an in-progress reply.
    boolean reveal(ReviewData data, Change file, boolean pin, boolean writable) {
        Tab tab = find(Scope.of(data),file.path());
        if (tab==null || tab.snapshot!=data || tab.request==null) return false;
        var session = tab.request.getUserData(ReviewDiff.SESSION);
        if (session==null || session.truncated() || !session.actions().active() || session.writable()!=writable) return false;
        tab.keep |= pin;
        tab.open(pin);
        return true;
    }

    VirtualFile diff(ReviewData data, Change file, SimpleDiffRequest request, boolean pin) {
        Scope scope = Scope.of(data);
        Tab tab = find(scope, file.path());
        if (tab == null && !pin) {
            for (Tab candidate : tabs) {
                if (candidate.scope.equals(scope) && candidate.path != null && !candidate.keep) {
                    tab = candidate;
                    break;
                }
            }
        }
        if (tab == null) tab = new Tab(scope);
        tab.path = file.path();
        tab.revision = revision(data);
        tab.snapshot = data;
        tab.request = request;
        tab.refresh();
        tab.keep |= pin;
        tab.open(pin);
        return tab;
    }

    private static String revision(ReviewData data) {
        return data.changes().range() ? " · " + ReviewData.shortHash(data.changes().to()) : "";
    }

    VirtualFile timeline(ReviewData data, Supplier<JComponent> create) {
        Scope scope = Scope.of(data);
        Tab tab = find(scope, null);
        if (tab == null) tab = new Tab(scope);
        tab.timeline = create;
        tab.refresh();
        tab.open(true);
        return tab;
    }

    private Tab combinedTab(Scope scope) {
        for (Tab tab : tabs) if (tab.combined != null && tab.scope.equals(scope)) return tab;
        return null;
    }

    boolean combinedSelected(ReviewData data) {
        var tab = combinedTab(Scope.of(data));
        if (tab==null) return false;
        var current = FileEditorManager.getInstance(project).getSelectedEditor();
        return current!=null && current.getFile()==tab;
    }

    VirtualFile combined(ReviewData data, List<Change> files, Change selected, boolean writable,
                         ReviewCombined.Source source) {
        Scope scope = Scope.of(data);
        Tab tab = combinedTab(scope);
        if (tab == null) tab = new Tab(scope);
        tab.combined = new ReviewCombined.Input(data, files, selected, writable, source);
        tab.revision = revision(data);
        tab.refresh();
        tab.open(true);
        return tab;
    }

    // A changed scope should update an existing tab without opening a new one or stealing focus.
    void refreshCombined(ReviewData data, List<Change> files, Change selected, boolean writable,
                         ReviewCombined.Source source) {
        Tab tab = combinedTab(Scope.of(data));
        if (tab == null) return;
        if (files.isEmpty()) {
            tab.close();
            return;
        }
        tab.combined = new ReviewCombined.Input(data,files,selected==null ? files.getFirst() : selected,writable,source);
        tab.revision = revision(data);
        tab.refresh();
        if (!tab.hosts.isEmpty()) FileEditorManager.getInstance(project).updateFilePresentation(tab);
    }

    void closeCombined(ReviewData data) {
        Tab tab = combinedTab(Scope.of(data));
        if (tab != null) tab.close();
    }

    void draftsUpdated(ReviewData previous, ReviewData current) {
        for (Tab tab : tabs) if (tab.snapshot==previous) tab.snapshot = current;
    }

    void refreshTimeline(ReviewData data, Supplier<JComponent> create) {
        Tab tab = find(Scope.of(data), null);
        if (tab != null) {
            tab.timeline = create;
            tab.refresh();
        }
    }

    void close(ReviewData data) {
        Scope scope = Scope.of(data);
        for (Tab tab : List.copyOf(tabs)) if (tab.scope.equals(scope)) tab.close();
    }

    void clear() {
        for (Tab tab : List.copyOf(tabs)) tab.close();
    }

    private final class Tab extends LightVirtualFile {
        final Scope scope;
        final List<Host> hosts = new ArrayList<>();
        private volatile boolean released;
        volatile String path; // null for a timeline or combined diff. Titles may be requested off the EDT.
        volatile String revision = "";
        volatile ReviewCombined.Input combined;
        boolean keep;
        ReviewData snapshot;
        SimpleDiffRequest request;
        Supplier<JComponent> timeline;
        CompletableFuture<?> opening;

        Tab(Scope scope) {
            super("bitbucket-" + UUID.randomUUID() + ".bbreview");
            this.scope = scope;
            setWritable(false);
            tabs.add(this);
        }

        boolean active() { return !released && isValid(); }
        boolean belongsTo(Project p) { return p == project && active(); }
        Project project() { return project; }

        @Override public String getPresentableName() {
            String name = path;
            name = name == null ? overviewTitle() : name.substring(name.lastIndexOf('/') + 1);
            return (name.startsWith("<") ? "· " : "") + name + " · #" + scope.number + revision;
        }

        String overviewTitle() { return combined != null ? "Combined Diff" : "Лента"; }

        String tooltip() {
            return "Bitbucket · " + scope.project + "/" + scope.repo + " · #" + scope.number + revision
                    + " · " + (path == null ? overviewTitle() : path);
        }

        void refresh() {
            for (Host host : List.copyOf(hosts)) host.refresh();
        }

        void open(boolean focus) {
            if (project.isDisposed()) { release(); return; }
            var manager = FileEditorManager.getInstance(project);
            if (!hosts.isEmpty()) manager.updateFilePresentation(this);
            // Several selections can arrive before the first asynchronous open has created its editor.
            if (opening != null && !opening.isDone()) return;
            var pending = requestOpen(manager, focus);
            opening = pending;
            pending.whenComplete((result, error) -> {
                if (error == null && result != null &&
                        (!(result instanceof FileEditorComposite composite) || !composite.getAllEditors().isEmpty())) return;
                ApplicationManager.getApplication().invokeLater(() -> {
                    if (opening != pending || !active() || project.isDisposed()) return;
                    if (hosts.isEmpty()) {
                        var input = combined;
                        release();
                        if (input!=null && !pending.isCancelled()) input.source().unavailable();
                    }
                    if (error != null && !pending.isCancelled())
                        Logger.getInstance(ReviewEditors.class).warn("Не удалось открыть вкладку Bitbucket", error);
                });
            });
        }

        private CompletableFuture<?> requestOpen(FileEditorManager manager, boolean focus) {
            // 263 introduced focus-aware async opening. The older requestOpenFile ignores focus.
            Class<?> request;
            try {
                request = Class.forName("com.intellij.openapi.fileEditor.FileEditorOpenRequest");
            } catch (ClassNotFoundException legacy) {
                var editors = manager.openFile(this, focus);
                return CompletableFuture.completedFuture(editors.length == 0 ? null : editors);
            }
            Object options = PlatformApi.call(PlatformApi.require(request, "withFocus", boolean.class), null, focus);
            options = PlatformApi.call(PlatformApi.require(request, "withSelectAsCurrent", boolean.class), options, true);
            options = PlatformApi.call(PlatformApi.require(request, "withReuseOpen", boolean.class), options, true);
            return PlatformApi.call(PlatformApi.require(FileEditorManager.class, "requestOpenFile",
                    VirtualFile.class, request), manager, this, options);
        }

        void close() {
            if (!project.isDisposed()) {
                var manager = FileEditorManager.getInstance(project);
                if (manager.isFileOpen(this)) manager.closeFile(this);
            }
            release();
        }

        void release() {
            if (!tabs.remove(this)) return;
            // The IDE may still read indent settings from this LightVirtualFile after closing the editor.
            released = true;
            snapshot = null;
            request = null;
            timeline = null;
            combined = null;
            if (opening != null) opening.cancel(false);
            opening = null;
            // A split editor can outlive closeFile until the next event-loop turn.
            for (Host host : List.copyOf(hosts)) {
                if (host.diff != null) host.diff.setRequest(null);
                else host.clearFeed();
            }
        }
    }

    public static final class Icons implements com.intellij.ide.FileIconProvider {
        @Override public Icon getIcon(VirtualFile file, int flags, Project project) {
            if (!(file instanceof Tab tab) || !tab.active()) return null;
            return tab.path==null && tab.combined==null ? com.intellij.icons.AllIcons.General.Balloon : com.intellij.icons.AllIcons.Actions.Diff;
        }
    }

    public static final class Titles implements EditorTabTitleProvider {
        @Override public String getEditorTabTitle(Project project, VirtualFile file) {
            return file instanceof Tab tab && tab.belongsTo(project) ? tab.getPresentableName() : null;
        }

        @Override public String getEditorTabTooltipText(Project project, VirtualFile file) {
            return file instanceof Tab tab && tab.belongsTo(project) ? tab.tooltip() : null;
        }

        public HtmlChunk getEditorTabTooltipHtml(Project project, VirtualFile file) {
            return file instanceof Tab tab && tab.belongsTo(project) ? HtmlChunk.text(tab.tooltip()) : null;
        }
    }

    public static final class Provider implements FileEditorProvider, DumbAware {
        @Override public boolean accept(Project project, VirtualFile file) {
            return file instanceof Tab tab && tab.belongsTo(project);
        }

        @Override public FileEditor createEditor(Project project, VirtualFile file) {
            return new Host(project, (Tab) file);
        }

        @Override public String getEditorTypeId() { return "dev.bbreview.editor"; }
        @Override public FileEditorPolicy getPolicy() { return FileEditorPolicy.HIDE_DEFAULT_EDITOR; }
    }

    private static final class Host extends UserDataHolderBase implements FileEditor {
        private final Tab tab;
        private final DiffRequestPanel diff;
        private final JComponent component;
        private JComponent feed;

        Host(Project project, Tab tab) {
            this.tab = tab;
            diff = tab.path == null ? null : DiffManager.getInstance().createRequestPanel(project, this, null);
            component = diff == null ? new JPanel(new BorderLayout()) : diff.getComponent();
            refresh();
            tab.hosts.add(this);
        }

        void refresh() {
            if (!tab.active()) return;
            if (diff != null) {
                diff.setRequest(tab.request);
            } else {
                if (tab.combined != null && feed instanceof ReviewCombined current && current.reuse(tab.combined)) return;
                JComponent next = tab.combined == null ? tab.timeline.get() : new ReviewCombined(tab.project(), tab.combined);
                if (feed == next) return;
                clearFeed();
                feed = next;
                component.add(feed, BorderLayout.CENTER);
                component.revalidate();
                component.repaint();
            }
        }

        private void clearFeed() {
            if (feed == null) return;
            component.remove(feed);
            if (feed instanceof Disposable disposable) Disposer.dispose(disposable);
            feed = null;
        }

        @Override public void dispose() {
            clearFeed();
            tab.hosts.remove(this);
            if (tab.hosts.isEmpty()) tab.release();
        }

        @Override public VirtualFile getFile() { return tab; }
        @Override public String getName() { return "Bitbucket"; }
        @Override public JComponent getComponent() { return component; }
        @Override public JComponent getPreferredFocusedComponent() {
            if (feed instanceof ReviewCombined combined) return combined.processor.getPreferredFocusedComponent();
            return diff == null ? feed : diff.getPreferredFocusedComponent();
        }
        @Override public boolean isValid() { return tab.active() && tab.hosts.contains(this); }
        @Override public boolean isModified() { return false; }
        @Override public void setState(FileEditorState state) {}
        @Override public void addPropertyChangeListener(PropertyChangeListener l) {}
        @Override public void removePropertyChangeListener(PropertyChangeListener l) {}
    }
}
