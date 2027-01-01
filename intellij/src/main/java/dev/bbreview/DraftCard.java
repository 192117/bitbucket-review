package dev.bbreview;

import com.intellij.collaboration.ui.CollaborationToolsUIUtil;
import com.intellij.collaboration.ui.codereview.comment.CodeReviewCommentUIUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import kotlin.Unit;

import javax.swing.*;

import static dev.bbreview.ReviewStyle.*;

final class DraftCard {
    static JComponent create(ReviewData data, Draft draft, boolean showPlace, Runnable remove, JComponent content) {
        var tag = CollaborationToolsUIUtil.INSTANCE.createTagLabel("ЧЕРНОВИК");
        var label = Ui.plain("Только вы");
        label.setToolTipText("До публикации этот комментарий виден только вам");
        label.setForeground(UIUtil.getContextHelpForeground());
        var delete = remove==null ? null : CodeReviewCommentUIUtil.INSTANCE.createDeleteCommentIconButton(e -> {
            remove.run();
            return Unit.INSTANCE;
        });
        if (delete!=null) delete.setToolTipText("Удалить черновик");
        var header = Ui.bar(tag,label,delete);
        header.setOpaque(false);
        if (showPlace) {
            String task = "BLOCKER".equals(draft.severity()) ? "Задача · " : "";
            String target = draft.parentId()>0 ? "Ответ · "+ReviewData.shortName(draft.replyTo())+" · " : "";
            var location = Ui.text(task+target+data.shortPlace(draft.anchor()));
            location.setToolTipText(draft.caption(ReviewData.place(draft.anchor())));
            location.setForeground(UIUtil.getContextHelpForeground());
            header = Ui.box(header,location,null);
            header.setOpaque(false);
        }
        var block = Ui.box(header,content,null);
        block.setOpaque(false);
        block.setBorder(JBUI.Borders.empty(RELATED,GAP));
        return block;
    }
}
