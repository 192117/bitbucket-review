package dev.bbreview;

import com.intellij.collaboration.ui.CollaborationToolsUIUtil;
import com.intellij.collaboration.ui.codereview.CodeReviewChatItemUIUtil.ComponentType;
import com.intellij.collaboration.ui.codereview.editor.EditorComponentInlaysUtilKt;
import com.intellij.diff.DiffContext;
import com.intellij.diff.DiffExtension;
import com.intellij.diff.FrameDiffTool;
import com.intellij.diff.requests.DiffRequest;
import com.intellij.diff.tools.fragmented.UnifiedDiffViewer;
import com.intellij.diff.tools.util.base.DiffViewerBase;
import com.intellij.diff.tools.util.base.DiffViewerListener;
import com.intellij.diff.tools.util.side.OnesideTextDiffViewer;
import com.intellij.diff.tools.util.side.TwosideTextDiffViewer;
import com.intellij.diff.util.Side;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonShortcuts;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.event.EditorMouseEvent;
import com.intellij.openapi.editor.event.EditorMouseMotionListener;
import com.intellij.openapi.editor.markup.GutterIconRenderer;
import com.intellij.openapi.editor.markup.HighlighterLayer;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.keymap.KeymapUtil;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.Disposer;
import com.intellij.ui.components.ActionLink;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.WrapLayout;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.intellij.collaboration.ui.CollaborationToolsUIUtilKt.VerticalListPanel;
import static dev.bbreview.ReviewStyle.*;

/** Activates exclusively on this plugin's own requests. */
public final class ReviewDiffExtension extends DiffExtension {
    @Override public void onViewerCreated(FrameDiffTool.DiffViewer viewer, DiffContext context, DiffRequest request) {
        ReviewDiff.Session session = request.getUserData(ReviewDiff.SESSION);
        if (session != null && viewer instanceof DiffViewerBase base) {
            base.addListener(new View(base, session));
        }
    }

    private static final class View extends DiffViewerListener implements EditorMouseMotionListener {
        // Keep source visible below file comments. Smaller code panes use the full-width reply row.
        private static final int FILE_COMMENTS_MAX_HEIGHT = 230;
        private static final int INLINE_FORM_MIN_WIDTH = 256;
        private final DiffViewerBase viewer;
        private final ReviewDiff.Session session;
        private final ReviewDiff.Actions actions;
        private final JPanel header = new JPanel();
        private final com.intellij.ui.components.JBCheckBox seen = new com.intellij.ui.components.JBCheckBox("Просмотрено");
        private final List<Inlay<?>> inlays = new ArrayList<>();
        private final List<RangeHighlighter> markers = new ArrayList<>();
        private final List<Editor> editors;
        // Recreate inlays on rediff, but retain Markdown panes and loaded images for the same snapshot.
        private final Map<Long,JComponent> bodies = new HashMap<>();
        private final Set<Long> expanded = new HashSet<>();
        private Disposable bodyLifetime = Disposer.newDisposable();
        private ReviewData data;
        private List<Note> notes;
        private Runnable unsubscribe = () -> {};
        private RangeHighlighter plus;
        private Anchor hovering;
        private Composer composer;
        private boolean ready;
        private boolean showThreads = true;
        private boolean inlineAvailable = true;

        View(DiffViewerBase viewer, ReviewDiff.Session session) {
            this.viewer = viewer;
            this.session = session;
            actions = session.actions();
            notes = session.notes();
            editors = switch (viewer) {
                case UnifiedDiffViewer unified -> List.of(unified.getEditor());
                case TwosideTextDiffViewer pair -> List.of(pair.getEditor1(), pair.getEditor2());
                case OnesideTextDiffViewer single -> List.of(single.getEditor());
                default -> List.of();
            };
            header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
            viewer.getComponent().putClientProperty(ReviewDiff.SESSION, header);
        }

