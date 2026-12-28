package dev.bbreview;

import com.intellij.collaboration.ui.codereview.editor.CodeReviewComponentInlayRenderer;
import com.intellij.diff.DiffContentFactory;
import com.intellij.diff.requests.ErrorDiffRequest;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.diff.tools.combined.CombinedDiffComponentProcessorImpl;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.fileEditor.FileEditorProvider;
import com.intellij.openapi.fileEditor.impl.EditorTabTitleProvider;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.util.ui.UIUtil;

import javax.swing.*;
import java.util.List;

final class EditorSmoke {
    private static ReviewCombined pending;
    private static Smoke observations;

    private static final class Feed extends JPanel implements Disposable {
        int disposed;
        @Override public void dispose() { disposed++; }
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static Change change(String path) { return new Change(path, path, "MODIFY", "a", "b"); }

    private static SimpleDiffRequest request(Change file) {
        var factory = DiffContentFactory.getInstance();
        return new SimpleDiffRequest(file.path(), factory.create("before\n"), factory.create("after\n"), "Before", "After");
    }

    static void run(Project project, ReviewData data) throws Exception {
        var provider = ExtensionPointName.<FileEditorProvider>create("com.intellij.fileEditorProvider")
                .findExtension(ReviewEditors.Provider.class);
        var titles = EditorTabTitleProvider.EP_NAME.findExtension(ReviewEditors.Titles.class);
        check(provider != null && titles != null);
        var unrelated = new LightVirtualFile("test.py");
        check(!provider.accept(project, unrelated) && titles.getEditorTabTitle(project, unrelated) == null);
        var editors = new ReviewEditors(project);
        var a = change("one/card.py");
        var b = change("two/card.py");
        var c = change("other.py");
        var preview = editors.diff(data, a, request(a), false);
        check(provider.accept(project, preview) && !preview.isWritable());
        check(titles.getEditorTabTitle(project, preview).equals("card.py · #" + data.pull().id()));
        check(titles.getEditorTabTooltipHtml(project, preview).toString().contains(a.path()));
        // In the headless profile there is no editor window. Use the actual registered provider.
        // The isolated application does not install a full IDE look-and-feel.
        String toolbar = "Diff.HeaderToolbarPanelUI";
        Object previous = UIManager.put(toolbar, "com.intellij.diff.impl.ui.DiffToolbarPlainPanelUI");
        var diff = provider.createEditor(project, preview);
        try {
            check(editors.diff(data, b, request(b), false) == preview);
            check(titles.getEditorTabTooltipHtml(project, preview).toString().contains(b.path()));
            check(editors.diff(data, c, request(c), false) == preview);
            check(titles.getEditorTabTitle(project, preview).startsWith("other.py"));
            check(editors.diff(data, c, request(c), true) == preview);
            check(editors.diff(data, c, request(c), true) == preview);
            var second = editors.diff(data, b, request(b), false);
            check(second != preview && editors.diff(data, a, request(a), false) == second);
            check(editors.diff(data, c, request(c), false) == preview);
            check(editors.diff(data, b, request(b), false) == second);
            var saved=new FileDiff(b,"before\n","after\n",List.of(),false);
            var active=new Smoke(data);
            var request=ReviewDiff.request(project,"#7",saved,List.of(),null,false,active);
            check(editors.diff(data,b,request,false)==second);
            check(editors.reveal(data,b,true,false));
            check(!editors.reveal(data,b,false,true));
            var changed=new ReviewData(data.row(),data.changes(),List.of());
            check(!editors.reveal(changed,b,false,false));
            var reviewed=new ReviewData(data.row(),data.changes(),data.notes(),data.events(),List.of(),true);
            editors.draftsUpdated(data,reviewed);
            check(editors.reveal(reviewed,b,false,false) && !editors.reveal(data,b,false,false));
            check(editors.diff(data,a,request(a),false)!=second);
            System.out.println("ReviewEditors | preview promotion, snapshot and access isolation OK");
            if (ReviewCombined.supported()) {
                combined(project, data, editors, provider, titles);
                prepareVisibleBlock(project, data);
            }
            check(provider.accept(project, preview) && provider.accept(project, second));
            var x = data.connection();
            var another = new Connection(x.server(), x.project(), x.repo(), "other-login", false, "", "");
            var other = new ReviewData(new Row(another, data.pull(), null), data.changes(), List.of());
            var separate = editors.diff(other, c, request(c), false);
            check(preview != separate && second != separate);
            editors.refreshTimeline(data, () -> { throw new AssertionError("Closed timeline created"); });
            Feed first = new Feed(), replacement = new Feed(), last = new Feed();
            var timeline = editors.timeline(data, () -> first);
            check(titles.getEditorTabTitle(project, timeline).equals("Лента · #" + data.pull().id()));
            var feed = provider.createEditor(project, timeline);
            try {
                check(feed.getComponent().getComponent(0) == first);
                check(timeline == editors.timeline(data, () -> replacement));
                check(first.disposed == 1 && feed.getComponent().getComponent(0) == replacement);
                editors.refreshTimeline(data, () -> last);
                check(replacement.disposed == 1 && feed.getComponent().getComponent(0) == last);
            } finally { provider.disposeEditor(feed); }
            check(last.disposed == 1 && !feed.isValid());
            check(timeline.isValid() && !provider.accept(project, timeline));
            check(titles.getEditorTabTitle(project, timeline) == null);
            check(new ReviewEditors.Icons().getIcon(timeline, 0, project) == null);
            var reopened = new Feed();
            var fresh = editors.timeline(data, () -> reopened);
            check(fresh != timeline);
            var reopenedHost = provider.createEditor(project, fresh);
            try {
                editors.close(data);
                check(fresh.isValid() && !provider.accept(project, fresh) && !reopenedHost.isValid());
                check(reopened.disposed == 1);
            } finally { provider.disposeEditor(reopenedHost); }
            check(reopened.disposed == 1);
            check(preview.isValid() && second.isValid() && !diff.isValid());
            check(!provider.accept(project, preview) && !provider.accept(project, second));
            check(provider.accept(project, separate) && unrelated.isValid());
            editors.clear();
            check(separate.isValid() && !provider.accept(project, separate) && unrelated.isValid());
        } finally {
            provider.disposeEditor(diff);
            editors.clear();
            UIManager.put(toolbar, previous);
        }
        System.out.println("ReviewEditors | tab reuse, retention, titles, timeline, account isolation and cleanup OK");
    }

