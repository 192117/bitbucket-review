package dev.bbreview;

import com.intellij.collaboration.ui.codereview.editor.CodeReviewComponentInlayRenderer;
import com.intellij.diff.*;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.diff.tools.fragmented.UnifiedDiffViewer;
import com.intellij.diff.tools.simple.SimpleDiffViewer;
import com.intellij.diff.tools.simple.SimpleOnesideDiffViewer;
import com.intellij.diff.tools.util.base.DiffViewerBase;
import com.intellij.diff.util.DiffUserDataKeys;
import com.intellij.diff.util.Side;
import com.intellij.openapi.editor.ComponentInlayRenderer;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.TestDialog;
import java.util.concurrent.atomic.AtomicReference;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.SystemInfoRt;
import com.intellij.openapi.util.UserDataHolderBase;
import com.intellij.ui.components.ActionLink;
import com.intellij.util.ui.InlineIconButton;
import com.intellij.util.ui.UIUtil;

import javax.swing.*;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/** Loaded only by test-ide.py into the isolated plugin class loader. */
public final class Smoke implements ReviewDiff.Actions {
    private static final String PATH = "demo.py";
    private static final Anchor OLD = new Anchor(PATH, 2, "FROM", "REMOVED", "base", "head", false);
    private static final Anchor NEW = new Anchor(PATH, 2, "TO", "ADDED", "base", "head", false);
    private Consumer<List<Note>> update;
    private Anchor captured;
    private Note replyTarget;
    private Note opened;
    private Draft deleted;
    private ReviewData data;

    Smoke(ReviewData data) { this.data = data; }
    @Override public ReviewData data() { return data; }
    @Override public void deleteDraft(Draft draft) { deleted = draft; }
    private static final class TestForm extends JPanel implements com.intellij.openapi.Disposable {
        int disposed;
        @Override public void dispose() { disposed++; }
    }

    private TestForm form;
    private Runnable closeForm;
    private boolean seen;
    @Override public boolean viewed() { return seen; }
    @Override public void toggleViewed() { seen = !seen; }

    @Override public Runnable observe(Consumer<List<Note>> callback) {
        update = callback;
        // A replaced viewer may dispose its subscription after its successor has subscribed.
        return () -> { if (update == callback) update = null; };
    }
    boolean observing() { return update != null; }
    @Override public boolean active() { return true; }
    @Override public JComponent compose(Anchor a, Note n, Runnable close) {
        if ((a == null) == (n == null)) throw new AssertionError("Expected exactly one target");
        captured = a == null ? n.anchor() : a;
        replyTarget = n;
        closeForm = close;
        form = new TestForm();
        return form;
    }
    @Override public void resolve(Note n) { captured = n.anchor(); }
    @Override public boolean pendingReply(Note n) { return false; }
    @Override public void adjacent(int delta) { throw new AssertionError(); }
    @Override public void open(Note n) { opened = n; }

    private static AtomicReference<TestDialog> dialog;