        @Override protected void onInit() {
            if (canComment()) for (Editor editor : editors) editor.addEditorMouseMotionListener(this);
            for (Editor editor : editors) {
                var code = editor.getContentComponent();
                new DumbAwareAction("Редактировать") {
                    @Override public ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.EDT; }
                    @Override public void update(AnActionEvent e) {
                        // Embedded reply editors are descendants of the code component.
                        e.getPresentation().setEnabled(code.isFocusOwner() && canEdit());
                    }
                    @Override public void actionPerformed(AnActionEvent e) { if (code.isFocusOwner()) edit(); }
                }.registerCustomShortcutSet(CommonShortcuts.getEditSource(),code,viewer);
            }
            seen.addActionListener(e -> { if (actions.active()) actions.toggleViewed(); });
            data = actions.data();
            render();
            unsubscribe = actions.observe(updated -> {
                if (!viewer.isDisposed()) {
                    ReviewData next = actions.active() ? actions.data() : null;
                    if (next!=null && next==data && notes.equals(updated)) {
                        // Marking files does not require rebuilding every open thread and input field.
                        seen.setSelected(actions.viewed());
                        return;
                    }
                    Disposer.dispose(bodyLifetime);
                    bodies.clear();
                    bodyLifetime = Disposer.newDisposable();
                    data = next;
                    notes = updated;
                    render();
                }
            });
        }

        @Override protected void onBeforeRediff() {
            ready = false;
            clear();
        }

        @Override protected void onAfterRediff() {
            ready = true;
            render();
        }

        @Override protected void onDispose() {
            ready = false;
            unsubscribe.run();
            if (canComment()) for (Editor editor : editors) editor.removeEditorMouseMotionListener(this);
            dismiss();
            clear();
            Disposer.dispose(bodyLifetime);
            bodies.clear();
            viewer.getComponent().putClientProperty(ReviewDiff.SESSION, null);
        }

        private void clear() {
            hidePlus();
            if (composer != null) composer.detach();
            for (Inlay<?> inlay : inlays) if (inlay.isValid()) Disposer.dispose(inlay);
            for (RangeHighlighter marker : markers) if (marker.isValid()) marker.dispose();
            inlays.clear();
            markers.clear();
        }

        private boolean canComment() {
            return session.writable() && session.lines().commentable();
        }

        private boolean canEdit() {
            return ready && !viewer.isDisposed() && actions.active() && data!=null && !data.connection().root().isBlank();
        }

        private void edit() {
            if (!canEdit()) return;
            var target = LocalReviewFile.atCaret(viewer);
            actions.edit(() -> { if (!viewer.isDisposed() && actions.active()) target.open(viewer,session); });
        }

        private final class Composer {
            final Anchor line;
            final Note parent;
            final JComponent form;
            boolean restoreFocus = true;

            Composer(Anchor line, Note parent) {
                this.line = line;
                this.parent = parent;
                form = actions.compose(line, parent, () -> {
                    // A late completion of an earlier submission must not close a newer editor.
                    if (composer != this || viewer.isDisposed()) return;
                    dismiss();
                    render();
                });
            }

            boolean repliesTo(Note note) {
                return parent != null && !note.resolved() && parent.id() == note.id()
                        && parent.anchor().equals(note.anchor());
            }

            void detach() {
                if (form.getParent() == null) return;
                var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
                if (focus != null && SwingUtilities.isDescendingFrom(focus, form)) restoreFocus = true;
                form.getParent().remove(form);
            }

            void focus() {
                restoreFocus = false;
                SwingUtilities.invokeLater(() -> {
                    if (composer != this || viewer.isDisposed() || !form.isShowing()) return;
                    form.scrollRectToVisible(new Rectangle(form.getSize()));
                    form.requestFocusInWindow();
                });
            }
        }

        private void dismiss() {
            if (composer == null) return;
            var old = composer;
            composer = null;
            old.detach();
            if (old.form instanceof com.intellij.openapi.Disposable disposable) Disposer.dispose(disposable);
        }

        private void compose(Anchor line, Note parent) {
            if (viewer.isDisposed() || !session.writable() || !actions.active()) return;
            if (composer != null && (line != null ? line.equals(composer.line) : composer.repliesTo(parent))) {
                composer.focus();
                return;
            }
            var next = new Composer(line, parent);
            if (next.form == null) return;
            dismiss();
            composer = next;
            if (parent!=null) expanded.add(parent.id());
            render();
        }

