package dev.bbreview;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.ui.content.ContentFactory;
import com.intellij.ui.content.ContentManager;

import com.intellij.util.ui.JBUI;
import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;

public final class WindowSmoke {
    private static ReviewPanel panel;
    private static ReviewTimeline timeline;
    private static ContentManager manager;
    private static ReviewDetail detail;
    private static ReviewScenario interaction;

    private static Change file(String path, String kind) { return new Change(path,path,kind,"a","b"); }

    private static Pull pull(int id, Person author, Person reviewer) {
        return new Pull(id, 1, id==42 ? "[DEMO-42] Проверка пустых значений при импорте каталога" : "Проверка формата даты", """
            ## Что сделано

            - [x] Обработаны пустые строки
            - [x] Обновлены тесты и описание API

            **Задача** [DEMO-42](https://example.invalid/DEMO-42)

            ## Проверка

            - [ ] Проверить на стенде
            """, "OPEN",false,author,visual() && id==42
                ? List.of(reviewer, new Person("alex","Соколов-Александров Алексей Вячеславович","NEEDS_WORK"))
                : List.of(reviewer),
            visual() ? "feature/DEMO-42-improve-missing-value-handling" : "feature/DEMO-42","develop","head","target","TEST","demo-service",1736155800000L,
            "https://example.invalid",23,1736150400000L,123);
    }