    private static void combined(Project project, ReviewData data, ReviewEditors editors, FileEditorProvider provider,
                                 EditorTabTitleProvider titles) throws Exception {
        var first = data.changes().files().getFirst();
        var second = change("other.py");
        var files = List.of(first, second, change("binary.dat"));
        class Fixture implements ReviewCombined.Source {
            int reads;
            Change selected;
            @Override public FileDiff load(Change file) throws java.io.IOException {
                reads++;
                if (file == files.getLast()) throw new java.io.IOException("Недоступный файл");
                return new FileDiff(file, "before\n", "after\n", List.of(), false);
            }
            @Override public ReviewDiff.Actions actions(Change file) { return new Smoke(data); }
            @Override public void selected(Change file) { selected = file; }
        }
        var source = new Fixture();
        var tab = editors.combined(data, files, second, true, source);
        check(titles.getEditorTabTitle(project, tab).equals("Combined Diff · #" + data.pull().id()));
        var host = provider.createEditor(project, tab);
        try {
            var view = (ReviewCombined) host.getComponent().getComponent(0);
            var processor = view.processor;
            var blocks = processor.getBlocks();
            check(blocks.size() == files.size() && source.reads == 0);
            check(view.currentBlock() == blocks.get(1));
            check(editors.combined(data, files, first, true, source) == tab);
            check(host.getComponent().getComponent(0) == view && source.reads == 0);
            check(view.currentBlock() == blocks.getFirst() && source.selected == first);
            var producer = blocks.getFirst().getProducer();
            var indicator = new EmptyProgressIndicator();
            var request = producer.process(processor.getContext(), indicator);
            check(source.reads == 1 && request instanceof SimpleDiffRequest);
            check(request.getUserData(ReviewDiff.SESSION).writable());
            check(request.getUserData(ReviewDiff.SESSION).notes().equals(data.forFile(first)));
            check(blocks.getLast().getProducer().process(processor.getContext(), indicator) instanceof ErrorDiffRequest);
            var commit = new ReviewData(data.row(), new Changes("parent", "commit", files, false, true), List.of());
            editors.refreshCombined(commit, files, first, true, source);
            check(provider.accept(project, tab) && host.isValid());
            check(titles.getEditorTabTitle(project, tab).endsWith(" · commit"));
            check(processor.getDisposable().isDisposed());
            try {
                producer.process(processor.getContext(), indicator);
                throw new AssertionError("Closed snapshot was read");
            } catch (ProcessCanceledException expected) { check(source.reads == 2); }
            var replacement = ((ReviewCombined) host.getComponent().getComponent(0)).processor;
            var readOnly = replacement.getBlocks().getFirst().getProducer().process(replacement.getContext(), indicator);
            check(!readOnly.getUserData(ReviewDiff.SESSION).writable());
            editors.refreshCombined(commit, List.of(first), first, false, source);
            var filtered = ((ReviewCombined) host.getComponent().getComponent(0)).processor;
            check(filtered.getBlocks().size()==1 && replacement.getDisposable().isDisposed());
            editors.closeCombined(data);
            check(tab.isValid() && !provider.accept(project, tab) && !host.isValid());
            check(filtered.getDisposable().isDisposed());
        } finally { provider.disposeEditor(host); }
        System.out.println("Combined Diff | lazy requests, navigation, errors, versions and disposal OK");
    }