        private void render() {
            clear();
            header.removeAll();
            JPanel controls = new JPanel(new WrapLayout(FlowLayout.LEADING,px(GAP),px(TIGHT)));
            controls.setAlignmentX(0f);
            header.add(controls);
            if (!actions.active()) {
                dismiss();
                controls.setLayout(new BorderLayout());
                controls.setBorder(JBUI.Borders.empty(RELATED,GAP));
                controls.add(Ui.text("Этот снимок PR устарел. Откройте актуальный файл в Bitbucket Pull Requests."));
            } else {
                var position = Ui.plain(actions.position());
                position.setToolTipText("Положение в списке файлов");
                controls.add(Ui.bar(Ui.icon(AllIcons.Actions.Back,"Предыдущий файл", () -> actions.adjacent(-1)),
                    position,Ui.icon(AllIcons.Actions.Forward,"Следующий файл", () -> actions.adjacent(1))));
                seen.setSelected(actions.viewed());
                controls.add(seen);
                if (!editors.isEmpty()) {
                    var edit = link("Редактировать",this::edit);
                    edit.setIcon(AllIcons.Actions.EditSource);
                    edit.setEnabled(canEdit());
                    String keys = KeymapUtil.getShortcutsText(CommonShortcuts.getEditSource().getShortcuts());
                    String description = "DELETE".equals(session.file().type())
                        ? "Файл удалён в PR. Открыть локальную копию, если она сохранилась"
                        : "Открыть локальный файл с выбором ветки";
                    edit.setToolTipText(data==null || data.connection().root().isBlank()
                        ? "Выберите локальный Git-репозиторий в настройках Bitbucket."
                        : description + (keys.isBlank() ? "" : " · "+keys));
                    controls.add(edit);
                }
                if (canComment() && !editors.isEmpty()) {
                    controls.add(link("Комментировать строку", this::commentAtCaret));
                } else if (session.truncated()) {
                    controls.add(new JLabel("Сервер вернул неполный дифф. Только просмотр."));
                } else if (!session.writable()) {
                    JLabel readOnly = new JLabel(AllIcons.Diff.Lock);
                    readOnly.setToolTipText("Только просмотр. Запись включается в настройках аккаунта Bitbucket.");
                    controls.add(readOnly);
                }
                var drafts = drafts().stream().filter(d -> d.parentId()==0 && data.current(d.anchor())
                        && session.lines().matches(d.anchor())).toList();
                if (!notes.isEmpty() || !drafts.isEmpty()) {
                    controls.add(link(showThreads ? "Свернуть обсуждения" : "Развернуть обсуждения", () -> {
                        showThreads = !showThreads;
                        render();
                    }));
                }
                if (composer != null && composer.parent != null && notes.stream().noneMatch(composer::repliesTo))
                    dismiss();
                boolean inlineReply = false;
                var fileThreads = VerticalListPanel(GAP);
                for (Note note : notes) {
                    Anchor a = note.anchor();
                    if (!session.lines().matches(a)) continue;
                    JComponent reply = composer != null && composer.repliesTo(note) ? composer.form : null;
                    if (a.line() == 0) {
                        if (showThreads) {
                            fileThreads.add(thread(note, reply));
                            inlineReply |= reply != null;
                        }
                    } else if (ready) {
                        inlineReply |= place(a, note, reply);
                    }
                }
                if (showThreads) for (Draft draft : drafts) {
                    Anchor a = draft.anchor();
                    if (a.line()==0) fileThreads.add(draftBlock(draft,true));
                    else if (ready) place(a,null,ThreadUi.frame(draftBlock(draft,false),false,false));
                }
                if (fileThreads.getComponentCount()>0) {
                    var files = Ui.scroll(fileThreads);
                    files.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
                    var block = CollaborationToolsUIUtil.INSTANCE.wrapWithLimitedSize(files,null,FILE_COMMENTS_MAX_HEIGHT);
                    block.setAlignmentX(0f);
                    header.add(block);
                }
                if (composer != null) {
                    if (composer.line != null && ready)
                        inlineReply = place(composer.line, null, composer.form);
                    if (!inlineReply) {
                        composer.form.setAlignmentX(0f);
                        header.add(composer.form, 1);
                    }
                    if (composer.restoreFocus) composer.focus();
                }
                if (!inlineAvailable) controls.add(new JLabel("Обсуждения доступны по значкам слева от кода."));
            }
            header.revalidate();
            header.repaint();
        }