    public static void start(Project project) throws Exception {
        // Metal's Ocean icons require a non-null component. The IDE tree painter passes null.
        if (UIManager.getLookAndFeel() instanceof javax.swing.plaf.metal.MetalLookAndFeel) {
            UIManager.put("Tree.expandedIcon",com.intellij.icons.AllIcons.General.ChevronDown);
            UIManager.put("Tree.collapsedIcon",com.intellij.icons.AllIcons.General.ChevronRight);
        }
        MarkdownTest.checkPane();
        checkThreads();
        manager=ContentFactory.getInstance().createContentManager(true,project);
        var window=(ToolWindow)Proxy.newProxyInstance(ToolWindow.class.getClassLoader(),new Class[]{ToolWindow.class},
            (obj,method,args) -> switch(method.getName()) {
                case "getContentManager" -> manager;
                case "setTitleActions" -> null;
                case "toString" -> "Synthetic Bitbucket";
                default -> throw new AssertionError(method.getName());
            });
        new ReviewWindow().createToolWindowContent(project,window);
        var home = manager.getContent(0);
        panel=(ReviewPanel)home.getComponent();
        if (home.isCloseable()) throw new AssertionError("Closable inbox");
        var c = new Connection("https://example.invalid","TEST","demo-service","alice",true,"","");
        var author = new Person("bob","Михаил Орлов","");
        var reviewer = new Person("alice","Громова Елена Ивановна","APPROVED");
        var p = pull(42,author,reviewer);
        var row = new Row(c,p,reviewer);
        var file = file("src/core/domains/plans/service.py","MODIFY");
        var changes = new Changes("base","head", List.of(file, file("src/core/domains/plans/schema.py","ADD"),
            file("src/core/domains/plans/model.py","MODIFY"),file("src/core/domains/plans/legacy.py","DELETE"),
            file("docs/index.md","MODIFY"),file("tests/integration/test_api/test_schema_with_extra_fields.py","MODIFY"),
            file("pyproject.toml","MODIFY")),false);
        if (visual()) {
            var files = new java.util.ArrayList<>(changes.files());
            for (int i=1;i<=105;i++) files.add(file("tests/unit/validation/test_missing_value_"+i+".py","ADD"));
            changes = new Changes("base","head",files,false);
        }
        var reply = new Note(12,1,author.name(),"Добавил проверку для пустого значения.",1736155200000L,false,false,null,List.of());
        var note = new Note(10,0,reviewer.name(),"Что произойдёт, если значение не задано?",1736154600000L,false,true,
            new Anchor(file.path(),128,"TO","ADDED","base","head",false),List.of(reply));
        var event = new ReviewEvent(1,1736155800000L,reviewer.name(),"APPROVED","");
        var data = new ReviewData(row,changes,List.of(note),List.of(event));

        var rows=ReviewPanel.class.getDeclaredField("rows");
        rows.setAccessible(true);
        rows.set(panel,List.of(row,new Row(c,pull(40,reviewer,author),reviewer)));
        if (panel.selected()!=null || panel.loadedRows().size()!=2 || panel.openLoaded(new Row(c,pull(99,author,reviewer),reviewer)))
            throw new AssertionError("Inbox exposed a current PR or accepted an unloaded PR");
        var inbox=ReviewPanel.class.getDeclaredField("inbox");
        inbox.setAccessible(true);
        var display=ReviewPanel.class.getDeclaredMethod("display",JComponent.class);
        display.setAccessible(true);
        display.invoke(panel,inbox.get(panel));
        var filter=ReviewPanel.class.getDeclaredMethod("filter");
        filter.setAccessible(true);
        filter.invoke(panel);
        ListSmoke.check(panel);
        if (visual()) {
            var queryField = ReviewPanel.class.getDeclaredField("query");
            queryField.setAccessible(true);
            var query = (JTextField)queryField.get(panel);
            query.setText("DEMO-909");
            snapshot(panel,"empty",360,360);
            query.setText("");
            panel.message("Обновление списка PR…",false);
            snapshot(panel,"refresh",280,360);
            var error=ReviewPanel.class.getDeclaredField("listError");
            var message=ReviewPanel.class.getDeclaredField("listStatus");
            error.setAccessible(true);
            message.setAccessible(true);
            error.setBoolean(panel,true);
            message.set(panel,"Не удалось получить список PR. Проверьте адрес сервера и подключение.");
            var storedRows = rows.get(panel);
            rows.set(panel,List.of());
            filter.invoke(panel);
            snapshot(panel,"error",280,360);
            error.setBoolean(panel,false);
            message.set(panel,"");
            rows.set(panel,storedRows);
            filter.invoke(panel);
        }
        TreeSmoke.start(project);
        var show=ReviewPanel.class.getDeclaredMethod("showDetail",ReviewData.class);
        show.setAccessible(true);
        show.invoke(panel,data);
        if (manager.getContentCount()!=2 || !manager.getSelectedContent().getDisplayName().equals("#42"))
            throw new AssertionError("Wrong tool window tab");
        detail=(ReviewDetail)manager.getSelectedContent().getComponent();
        if (!panel.active(detail) || panel.selected()!=detail || !detail.fullReview() || !detail.threadsAvailable())
            throw new AssertionError("Inactive detail");
        if (detail.commits()!=null || detail.checks()!=null || detail.openFile(file("outside.py","ADD")))
            throw new AssertionError("Exposed unavailable data or accepted a foreign file");
        var request = new AgentBridge(panel,AgentBridge.key(row),AgentBridge.Access.READ);
        if (request.file(file.path())!=file || request.thread(10)!=note) throw new AssertionError("Wrong PR");
        try {
            new AgentBridge(panel,AgentBridge.key(panel.loadedRows().get(1)),AgentBridge.Access.READ);
            throw new AssertionError("Accepted handle from a different PR");
        } catch (AgentBridge.Refused expected) { }
        try {
            request.thread(12);
            throw new AssertionError("Reply accepted as a thread root");
        } catch (AgentBridge.Refused expected) { }
        button(detail,"← К списку PR").doClick(0);
        if (manager.getSelectedContent()!=home) throw new AssertionError("Back link missed inbox");
        if (!panel.active(detail) || panel.selected()!=null || detail.openThread(note) || detail.markViewed(file,true))
            throw new AssertionError("Background tab must stay open but unavailable for agent actions");
        panel.activate(detail);
        var c1=new ReviewCommit("a".repeat(40),"b".repeat(40),"Handle empty values\n\nRead defaults","Anonymous",1736154600000L);
        var c2=new ReviewCommit("b".repeat(40),"c".repeat(40),"Update schema","Bob",1736154000000L);
        detail.setCommits(List.of(c1,c2));
        detail.setChecks(List.of(new BuildCheck("unit","SUCCESSFUL","https://example.invalid/build"),new BuildCheck("lint","FAILED","file:///noop")));
        if (detail.commits().size()!=2 || detail.checks().size()!=2) throw new AssertionError("Missing cached PR metadata");
        timeline=(ReviewTimeline)detail.newTimeline();
    }