    public static void run(Project project, AtomicReference<TestDialog> answers) throws Exception {
        dialog = answers;
        checkAccountForm(project);
        String git = checkLocalFiles();
        var panel = new ReviewPanel(project, null);
        var connection = new Connection("https://example.invalid", "DEMO", "demo", "alice", false, "", "");
        var author = new Person("bob", "Bob", "");
        var me = new Person("alice", "Alice", "UNAPPROVED");
        var pull = new Pull(7, 0, "Demo", "Description", "OPEN", false, author, List.of(me),
                "feature", "main", "head", "target", "DEMO", "demo", 1, "https://example.invalid");
        var change = new Change(PATH, PATH, "MODIFY", "blob1", "blob2");
        var changes = new Changes("base", "head", List.of(change), false);
        var data = new ReviewData(new Row(connection, pull, me), changes, List.of(note(OLD), note(NEW)));
        BranchSmoke.run(connection,pull);
        EditorSmoke.run(project, data);
        var detail = new ReviewDetail(panel, data);
        var cache = field(detail,"diffs");
        detail.update(data);
        if (field(detail,"diffs")!=cache) throw new AssertionError("Cache lost on same PR");
        detail.update(new ReviewData(new Row(connection,pull,null),changes,data.notes()));
        if (field(detail,"diffs")==cache) throw new AssertionError("Cache retained after account change");
        detail.update(data);
        var search = (com.intellij.ui.SearchTextField)field(detail,"search");
        press(detail.files.tree(),SystemInfoRt.isMac ? "meta F" : "ctrl F");
        if (!search.isVisible()) throw new AssertionError("File search shortcut");
        press(search.getTextEditor(),"ESCAPE");
        if (search.isVisible()) throw new AssertionError("Escape should close file search");
        if (detail.writable()) throw new AssertionError("Unexpected write access");
        if (detail.submit(data,null,(api,s) -> { throw new AssertionError("Unexpected write"); })
            .isCompletedExceptionally()==false) throw new AssertionError("Read-only write guard");
        detail.detach();
        Disposer.dispose(panel);
        System.out.println("ReviewPanel, ReviewDetail, read-only guard OK");

        var extension = DiffExtension.EP_NAME.getExtensionList().stream()
                .filter(ReviewDiffExtension.class::isInstance).findFirst().orElseThrow();
        var local = new Connection(connection.server(),"DEMO","demo","alice",false,git,"origin");
        var bound = new ReviewData(new Row(local,pull,me),changes,data.notes());
        for (String mode : List.of("side-by-side", "unified", "ADD", "DELETE"))
            new Smoke(bound).checkViewer(project, extension, mode);
        new Smoke(data).checkViewer(project,extension,"unified");
    }

    private static void press(JComponent component,String key) {
        var action = component.getActionForKeyStroke(KeyStroke.getKeyStroke(key));
        if (action == null) throw new AssertionError("Missing shortcut " + key);
        action.actionPerformed(new ActionEvent(component,ActionEvent.ACTION_PERFORMED,key));
    }

    private static String checkLocalFiles() throws IOException {
        var temp = Files.createTempDirectory("bb-local-").toRealPath();
        var root = Files.createDirectory(temp.resolve("repo with spaces"));
        var before = Files.writeString(root.resolve("old.py"),"original");
        var moved = new Change(PATH,"old.py","MOVE","","");
        String git = root.toString().replace('\\','/');
        var fallback = LocalReviewFile.resolve(git,moved,Side.RIGHT);
        if (!fallback.alternate() || !fallback.file().equals(before)) throw new AssertionError("Silent rename fallback");
        blocked(git,new Change(PATH,"old.py","COPY","",""));
        blocked(git,new Change(PATH,PATH,"DELETE","",""));
        var current = Files.writeString(root.resolve(PATH),"working copy");
        if (!LocalReviewFile.resolve(git,moved,Side.RIGHT).file().equals(current)
            || !LocalReviewFile.resolve(git,moved,Side.LEFT).file().equals(before))
            throw new AssertionError("Wrong side of move");
        var outside = Files.writeString(temp.resolve("other.py"),"external");
        blocked("",moved);
        blocked(temp.resolve("missing").toString(),moved);
        for (String path : List.of("../other.py",outside.toString(),"other/../demo.py","..\\other.py",
            ".git/config","C:/demo.py","C:demo.py","demo.py:stream"))
            blocked(git,new Change(path,path,"MODIFY","",""));
        try {
            Files.createSymbolicLink(root.resolve("alias.py"),outside);
        } catch (FileSystemException ex) {
            if (!SystemInfoRt.isWindows) throw ex;
            System.out.println("Local edit | SKIP symlink checks, Windows could not create a link: " + ex.getReason());
            return git;
        }
        Files.createSymbolicLink(root.resolve("alias"),temp);
        for (String path : List.of("alias.py","alias/other.py"))
            blocked(git,new Change(path,path,"MODIFY","",""));
        Files.move(before,temp.resolve("retired.py"));
        Files.createSymbolicLink(before,outside);
        if (fallback.unchanged()) throw new AssertionError("Local path changed into a symlink");
        System.out.println("Local edit | root, move, absent copy, deletion, traversal and symlinks OK");
        return git;
    }