    private static void prepareVisibleBlock(Project project, ReviewData data) {
        var first = data.changes().files().getFirst();
        observations = new Smoke(data);
        var source = new ReviewCombined.Source() {
            @Override public FileDiff load(Change file) {
                if (SwingUtilities.isEventDispatchThread()) throw new AssertionError("Block loaded on EDT");
                var lines = data.forFile(file).stream().map(Note::anchor).toList();
                return new FileDiff(file, "a\nb\n", "a\nc\n", lines, false);
            }
            @Override public ReviewDiff.Actions actions(Change file) { return observations; }
            @Override public void selected(Change file) {}
        };
        pending = new ReviewCombined(project, new ReviewCombined.Input(data, List.of(first), first, true, source));
    }

    static void requestVisibleBlock() {
        if (pending == null) return; // The first 251 build uses the single-file viewer.
        // Headless mode has no viewport. Let setBlocks and editor initialization finish on the EDT first.
        var processor = (CombinedDiffComponentProcessorImpl)pending.processor;
        processor.getModel().loadRequestContents(List.of(processor.getBlocks().getFirst().getId()));
    }

    static String pendingBlock() throws Exception {
        if (pending == null) return null;
        if (!observations.observing()) return "Combined Diff subscription";
        if (pending.processor.getEmbeddedEditors().isEmpty()) return "Combined Diff editors";
        var rendered = pending.processor.getEmbeddedEditors().stream()
            .flatMap(editor -> editor.getInlayModel().getBlockElementsInRange(
                0, editor.getDocument().getTextLength(), CodeReviewComponentInlayRenderer.class).stream())
            .map(i -> i.getRenderer().getComponent())
            .filter(box -> UIUtil.findComponentsOfType(box,JEditorPane.class).stream()
                .anyMatch(EditorSmoke::hasCommentTail)).toList();
        if (rendered.size()<2) return "Combined Diff Markdown inlays (" + rendered.size() + "/2)";
        int wide = checkInlay(rendered.getFirst(),"diff-thread",460);
        int narrow = checkInlay(rendered.getLast(),"diff-thread-narrow",256);
        check(narrow>wide);
        Disposer.dispose(pending);
        check(!observations.observing());
        pending = null;
        observations = null;
        System.out.println("Combined Diff | native background load, full Markdown inlays and unsubscribe OK");
        return null;
    }

    private static boolean hasCommentTail(JEditorPane pane) {
        // The 251/252 HTML writer escapes Cyrillic as numeric entities. Inspect the displayed text.
        var document = pane.getDocument();
        try {
            return document.getText(0, document.getLength()).contains(WindowSmoke.visual() ? "оба случая в тесты" : "TAILMARKER");
        } catch (javax.swing.text.BadLocationException error) {
            throw new AssertionError(error);
        }
    }

    private static int checkInlay(JComponent box,String name,int width) throws Exception {
        width = com.intellij.util.ui.JBUI.scale(width);
        box.setSize(width,com.intellij.util.ui.JBUI.scale(300));
        for (int i=0;i<4;i++) WindowSmoke.layout(box);
        int height = box.getPreferredSize().height;
        WindowSmoke.render(box,name,width,height);
        for (var link : UIUtil.findComponentsOfType(box,com.intellij.ui.components.ActionLink.class)) {
            var rect = SwingUtilities.convertRectangle(link.getParent(),link.getBounds(),box);
            check(rect.getMaxX()<=width && rect.getMaxY()<=height);
        }
        return height;
    }
}