    private static int phase = -4;
    private static int resizeStep;
    private static final int[] WIDTHS = {280,360,480,640};
    private static Settings.Data original;
    private static ReviewData saved;
    private static com.intellij.openapi.editor.Editor editor;
    private static final String REPLY = "Проверено\nМожно закрывать";

    static com.intellij.openapi.editor.Editor editorIn(JComponent root) {
        for (var item : com.intellij.openapi.editor.EditorFactory.getInstance().getAllEditors()) {
            if (SwingUtilities.isDescendingFrom(item.getComponent(),root)) return item;
        }
        throw new AssertionError("Native editor missing");
    }

    private static void checkThreads() throws Exception {
        var type=com.intellij.collaboration.ui.codereview.CodeReviewChatItemUIUtil.ComponentType.FULL_SECONDARY;
        var last=new Note(6,0,"Борис","Исправил в последнем коммите.",0,false,true,null,List.of());
        java.util.ArrayList<Note> notes=new java.util.ArrayList<>();
        for (int i=2;i<=5;i++) notes.add(new Note(i,0,"Анна","Ответ "+i,0,false,true,null,
            i==5 ? List.of(last) : List.of()));
        var built=new java.util.ArrayList<Long>();
        var replies=ThreadUi.replies(notes,type,n -> { built.add(n.id()); return Ui.text(n.text()); });
        var feed=com.intellij.collaboration.ui.CollaborationToolsUIUtilKt.VerticalListPanel(12);
        var first=ThreadUi.frame(replies,false,false);
        var second=ThreadUi.frame(ThreadUi.card("Алексей",0,Ui.text("Здесь нужен тест."),type,false),false,true);
        var base = com.intellij.util.ui.UIUtil.getPanelBackground();
        Color chosen = second.getBackground();
        int separation = Math.max(Math.abs(base.getRed()-chosen.getRed()),
            Math.max(Math.abs(base.getGreen()-chosen.getGreen()),Math.abs(base.getBlue()-chosen.getBlue())));
        if (first.getBackground().getRGB()==chosen.getRGB() || visual() && separation<10)
            throw new AssertionError("Focused discussion lost its highlight");
        feed.add(first);
        feed.add(second);
        snapshot(feed,"threads",410,355);
        var more=com.intellij.util.ui.UIUtil.findComponentOfType(replies,AbstractButton.class);
        if (!built.equals(List.of(2L,6L)) || more==null || !more.getText().contains("3"))
            throw new AssertionError("Unexpected fold state");
        more.doClick(0);
        if (!built.equals(List.of(2L,6L,3L,4L,5L))) throw new AssertionError("Hidden replies missing");
        snapshot(feed,"expanded",410,410);
        System.out.println("WindowSmoke | distinct threads, lazy native fold and nested replies OK");
    }

    private static void checkSnippet() throws Exception {
        var scope = CommentEditor.uiScope();
        try {
            var n = saved.notes().getFirst();
            var a = n.anchor();
            var diff = new FileDiff(saved.file(a),"","\n".repeat(127)+"return value",List.of(a),false);
            var view = ReviewSnippet.create(scope,panel.project,ReviewSnippet.hunk(diff,a),a);
            if (view==null) throw new AssertionError("Missing timeline diff");
            snapshot(view,"snippet",480,65);
            if (!editorIn(view).isViewer() || !editorIn(view).getDocument().getText().equals("return value"))
                throw new AssertionError("Timeline editor is not the expected viewer");
        } finally {
            kotlinx.coroutines.CoroutineScopeKt.cancel(scope,(java.util.concurrent.CancellationException)null);
        }
    }

    private static String repliesLabel() {
        return com.intellij.collaboration.messages.CollaborationToolsBundle.message("review.comments.replies.action",1);
    }