    private static void blocked(String root,Change change) {
        try { LocalReviewFile.resolve(root,change,Side.RIGHT); }
        catch (IOException expected) { return; }
        throw new AssertionError("Unexpected local file "+change);
    }

    private static void checkAccountForm(Project project) throws Exception {
        var settings = new ReviewConfigurable(project);
        var body = settings.createComponent();
        @SuppressWarnings("unchecked")
        var agents = (java.util.Map<AgentBridge.Access, JCheckBox>)field(settings,"agents");
        if (!agents.isEmpty()) {
            var read = agents.get(AgentBridge.Access.READ);
            var drafts = agents.get(AgentBridge.Access.DRAFTS);
            if (read.isSelected() || drafts.isEnabled()) throw new AssertionError("MCP enabled by default");
            read.doClick(0);
            drafts.doClick(0);
            if (!drafts.isSelected() || !settings.isModified()) throw new AssertionError("MCP access not editable");
            settings.reset();
            if (read.isSelected() || drafts.isEnabled() || drafts.isSelected() || settings.isModified())
                throw new AssertionError("MCP access survived reset");
        }
        if (WindowSmoke.visual()) {
            var state = (Settings.Data)field(settings,"draft");
            var account = new Settings.Account("https://git.example.invalid","reviewer",false);
            state.accounts.add(account);
            state.insecureServers.add(account.server);
            var remote = Mapping.remote("/workspace/review-demo","origin",
                List.of("ssh://git.example.invalid/team/review-demo.git"),List.of());
            @SuppressWarnings("unchecked")
            var remotes = (JComboBox<Mapping.Remote>)field(settings,"remotes");
            remotes.addItem(remote);
            remotes.setSelectedItem(remote);
            ((JComboBox<?>)field(settings,"accounts")).setSelectedItem(account);
            ((JTextArea)field(settings,"testResult")).setText("Bitbucket 8.19 · TEAM/review-demo\nПолучено 5 PR");
            if (!agents.isEmpty()) {
                var scope = (JComboBox<?>)field(settings,"agentScope");
                var keys = (JTextField)field(settings,"agentKeys");
                if (scope.getSelectedIndex() != 0 || scope.isEnabled() || keys.isVisible())
                    throw new AssertionError("MCP scope enabled by default");
                agents.get(AgentBridge.Access.READ).doClick(0);
                agents.get(AgentBridge.Access.DRAFTS).doClick(0);
                agents.get(AgentBridge.Access.PUBLISH).doClick(0);
                scope.setSelectedIndex(1);
                keys.setText("TEAM, CORE");
                if (!keys.isVisible() || !keys.isEnabled() || !state.agentScopes.containsValue("keys:TEAM, CORE")
                        || agents.get(AgentBridge.Access.DRAFTS).isSelected() || agents.get(AgentBridge.Access.PUBLISH).isSelected())
                    throw new AssertionError("MCP project scope or permission reset failed");
            }
            WindowSmoke.snapshot(body,"settings",640,agents.isEmpty() ? 730 : 1040);
            WindowSmoke.snapshot(body,"settings-narrow",500,agents.isEmpty() ? 790 : 1100);
            if (!agents.isEmpty()) {
                agents.get(AgentBridge.Access.READ).doClick(0);
                if (!state.agentScopes.isEmpty()) throw new AssertionError("MCP scope survived revocation");
            }
        }
        Class<?> form = Class.forName("dev.bbreview.ReviewConfigurable$AccountEditor");
        var constructor = form.getDeclaredConstructor(ReviewConfigurable.class, Settings.Account.class);
        constructor.setAccessible(true);
        var dialog = (com.intellij.openapi.ui.DialogWrapper)constructor.newInstance(settings,null);
        try {
            var ssl = (JCheckBox)field(dialog, "insecure");
            var write = (JCheckBox)field(dialog, "write");
            var server = (JTextField)field(dialog,"server");
            var login = (JTextField)field(dialog,"login");
            var token = (JPasswordField)field(dialog,"password");
            if (ssl.isSelected() || write.isSelected()) throw new AssertionError("Unsafe defaults");
            server.setText("https://example.invalid");
            login.setText("demo");
            token.setText("local-test");
            ssl.doClick(0);
            if (WindowSmoke.visual()) {
                var center = form.getDeclaredMethod("createCenterPanel");
                center.setAccessible(true);
                WindowSmoke.snapshot((JComponent)center.invoke(dialog),"account",540,410);
            }
            server.setText("https://other.invalid");
            if (ssl.isSelected() || token.getPassword().length != 0) throw new AssertionError("Server changed");
            token.setText("local-test");
            login.setText("new-user");
            if (token.getPassword().length != 0) throw new AssertionError("Login changed");
        } finally {
            dialog.doCancelAction();
            settings.disposeUIResources();
        }
        System.out.println("Account form | SSL, read only and credential clearing OK");
    }