        private List<Draft> drafts() {
            if (!session.writable() || data==null || !data.draftsAvailable() || data.changes().range()
                    || data.row().me()==null) return List.of();
            return data.drafts();
        }

        private JComponent body(long id, String text) {
            return bodies.computeIfAbsent(id, key -> ReviewBody.create(viewer.getProject(),data,text,bodyLifetime));
        }

        private JComponent draftBlock(Draft draft,boolean showPlace) {
            ReviewData current = data;
            return DraftCard.create(current,draft,showPlace,() -> {
                if (!viewer.isDisposed() && actions.active() && current==actions.data()) actions.deleteDraft(draft);
            },body(-draft.id(),draft.text()));
        }

        private JComponent thread(Note note, JComponent reply) {
            var content = VerticalListPanel(RELATED);
            var first = body(note.id(),note.text());
            content.add(ThreadUi.card(note.author(),note.created(),first,ComponentType.COMPACT,note.resolved()));
            var replies = ThreadUi.flatten(note.replies());
            boolean open = expanded.contains(note.id());
            if (open && !replies.isEmpty()) {
                var responsePanel = ThreadUi.replies(note.replies(),ComponentType.COMPACT,n -> body(n.id(),n.text()));
                responsePanel.setBorder(JBUI.Borders.emptyLeft(ComponentType.COMPACT.getContentLeftShift()));
                content.add(responsePanel);
            }
            boolean pending = actions.pendingReply(note);
            for (var draft : drafts()) {
                if (note.contains(draft.parentId())) {
                    var block = draftBlock(draft,false);
                    block.setBorder(JBUI.Borders.empty(RELATED,ComponentType.COMPACT.getFullLeftShift(),RELATED,GAP));
                    content.add(block);
                    pending = true;
                }
            }

            int gap = inset();
            var links = new JPanel(new WrapLayout(FlowLayout.LEADING,px(gap),px(TIGHT)));
            links.setOpaque(false);
            links.setMinimumSize(JBUI.emptySize());
            links.setBorder(JBUI.Borders.empty(0,ComponentType.COMPACT.getFullLeftShift()-gap,RELATED,0));
            if (!replies.isEmpty() || reply!=null) {
                links.add(link(open ? "Свернуть" : "Ответы · "+replies.size(),() -> {
                    if (open) {
                        expanded.remove(note.id());
                        if (composer!=null && composer.repliesTo(note)) dismiss();
                    } else expanded.add(note.id());
                    render();
                }));
            }
            if (reply==null && session.writable() && !note.resolved())
                links.add(link("Ответить", () -> compose(null,note)));
            if (reply==null && session.writable() && note.transitionable() && !pending)
                links.add(link(note.resolved() ? "Открыть снова" : "Решить", () -> actions.resolve(note)));
            links.add(link("В ленте", () -> actions.open(note)));
            content.add(links);
            if (reply!=null) content.add(reply);
            return ThreadUi.frame(content,note.resolved(),reply!=null);
        }

        private ActionLink link(String text, Runnable action) {
            var link = new ActionLink(text);
            link.addActionListener(e -> { if (!viewer.isDisposed() && actions.active()) action.run(); });
            return link;
        }