    // Give the IDE's HTML title a complete event-loop turn after every resize.
    private static boolean resizing(String name,int lastWidth,int height) throws Exception {
        if (!visual() || resizeStep>WIDTHS.length*2+1) return false;
        int i = resizeStep/2;
        int w = i==WIDTHS.length ? lastWidth : WIDTHS[i];
        if (resizeStep++%2==0) {
            detail.setSize(JBUI.scale(w),JBUI.scale(height));
            layout(detail);
        } else {
            // The async tree may scroll its selected child to the top during resize.
            // Compare the same viewport, including the first folder, across runs.
            if (detail.files.tree().getParent() instanceof JViewport viewport)
                viewport.setViewPosition(new Point());
            render(detail,name+"-"+w,JBUI.scale(w),JBUI.scale(height));
            var title = com.intellij.util.ui.UIUtil.findComponentOfType(detail.header.top,JEditorPane.class);
            if (title==null || title.getHeight()<title.getPreferredSize().height)
                throw new AssertionError("Wrapped PR title is clipped at "+w);
        }
        return true;
    }

    // Called on the EDT. Return the outstanding condition, or null once all assertions have passed.
    public static String poll() throws Exception {
        if (phase<=-2 && !TreeSmoke.ready()) return "test change tree, phase " + phase;
        if (phase<0 && !detail.files.ready()) return "PR change tree, phase " + phase;
        if (phase==-3) {
            String pending = EditorSmoke.pendingBlock();
            if (pending!=null) return pending;
        }
        return finish() ? null : "review UI phase " + phase + ", resize step " + resizeStep;
    }