    private static Object field(Object target, String name) throws ReflectiveOperationException {
        var member = target.getClass().getDeclaredField(name);
        member.setAccessible(true);
        return member.get(target);
    }

    private static Note note(Anchor a) {
        int id = a == OLD ? 1 : 2;
        var nested = new Note(id+20,0,"Carol","nested reply",3,false,false,null,List.of());
        var reply = new Note(id+10,0,"Bob","first reply",2,false,false,null,List.of(nested));
        String text = WindowSmoke.visual()
            ? (a==OLD ? "Сейчас для пустого поля возвращается ноль. Мы потеряем различие между отсутствующим значением и результатом, который действительно равен нулю."
                : "Отдельная проверка на None сохраняет нулевое значение. Добавим пример с пустой строкой и случай, когда пользователь явно вводит ноль?")
                + " Предлагаю добавить оба случая в тесты."
            : "**line note**\n\n" + "long ".repeat(55) + "TAILMARKER";
        return new Note(id,0,a==OLD ? "Громова Елена Ивановна" : "Михаил Орлов",text,1736154600000L,false,true,a,List.of(reply));
    }

    private void checkViewer(Project project, DiffExtension extension, String mode) throws Exception {
        boolean add = mode.equals("ADD");
        boolean del = mode.equals("DELETE");
        var context = new DiffContext() {
            final UserDataHolderBase data = new UserDataHolderBase();
            public Project getProject() { return project; }
            public boolean isWindowFocused() { return false; }
            public boolean isFocusedInWindow() { return false; }
            public void requestFocusInWindow() {}
            public <T> T getUserData(Key<T> key) { return data.getUserData(key); }
            public <T> void putUserData(Key<T> key, T value) { data.putUserData(key, value); }
        };
        var file = new Change(PATH, PATH, add || del ? mode : "MODIFY", "blob1", "blob2");
        var anchors = add ? List.of(NEW) : del ? List.of(OLD) : List.of(OLD, NEW);
        String before = WindowSmoke.visual() ? "def result(value):\n    return value or 0\n" : "a\nb\n";
        String after = WindowSmoke.visual() ? "def result(value):\n    return None if value is None else int(value)\n" : "a\nc\n";
        var diff = new FileDiff(file, add ? "" : before, del ? "" : after, anchors, false);
        var notes = anchors.stream().map(Smoke::note).toList();
        var request = ReviewDiff.request(project, "Smoke", diff, notes, anchors.getFirst(), true, this);
        if (!Boolean.TRUE.equals(request.getUserData(DiffUserDataKeys.FORCE_READ_ONLY)) ||
            request.getUserData(DiffUserDataKeys.SCROLL_TO_LINE) == null)
            throw new AssertionError("Invalid request");
        DiffViewerBase viewer = switch (mode) {
            case "side-by-side" -> new SimpleDiffViewer(context, request) {
                @Override protected boolean forceRediffSynchronously() { return true; }
            };
            case "unified" -> new UnifiedDiffViewer(context, request) {
                @Override protected boolean forceRediffSynchronously() { return true; }
            };
            default -> new SimpleOnesideDiffViewer(context, request) {
                @Override protected boolean forceRediffSynchronously() { return true; }
            };
        };
        try {
            var other = new SimpleDiffRequest("Unrelated", request.getContents().get(0), request.getContents().get(1), "Before", "After");
            extension.onViewerCreated(viewer, context, other);
            if (viewer.getComponent().getClientProperty(ReviewDiff.SESSION) != null)
                throw new AssertionError("Activated for unrelated diff");
            extension.onViewerCreated(viewer, context, request);
            viewer.init();
            checkNotes(viewer, notes.size());
            var header = (JComponent) viewer.getComponent().getClientProperty(ReviewDiff.SESSION);
            if (header.getParent() == null) throw new AssertionError("Header not installed");
            if (WindowSmoke.visual() && !data.connection().root().isBlank() && !add && !del) {
                // The two-sided divider calls getLocationOnScreen(), which requires a window peer.
                if (mode.equals("unified")) WindowSmoke.snapshot(viewer.getComponent(),"diff-unified",660,480);
                else WindowSmoke.snapshot(header,"diff-toolbar",500,88);
            }
            if (link(header,"Редактировать").isEnabled()==data.connection().root().isBlank())
                throw new AssertionError("Edit action did not follow Git root availability");
            var toggle = java.util.Arrays.stream(((Container)header.getComponent(0)).getComponents())
                .filter(c -> c instanceof JCheckBox).map(c -> (JCheckBox)c).findFirst().orElseThrow();
            toggle.doClick(0);
            if (!seen) throw new AssertionError("No mark from editor");
            for (Anchor anchor : anchors) checkActions(viewer, header, anchor);
            checkDrafts(viewer, header, notes, anchors.getFirst());
            link(header, "Свернуть обсуждения").doClick(0);
            checkNotes(viewer, 0);
            link(header, "Развернуть обсуждения").doClick(0);
            checkNotes(viewer, notes.size());
            update.accept(List.of());
            checkNotes(viewer, 0);
            update.accept(notes);
            viewer.rediff();
            checkNotes(viewer, notes.size());
            Editor editor = switch (viewer) {
                case SimpleDiffViewer pair -> pair.getEditor1();
                case UnifiedDiffViewer unified -> unified.getEditor();
                case SimpleOnesideDiffViewer single -> single.getEditor();
                default -> throw new AssertionError();
            };
            var inlay = editor.getInlayModel().getBlockElementsInRange(0, editor.getDocument().getTextLength(),
                    ComponentInlayRenderer.class).getFirst();
            link((Container) inlay.getRenderer().getComponent(), "Ответить").doClick(0);
            if (form.disposed != 0) throw new AssertionError("Premature form disposal");
        } finally {
            Disposer.dispose(viewer);
        }
        closeForm.run();
        if (form.disposed != 1) throw new AssertionError("Leaked form after closing viewer");
        if (update != null) throw new AssertionError("Observer retained");
        System.out.println(mode + " | anchors, inline forms, nested replies, drafts, resolve, refresh and disposal OK");
    }