        private boolean place(Anchor a, Note note, JComponent reply) {
            Side side = ReviewDiff.side(a);
            int line = a.line() - 1;
            Editor editor;
            if (viewer instanceof UnifiedDiffViewer unified) {
                editor = unified.getEditor();
                line = unified.transferLineToOnesideStrict(side, line);
            } else if (viewer instanceof TwosideTextDiffViewer pair) {
                editor = pair.getEditor(side);
            } else if (viewer instanceof OnesideTextDiffViewer single && single.getSide() == side) {
                editor = single.getEditor();
            } else return false;
            if (line < 0 || line >= editor.getDocument().getLineCount()) return false;
            if (note != null) {
                markers.add(marker(editor, line, new IconAction(AllIcons.General.Balloon, "Открыть обсуждение",
                        () -> { if (actions.active()) actions.open(note); })));
                if (!showThreads) return false;
            }
            if (!inlineAvailable) return false;
            int offset = editor.getDocument().getLineEndOffset(line);
            if (composer != null && reply == composer.form && (editor.getFoldingModel().isOffsetCollapsed(offset)
                    || editor.getComponent().isShowing() && editor.getScrollingModel().getVisibleArea().width < px(INLINE_FORM_MIN_WIDTH)))
                reply = null;
            if (note == null && reply == null) return false;
            // Use the platform's code review inlay: it tracks viewport width and component height.
            if (!(editor instanceof EditorEx ex)) { inlineAvailable = false; return false; }
            try {
                var panel = note==null ? reply : thread(note,reply);
                var inlay = EditorComponentInlaysUtilKt.insertComponentAfter(ex,line,panel,0,ignored -> null);
                if (inlay == null) return false;
                inlays.add(inlay);
                return reply != null;
            } catch (IncompatibleClassChangeError | NoClassDefFoundError missingApi) {
                inlineAvailable = false;
                return false;
            }
        }

        private Anchor anchor(Editor editor, int line) {
            if (!ready || !canComment() || line < 0 || line >= editor.getDocument().getLineCount()) return null;
            if (editor.getFoldingModel().isOffsetCollapsed(editor.getDocument().getLineStartOffset(line))) return null;
            if (viewer instanceof UnifiedDiffViewer unified) {
                // A context line has two valid positions. Prefer the current revision for new threads.
                Anchor right = session.lines().at(false, unified.transferLineFromOnesideStrict(Side.RIGHT, line));
                return right != null ? right : session.lines().at(true, unified.transferLineFromOnesideStrict(Side.LEFT, line));
            }
            if (viewer instanceof TwosideTextDiffViewer pair) return session.lines().at(pair.getEditor1() == editor, line);
            if (viewer instanceof OnesideTextDiffViewer single) return session.lines().at(single.getSide() == Side.LEFT, line);
            return null;
        }

        private void commentAtCaret() {
            Editor editor = viewer instanceof TwosideTextDiffViewer pair ? pair.getCurrentEditor() : editors.getFirst();
            Anchor a = anchor(editor, editor.getCaretModel().getLogicalPosition().line);
            if (a != null) compose(a, null);
            else Messages.showInfoMessage(viewer.getProject(),
                    "Выберите строку в изменениях или контексте серверного диффа.", "Bitbucket");
        }

        @Override public void mouseMoved(EditorMouseEvent e) {
            int line = e.getLogicalPosition().line;
            Anchor a = e.getInlay() == null && e.getCollapsedFoldRegion() == null && actions.active()
                    ? anchor(e.getEditor(), line) : null;
            if (hovering == a) return;
            hidePlus();
            if (a == null) return;
            hovering = a;
            plus = marker(e.getEditor(), line, new IconAction(AllIcons.General.InlineAdd,
                    "Добавить комментарий к строке " + a.line(), () -> {
                        if (ready && actions.active() && a.equals(anchor(e.getEditor(), line))) compose(a, null);
                    }));
        }

        private void hidePlus() {
            if (plus != null && plus.isValid()) plus.dispose();
            plus = null;
            hovering = null;
        }
    }

    private static RangeHighlighter marker(Editor editor, int line, IconAction icon) {
        RangeHighlighter marker = editor.getMarkupModel().addLineHighlighter(line, HighlighterLayer.ADDITIONAL_SYNTAX, null);
        marker.setGutterIconRenderer(icon);
        return marker;
    }

    private static final class IconAction extends GutterIconRenderer implements DumbAware {
        private final Icon icon;
        private final String tooltip;
        private final AnAction action;

        IconAction(Icon icon, String tooltip, Runnable run) {
            this.icon = icon;
            this.tooltip = tooltip;
            action = DumbAwareAction.create(tooltip, e -> run.run());
        }

        @Override public Icon getIcon() { return icon; }
        @Override public String getTooltipText() { return tooltip; }
        @Override public AnAction getClickAction() { return action; }
        @Override public boolean isNavigateAction() { return true; }
        @Override public boolean equals(Object other) { return this == other; }
        @Override public int hashCode() { return System.identityHashCode(this); }
    }
}