    private static boolean finish() throws Exception {
        if (phase==-4) {
            // Deliver the initial hierarchy and resize events before measuring wrapped HTML.
            detail.addNotify();
            snapshot(detail,"first-layout",315,740);
            EditorSmoke.requestVisibleBlock();
            phase=-3;
            return false;
        }
        if (phase==-3) {
            if (resizing("detail",315,740)) return false;
            TreeSmoke.check();
            checkCombinedAction();
            snapshot(panel,"list",365,480);
            snapshot(detail,"detail",315,740);
            var nativeTitle=com.intellij.util.ui.UIUtil.findComponentOfType(detail.header.top,JEditorPane.class);
            if (nativeTitle==null || nativeTitle.getHeight()<nativeTitle.getPreferredSize().height)
                throw new AssertionError("Wrapped PR title is clipped");
            detail.removeNotify();
            var c=detail.header.getReviewCommits().getValue().getFirst();
            detail.showComparison(c,new Changes(c.parent(),c.id(),List.of(detail.data.changes().files().getFirst()),false,true));
            phase=-2;
            return false;
        }
        if (phase==-2) {
            TreeSmoke.finish();
            if (detail.files.ordered().size()!=1 || detail.header.getSelectedCommitIndex().getValue()!=0 || detail.fullReview())
                throw new AssertionError("Wrong single commit scope");
            snapshot(detail,"commit",320,720);
            detail.header.selectCommit(-1);
            phase=-1;
            return false;
        }
        if (phase==-1) {
            if (detail.files.ordered().size()!=(visual()?112:7) || detail.header.getSelectedCommit().getValue()!=null || !detail.fullReview())
                throw new AssertionError("Full change list was not restored");
            System.out.println("WindowSmoke | commit selection, return to full diff and CI panel OK");
            checkPages();
            phase=0;
        }
        if (phase==1) {
            if (interaction!=null) {
                if (!interaction.step()) return false;
                interaction=null;
            }
            var replies = button(timeline,repliesLabel());
            if (replies==null) return false;
            replies.doClick(0);
            phase=2;
            return false;
        }
        if (phase==2) {
            var send = button(timeline,"В черновики");
            if (send==null) return false;
            if (!(send instanceof com.intellij.ui.components.JBOptionButton option)
                || option.getOptions().length!=1 ||
                !"Опубликовать сразу".equals(option.getOptions()[0].getValue(Action.NAME))
                || option.isEnabled() || button(timeline,"Решить")==null)
                throw new AssertionError("Unexpected actions on an empty draft");
            if (button(timeline,"Файл…")!=null) throw new AssertionError("Unexpected attachment upload action");
            snapshot(timeline,"reply",768,960);
            var editorPanel=com.intellij.util.ui.UIUtil.findComponentOfType(timeline,CommentEditor.class);
            snapshot(editorPanel,"composer",256,124);
            for (var b : List.of(send,button(timeline,"Решить"))) {
                var rect=SwingUtilities.convertRectangle(b.getParent(),b.getBounds(),editorPanel);
                if (rect.width<=0 || rect.x<0 || rect.x+rect.width>editorPanel.getWidth())
                    throw new AssertionError("Composer clipped "+b.getText()+" "+rect);
            }
            editor=editorIn(timeline);
            com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction(panel.project,
                () -> com.intellij.openapi.editor.EditorModificationUtil.insertStringAtCaret(editor,REPLY));
            if (!editor.getDocument().getText().equals(REPLY) || editor.getCaretModel().getOffset()!=REPLY.length())
                throw new AssertionError("Plain text input");
            phase=3;
            return false;
        }
        if (phase==3) {
            if (!button(timeline,"В черновики").isEnabled()) return false;
            MarkdownTest.verifyPreview();
            snapshot(timeline,"reply-text",768,960);
            button(timeline,"Свернуть").doClick(0);
            if (button(timeline,"В черновики")!=null) throw new AssertionError("Editor retained on collapse");
            if (!detail.unsent.containsValue(REPLY)) throw new AssertionError("Lost in-progress text");
            phase=4;
            return false;
        }
        if (phase==4) {
            if (!editor.isDisposed()) return false;
            button(timeline,repliesLabel()).doClick(0);
            phase=5;
            return false;
        }
        if (phase==5) {
            if (!editorIn(timeline).getDocument().getText().equals(REPLY)) return false;
            if (editorIn(timeline).isViewer()) throw new AssertionError("Native input is read-only");
            Disposer.dispose(timeline);
            checkSnippet();
            var n=saved.notes().getFirst();
            var closed=new Note(n.id(),1,n.author(),n.text(),n.created(),true,true,n.anchor(),n.replies());
            detail.update(new ReviewData(saved.row(),saved.changes(),List.of(closed),saved.events(),List.of(),true));
            timeline = new ReviewTimeline(detail,null);
            phase=6;
            return false;
        }
        if (phase==6) {
            var replies=button(timeline,repliesLabel());
            if (replies==null) return false;
            snapshot(timeline,"resolved",768,740);
            replies.doClick(0);
            if (button(timeline,"В черновики")!=null || button(timeline,"Открыть обсуждение")==null)
                throw new AssertionError("Resolved thread must be reopened before replying");
            Disposer.dispose(timeline);
            System.out.println("WindowSmoke | native input, text restoration, viewer and resolved state OK");
            checkDrafts();
            phase=7;
            resizeStep=0;
            detail.addNotify();
            return false;
        }
        if (phase==7) {
            if (resizing("writer",290,720) || !hasHtml(timeline)) return false;
            try {
                snapshot(detail,"writer",290,720);
                if (visual()) snapshot(timeline,"pending",680,980);
            } finally {
                detail.removeNotify();
                Disposer.dispose(timeline);
                Settings.get().loadState(original);
                detail.update(saved);
            }
            return finishChecks();
        }
        if (!hasHtml(timeline)) return false;
        snapshot(timeline,"timeline",720,740);
        if (button(timeline,repliesLabel())==null) return false;
        button(timeline,repliesLabel()).doClick(0);
        button(timeline,"Свернуть").doClick(0);
        button(timeline,"Обсуждения · 1").doClick(0);
        button(timeline,"Все события").doClick(0);
        Disposer.dispose(timeline);
        saved=detail.data;
        original=Settings.get().getState();
        var settings=original.copy();
        var c=saved.connection();
        settings.accounts.add(new Settings.Account(c.server(),c.login(),true));
        settings.insecureServers.add(c.server());
        Settings.get().loadState(settings);
        detail.update(new ReviewData(saved.row(),saved.changes(),saved.notes(),saved.events(),List.of(),true));
        timeline = new ReviewTimeline(detail,null);
        interaction = new ReviewScenario(detail);
        phase=1;
        return false;
    }