    private static ActionLink link(Container panel, String text) {
        for (var c : panel.getComponents()) {
            if (c instanceof ActionLink button && text.equals(button.getText())) return button;
            if (c instanceof Container child) {
                var button = link(child, text);
                if (button != null) return button;
            }
        }
        return null;
    }

    private void checkActions(DiffViewerBase viewer, JComponent header, Anchor a) {
        Side side = a == OLD ? Side.LEFT : Side.RIGHT;
        Editor editor;
        int index = a.line() - 1;
        if (viewer instanceof SimpleDiffViewer pair) {
            pair.setCurrentSide(side);
            editor = pair.getEditor(side);
        } else if (viewer instanceof UnifiedDiffViewer unified) {
            index = unified.transferLineToOnesideStrict(side, index);
            editor = unified.getEditor();
        } else editor = ((SimpleOnesideDiffViewer)viewer).getEditor();
        int start = editor.getDocument().getLineStartOffset(index);
        int end = editor.getDocument().getLineEndOffset(index);
        editor.getCaretModel().moveToOffset(end);
        var local = LocalReviewFile.atCaret(viewer);
        if (local.side()!=side || local.position().line!=a.line()-1 || local.position().column!=end-start
            || local.lineIn("inserted\n"+local.source().getText())!=a.line())
            throw new AssertionError("Local edit lost diff coordinates "+side+" "+local.position());
        java.util.function.Supplier<JComponent> thread = () -> {
            var inlays = editor.getInlayModel().getBlockElementsInRange(start, end, CodeReviewComponentInlayRenderer.class);
            if (inlays.size() != 1 || inlays.getFirst().getOffset() != end) throw new AssertionError("Inlay off line");
            return inlays.getFirst().getRenderer().getComponent();
        };
        var root = UIUtil.findComponentOfType(thread.get(),ReviewBody.class);
        link(thread.get(),"Ответы · 2").doClick(0);
        var bodies = UIUtil.findComponentsOfType(thread.get(),ReviewBody.class);
        if (bodies.size()!=3 || !bodies.contains(root) || opened!=null)
            throw new AssertionError("Missing or recreated inline discussion");
        link(thread.get(),"В ленте").doClick(0);
        if (!note(a).equals(opened)) throw new AssertionError("Wrong timeline target");
        opened = null;
        link(thread.get(),"Свернуть").doClick(0);
        if (!UIUtil.findComponentsOfType(thread.get(),ReviewBody.class).equals(List.of(root)))
            throw new AssertionError("Replies not collapsed");
        captured = null;
        link(thread.get(), "Решить").doClick(0);
        if (!a.equals(captured)) throw new AssertionError("Wrong resolve target");
        captured = null;
        link(thread.get(), "Ответить").doClick(0);
        if (!a.equals(captured) || !note(a).equals(replyTarget) || !SwingUtilities.isDescendingFrom(form, thread.get()))
            throw new AssertionError("Wrong reply target or placement");
        var reply = form;
        var previousClose = closeForm;
        var notes = viewer.getRequest().getUserData(ReviewDiff.SESSION).notes();
        var original=thread.get();
        toggleViewed();
        update.accept(notes);
        if (thread.get()!=original || UIUtil.findComponentOfType(header,com.intellij.ui.components.JBCheckBox.class).isSelected()!=viewed())
            throw new AssertionError("Viewed toggle rebuilt a discussion or lost its state");
        viewer.rediff();
        if (form != reply || reply.disposed != 0 || !SwingUtilities.isDescendingFrom(reply, thread.get())
            || !UIUtil.findComponentsOfType(thread.get(),ReviewBody.class).equals(bodies))
            throw new AssertionError("Reply editor lost during refresh");
        captured = null;
        if (viewer instanceof SimpleDiffViewer pair) pair.setCurrentSide(side);
        editor.getCaretModel().moveToOffset(start);
        link(header, "Комментировать строку").doClick(0);
        java.util.function.BooleanSupplier inline = () -> editor.getInlayModel()
            .getBlockElementsInRange(start,end,ComponentInlayRenderer.class).stream()
            .anyMatch(i -> i.getOffset()==end && SwingUtilities.isDescendingFrom(form,(Container)i.getRenderer().getComponent()));
        if (!a.equals(captured) || replyTarget != null || reply.getParent() != null || reply.disposed != 1
                || !inline.getAsBoolean()) throw new AssertionError("Wrong line editor");
        var lineEditor = form;
        previousClose.run();
        link(header, "Комментировать строку").doClick(0);
        if (form != lineEditor || !inline.getAsBoolean())
            throw new AssertionError("Duplicate or stale close affected current editor");
        closeForm.run();
        if (form.getParent() != null || form.disposed != 1) throw new AssertionError("Line editor still attached");
        link(thread.get(), "Ответить").doClick(0);
        closeForm.run();
        if (form.getParent() != null || form.disposed != 1) throw new AssertionError("Reply editor still attached");
        link(thread.get(), "Ответить").doClick(0);
        update.accept(List.of());
        if (form.getParent() != null || form.disposed != 1) throw new AssertionError("Missing discussion retained editor");
        var base = data;
        var draft = new Draft(91,0,"alice","pending","NORMAL",note(a).id(),"Alice",a);
        data = new ReviewData(base.row(),base.changes(),notes,List.of(),List.of(draft),true);
        update.accept(notes);
        if (link(thread.get(),"Решить")!=null) throw new AssertionError("Resolve with pending reply");
        clickDelete(deleteButton(thread.get()),TestDialog.YES);
        if (!draft.equals(deleted)) throw new AssertionError("Wrong reply draft");
        deleted = null;
        data = base;
        update.accept(notes);
    }

