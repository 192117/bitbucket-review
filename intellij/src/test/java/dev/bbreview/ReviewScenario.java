package dev.bbreview;

import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.EditorModificationUtil;
import com.intellij.ui.SearchTextField;
import com.intellij.ui.components.fields.ExtendableTextField;
import com.intellij.util.ui.UIUtil;

import javax.swing.*;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.List;

import static dev.bbreview.WindowSmoke.*;

/** Drives the preloaded review through the actual Swing controls. No remote writes. */
final class ReviewScenario {
    private enum Step { FILTER, FILE, TYPE, CANCEL, GENERAL, RESTORE, RESET }
    private static final String TEXT = "Проверка комментария к файлу\nВторая строка";
    private final ReviewDetail detail;
    private final Change file;
    private final SearchTextField search;
    private Step step = Step.FILTER;
    private int attempts;

    ReviewScenario(ReviewDetail detail) {
        this.detail = detail;
        require(detail.writable() && detail.data.connection().server().equals("https://example.invalid"),
            "Expected the isolated review fixture");
        file = detail.data.changes().files().getFirst();
        search = UIUtil.findComponentOfType(detail, SearchTextField.class);
    }

    // WindowSmoke calls this once per EDT turn. Wait for the native tree and editor flows.
    boolean step() throws Exception {
        require(++attempts < 25, "Review controls did not settle at " + step);
        if (!detail.files.ready()) return false;
        switch (step) {
            case FILTER -> {
                var panel = detail.owner;
                var tabs = panel.window.getContentManager();
                button(detail, "← К списку PR").doClick(0);
                require(tabs.getSelectedContent().getComponent() == panel, "Inbox is not selected");
                var query = UIUtil.findComponentOfType(panel, ExtendableTextField.class);
                query.setText("#" + detail.data.pull().id());
                query.postActionEvent();
                require(tabs.getSelectedContent().getComponent() == detail && tabs.getContentCount() == 2,
                    "Opening the search result should reuse the PR tab");
                query.setText("");
                clickIcon("Поиск по пути файла");
                require(search.isVisible(), "File search did not open");
                search.setText(file.path());
                step = Step.FILE;
            }
            case FILE -> {
                require(detail.files.ordered().equals(List.of(file)) && file.equals(detail.files.selected()),
                    "Filter did not select the unique match");
                var viewed = button(detail, "Просмотрено");
                require(viewed.isEnabled() && !viewed.isSelected(), "Unexpected initial file mark");
                viewed.doClick(0);
                require(detail.files.getDetailsByChange().getValue().values().iterator().next().isRead(),
                    "Checkbox failed to mark the filtered file");
                press(detail.files.tree(), KeyEvent.VK_SPACE, 0);
                require(!viewed.isSelected(), "Keyboard failed to clear the file mark");
                pinPreview();
                clickIcon("Комментарий к файлу");
                snapshot(detail, "file-comment-empty", 480, 900);
                step = Step.TYPE;
            }
            case TYPE -> {
                var form = UIUtil.findComponentOfType(detail, CommentEditor.class);
                if (form == null || button(form, "В черновики") == null) return false;
                var editor = editorIn(form);
                require(!editor.isViewer() && editor.getDocument().getText().isEmpty(), "Expected an empty file editor");
                WriteCommandAction.runWriteCommandAction(detail.owner.project,
                    () -> EditorModificationUtil.insertStringAtCaret(editor, TEXT));
                step = Step.CANCEL;
            }
            case CANCEL -> {
                if (!button(detail, "В черновики").isEnabled()) return false;
                snapshot(detail, "file-comment", 480, 900);
                button(detail, "Отмена").doClick(0);
                var changes = detail.data.changes();
                var anchor = new Anchor(file.path(), 0, "", "", changes.from(), changes.to(), false);
                require(TEXT.equals(detail.unsent.get(new CommentEditor.Target(anchor, 0))),
                    "Unsent text lost its file or revision");
                clickIcon("Комментарий к PR");
                step = Step.GENERAL;
            }
            case GENERAL -> {
                if (button(detail, "Отмена") == null) return false;
                require(editorIn(detail).getDocument().getText().isEmpty(), "File text leaked into a PR comment");
                button(detail, "Отмена").doClick(0);
                clickIcon("Комментарий к файлу");
                step = Step.RESTORE;
            }
            case RESTORE -> {
                if (button(detail, "Отмена") == null) return false;
                require(TEXT.equals(editorIn(detail).getDocument().getText()), "Reopening lost the file comment");
                button(detail, "Отмена").doClick(0);
                press(search.getTextEditor(), KeyEvent.VK_ESCAPE, 0);
                step = Step.RESET;
            }
            case RESET -> {
                require(!search.isVisible() && detail.files.ordered().size() == detail.data.changes().files().size(),
                    "Escape failed to restore the full file list");
                System.out.println("ReviewScenario | reopen PR, filter, viewed, pin preview, file and PR input isolation OK");
                return true;
            }
        }
        attempts = 0;
        return false;
    }

    private void pinPreview() {
        // Reuse a loaded request so the tree action never needs a server or a token.
        var first = preview(file);
        press(detail.files.tree(), KeyEvent.VK_ENTER, InputEvent.SHIFT_DOWN_MASK);
        var second = preview(detail.data.changes().files().get(1));
        require(first != second && new ReviewEditors.Provider().accept(detail.owner.project, first),
            "Shift+Enter failed to protect the open diff from reuse");
    }

    private com.intellij.openapi.vfs.VirtualFile preview(Change change) {
        var data = detail.data;
        var diff = new FileDiff(change, "before\n", "after\n", List.of(), false);
        var request = ReviewDiff.request(detail.owner.project, "Preview", diff, List.of(), null, true, new Smoke(data));
        return detail.owner.editors.diff(data, change, request, false);
    }

    private void clickIcon(String name) {
        var icon = UIUtil.findComponentsOfType(detail, JButton.class).stream()
            .filter(b -> name.equals(b.getToolTipText())).findFirst().orElseThrow(() -> new AssertionError(name));
        require(icon.isVisible() && icon.isEnabled(), "Unavailable action " + name);
        icon.doClick(0);
    }

    private static void press(JComponent field, int key, int modifiers) {
        var stroke = KeyStroke.getKeyStroke(key, modifiers);
        var binding = field.getInputMap().get(stroke);
        require(binding != null, "Missing shortcut " + stroke);
        var action = field.getActionMap().get(binding);
        require(action != null && action.isEnabled(), "Missing keyboard action " + stroke);
        action.actionPerformed(new ActionEvent(field, ActionEvent.ACTION_PERFORMED, binding.toString()));
    }

    private static void require(boolean valid, String reason) {
        if (!valid) throw new AssertionError(reason);
    }
}