    private static void checkCombinedAction() throws Exception {
        if (!ReviewCombined.supported()) {
            var fallback = button(detail,"Открыть файл");
            if (!fallback.isEnabled() || !fallback.getToolTipText().contains("2025.1.1"))
                throw new AssertionError("Expected the file diff action on the first 251 build");
            System.out.println("WindowSmoke | 2025.1 single-file diff action OK");
            return;
        }
        var action=button(detail,"Общий дифф");
        if (!(action instanceof com.intellij.ui.components.ActionLink) || !action.isEnabled())
            throw new AssertionError("Missing combined diff command");
        var files=detail.files.ordered();
        var selected=files.get(2);
        detail.files.select(selected);
        var tabs=ReviewEditors.class.getDeclaredField("tabs");
        tabs.setAccessible(true);
        var open=(List<?>)tabs.get(panel.editors);
        int count=open.size();
        action.doClick(0);
        if (open.size()!=count+1) throw new AssertionError("Combined command did not open an editor");
        var tab=(com.intellij.openapi.vfs.VirtualFile)open.getLast();
        var provider=new ReviewEditors.Provider();
        var editor=provider.createEditor(panel.project,tab);
        try {
            var view=(ReviewCombined)editor.getComponent().getComponent(0);
            var processor=view.processor;
            if (processor.getBlocks().size()!=files.size() || view.currentBlock()!=processor.getBlocks().get(2))
                throw new AssertionError("Combined diff did not start at selection");
            detail.files.tree().clearSelection();
            action.doClick(0);
            if (open.size()!=count+1 || open.getLast()!=tab || view.currentBlock()!=processor.getBlocks().getFirst())
                throw new AssertionError("Empty selection or repeated command failed");
        } finally { provider.disposeEditor(editor); }
        if (!tab.isValid() || provider.accept(panel.project,tab) || editor.isValid() || open.size()!=count)
            throw new AssertionError("Stale combined mode after close");
        System.out.println("WindowSmoke | combined command, selection, fallback, tab reuse and close OK");
    }

    private static void checkPages() {
        var original=detail.data;
        var events=new java.util.ArrayList<ReviewEvent>();
        for(int i=1;i<=35;i++) events.add(new ReviewEvent(i,1000L*i,"User","UPDATED",""));
        detail.update(new ReviewData(original.row(),original.changes(),original.notes(),events));
        if (detail.commits()!=null || detail.checks()!=null) throw new AssertionError("Retained stale PR metadata");
        var paged=new ReviewTimeline(detail,original.notes().getFirst());
        try {
            var back=button(paged,"← Предыдущие события");
            if (back==null || button(paged,"Следующие события →")!=null)
                throw new AssertionError("Wrong page for focused note");
            back.doClick(0);
            button(paged,"Следующие события →").doClick(0);
            button(paged,"Обсуждения · 1").doClick(0);
            if (button(paged,"← Предыдущие события")!=null || button(paged,"Следующие события →")!=null)
                throw new AssertionError("Filtered timeline kept stale pages");
            System.out.println("WindowSmoke | focused thread, paged events and filter OK");
        } finally {
            Disposer.dispose(paged);
            detail.update(original);
        }
    }

    private static boolean finishChecks() {
        if (!manager.removeContent(manager.getSelectedContent(),true) || panel.active(detail))
            throw new AssertionError("Closed tab retained");
        Disposer.dispose(manager);
        System.out.println("WindowSmoke | list, detail, tab switching, Markdown and cleanup OK");
        return true;
    }

    // The headless dialog peer has no native content pane.
    private static String actionName(PublishDialog dialog) throws ReflectiveOperationException {
        var getter = com.intellij.openapi.ui.DialogWrapper.class.getDeclaredMethod("getOKAction");
        getter.setAccessible(true);
        return (String)((Action)getter.invoke(dialog)).getValue(Action.NAME);
    }