    private void checkDrafts(DiffViewerBase viewer,JComponent header,List<Note> notes,Anchor anchor) {
        var base = data;
        var line = new Draft(92,0,"alice","new note","NORMAL",0,"",anchor);
        var file = new Draft(93,0,"alice","file note","NORMAL",0,"",new Anchor(PATH,0,"","","base","head",false));
        var old = new Draft(94,0,"alice","stale","NORMAL",0,"",new Anchor(PATH,2,"TO","ADDED","base","old",false));
        data = new ReviewData(base.row(),base.changes(),notes,List.of(),List.of(line,file,old),true);
        update.accept(notes);
        checkNotes(viewer,notes.size()+1);
        var delete = deleteButton(header);
        clickDelete(delete,TestDialog.NO);
        if (deleted!=null) throw new AssertionError("Skipped draft confirmation");
        clickDelete(delete,TestDialog.YES);
        if (!file.equals(deleted)) throw new AssertionError("Wrong draft selected for deletion");
        data = base;
        update.accept(notes);
        checkNotes(viewer,notes.size());
        deleted = null;
        clickDelete(delete,TestDialog.YES);
        if (deleted!=null) throw new AssertionError("Deleted a stale draft");
    }

    private static InlineIconButton deleteButton(JComponent parent) {
        return UIUtil.findComponentsOfType(parent,InlineIconButton.class).stream()
            .filter(b -> "Удалить черновик".equals(b.getToolTipText())).findFirst().orElseThrow();
    }

    private static void clickDelete(InlineIconButton button, TestDialog answer) {
        dialog.set(answer);
        try { button.getActionListener().actionPerformed(new java.awt.event.ActionEvent(button,0,"delete")); }
        finally { dialog.set(TestDialog.DEFAULT); }
    }

    private static void checkNotes(DiffViewerBase viewer, int count) {
        List<Editor> editors = switch (viewer) {
            case SimpleDiffViewer pair -> List.of(pair.getEditor1(), pair.getEditor2());
            case UnifiedDiffViewer unified -> List.of(unified.getEditor());
            case SimpleOnesideDiffViewer single -> List.of(single.getEditor());
            default -> throw new AssertionError();
        };
        int found = editors.stream().mapToInt(e -> e.getInlayModel()
                .getBlockElementsInRange(0, e.getDocument().getTextLength(), ComponentInlayRenderer.class).size()).sum();
        if (found != count) throw new AssertionError("Expected " + count + " inlays, found " + found);
    }
}