    private static void checkDrafts() throws Exception {
        var data = saved;
        var c = data.connection();
        var user = data.row().me();
        var root = data.notes().getFirst();
        var reply = new Draft(701,0,user.slug(),"Проверил обработку пустого значения.","NORMAL",
            root.replies().getFirst().id(),root.author(),root.anchor());
        var general = new Draft(702,0,user.slug(),"Проверил остальные изменения.","NORMAL",0,"",null);
        detail.update(new ReviewData(data.row(),data.changes(),data.notes(),data.events(),List.of(reply,general),true));
        var preview = new PublishDialog(detail);
        try {
            if (!"Опубликовать всё (2)".equals(actionName(preview))) throw new AssertionError("Missing publication count");
            var contents = preview.createCenterPanel();
            if (deletes(contents)!=2) throw new AssertionError("Preview missing per-draft delete");
            snapshot(contents,"publish",570,550);
        } finally { preview.doCancelAction(); }
        timeline = new ReviewTimeline(detail,root);
        if (button(timeline,"Решить")!=null || deletes(timeline)!=2) throw new AssertionError("Resolve before publishing a reply");
        var own = new Row(c,data.pull(),data.pull().author());
        if (new ReviewData(own,data.changes(),data.notes()).canDecide()) throw new AssertionError("Own decision allowed");
        System.out.println("WindowSmoke | server draft default, preview, pending thread, author checks OK");
    }

    private static int deletes(Container c) {
        int count=0;
        for (Component child : c.getComponents()) if (child instanceof JComponent box) {
            if ("Удалить черновик".equals(box.getToolTipText())) count++;
            count+=deletes(box);
        }
        return count;
    }

    static AbstractButton button(Container c, String text) {
        for (Component child : c.getComponents()) {
            if (child instanceof AbstractButton button && text.equals(button.getText())) return button;
            if (child instanceof Container box) {
                var result = button(box,text);
                if (result != null) return result;
            }
        }
        return null;
    }

    static boolean hasHtml(Container c) {
        if (c instanceof JEditorPane pane && pane.getText().contains("DEMO-42")) return true;
        for (Component child : c.getComponents()) if (child instanceof Container box && hasHtml(box)) return true;
        return false;
    }

    static void layout(Container c) {
        c.doLayout();
        for (Component child : c.getComponents()) if (child instanceof Container box) layout(box);
    }

    static boolean visual() { return System.getProperty("review.theme")!=null; }

    static void snapshot(JComponent panel,String name,int width,int height) throws Exception {
        if (visual()) {
            switch (name) {
                case "list" -> {
                    for (int w : new int[]{280,360,480,640})
                        render(panel,name+"-"+w,JBUI.scale(w),JBUI.scale(height));
                }
                case "timeline", "reply-text", "resolved" -> {
                    for (int w : new int[]{360,480})
                        render(panel,name+"-"+w,JBUI.scale(w),JBUI.scale(1040));
                }
            }
        }
        render(panel,name,JBUI.scale(width),JBUI.scale(height));
    }

    static void render(JComponent panel,String name,int width,int height) throws Exception {
        boolean mounted = panel.isDisplayable();
        if (!mounted) panel.addNotify();
        panel.setSize(width,height);
        panel.validate();
        for(int i=0;i<5;i++) layout(panel);
        String output = System.getProperty("review.preview");
        if (output == null) return;
        var image = new BufferedImage(width,height,BufferedImage.TYPE_INT_RGB);
        var g=image.createGraphics();
        g.setColor(panel.getBackground());
        g.fillRect(0,0,width,height);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        panel.paint(g);
        if (name.startsWith("reply-text-") && panel instanceof JScrollPane scroll) {
            var viewport = scroll.getViewport();
            for (String action : List.of("Решить","В черновики")) {
                var control = button(panel,action);
                var rect = SwingUtilities.convertRectangle(control.getParent(),control.getBounds(),viewport);
                if (rect.width<=0 || rect.x<0 || rect.getMaxX()>viewport.getWidth())
                    throw new AssertionError(name+" clipped "+action+" at "+rect+" vs "+viewport.getWidth());
            }
        }
        if (!mounted) panel.removeNotify();
        g.dispose();
        ImageIO.write(image,"png",Path.of(output,name+".png").toFile());
    }
}
