package dev.bbreview;

import com.intellij.collaboration.ui.CollaborationToolsUIUtil;
import com.intellij.collaboration.ui.codereview.CodeReviewChatItemUIUtil;
import com.intellij.collaboration.ui.codereview.CodeReviewChatItemUIUtil.ComponentType;
import com.intellij.collaboration.ui.codereview.comment.*;
import com.intellij.collaboration.ui.codereview.timeline.comment.CommentTextFieldFactory;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.application.CoroutinesKt;
import com.intellij.util.ui.UIUtil;
import kotlin.Unit;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.CoroutineScopeKt;
import kotlinx.coroutines.Dispatchers;
import kotlinx.coroutines.future.FutureKt;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.event.ActionEvent;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;

import static kotlinx.coroutines.flow.StateFlowKt.MutableStateFlow;

final class CommentEditor extends JPanel implements Disposable {
    record Target(Anchor anchor, long parentId) {}

    static CoroutineScope uiScope() {
        return CoroutineScopeKt.CoroutineScope(CoroutinesKt.getEDT(Dispatchers.INSTANCE));
    }

    private final CoroutineScope scope = uiScope();
    private final ReviewDetail detail;
    private final ReviewData snapshot;
    private final Target target;
    private final Model model;
    private final String initialText;
    private final Note parent;
    private final Runnable close;
    private boolean sent, disposed;

    CommentEditor(ReviewDetail detail, Anchor anchor, Note parent, Runnable close) {
        super(new BorderLayout());
        this.detail = detail;
        this.snapshot = detail.data;
        this.parent = parent;
        this.close = close;
        target = new Target(anchor,parent==null ? 0 : parent.id());
        initialText = detail.unsent.getOrDefault(target,"");
        model = new Model();
        var c = snapshot.connection();
        boolean drafts = snapshot.draftsAvailable();
        Action publish = model.action("Опубликовать сразу",false);
        Action primary = drafts ? model.action("В черновики",true) : publish;
        Action cancel = new AbstractAction(parent==null ? "Отмена" : "") {
            @Override public void actionPerformed(ActionEvent e) {
                if (!disposed && !detail.writing()) close.run();
            }
        };
        List<Action> extra = parent!=null && parent.transitionable() && !snapshot.pendingReply(parent)
            ? List.of(new AbstractAction("Решить") {
                @Override public void actionPerformed(ActionEvent e) {
                    if (disposed || detail.writing() || !detail.data.notes().contains(parent)) return;
                    if (model.getText().getValue().isBlank()) detail.resolve(parent);
                    else Messages.showInfoMessage(detail.owner.project,
                        "Сначала отправьте ответ или очистите поле.", "Решить обсуждение");
                }
            }) : List.of();
        var buttons = CommentInputActionsComponentFactory.INSTANCE;
        String hint = buttons.getSubmitShortcutText()+(drafts ? " в черновики" : " опубликовать сразу");
        var config = new CommentInputActionsComponentFactory.Config(MutableStateFlow(primary),
            MutableStateFlow(drafts ? List.of(publish) : List.<Action>of()), MutableStateFlow(extra),
            MutableStateFlow(cancel), MutableStateFlow(hint));
        var me = snapshot.row().me();
        var type = ComponentType.FULL_SECONDARY;
        var icon = new CommentTextFieldFactory.IconConfig(Ui.initials(me==null ? c.login() : me.name(),type.getIconSize()),type.getIconGap());
        var form = CodeReviewCommentTextFieldFactory.INSTANCE.createIn(scope,model,config,icon);
        setOpaque(false);
        if (parent==null || !drafts || c.insecure()) {
            String label = (parent==null ? snapshot.shortPlace(anchor)+" · "+c.login()+"  " : "")+
                (drafts ? "" : "Без черновика · публикация сразу  ")+(c.insecure() ? "⚠ Проверка SSL отключена" : "");
            var context = Ui.text(label.strip());
            context.setToolTipText(c+" · "+ReviewData.place(parent==null ? anchor : parent.anchor())+
                (c.insecure() ? " · Возможен перехват токена и данных" : ""));
            context.setForeground(c.insecure() ? ReviewStyle.WARNING : UIUtil.getContextHelpForeground());
            form = Ui.box(context,form,null);
            form.setOpaque(false);
        }
        add(CollaborationToolsUIUtil.INSTANCE.wrapWithLimitedSize(form,
            CodeReviewChatItemUIUtil.INSTANCE.getTEXT_CONTENT_WIDTH()+type.getContentLeftShift(),null));
    }

    private final class Model extends CodeReviewSubmittableTextViewModelBase {
        Model() {
            super(detail.owner.project,scope,initialText);
        }
        Action action(String name,boolean draft) {
            return CodeReviewCommentTextFieldFactoryKt.submitActionIn(this,scope,name,vm -> {
                if (!draft && !snapshot.draftsAvailable() &&
                    Messages.showYesNoDialog(detail.owner.project,
                        "Черновики недоступны. Опубликовать комментарий сразу для участников PR?",
                        "Публикация комментария","Опубликовать","Отмена",
                        Messages.getQuestionIcon())!=Messages.YES)
                    return Unit.INSTANCE;
                submit((text,continuation) -> FutureKt.await(send(text,draft),continuation));
                return Unit.INSTANCE;
            });
        }
    }

    private CompletableFuture<Unit> send(String text,boolean draft) {
        ReviewData current = detail.data;
        if (disposed || sent || text.isBlank() || !snapshot.sameVersions(current)
            || !Objects.equals(snapshot.row().me(),current.row().me())
            || (parent!=null && (parent.resolved() || !current.notes().contains(parent))))
            return CompletableFuture.failedFuture(new IOException("Обсуждение изменилось. Скопируйте текст и откройте его заново."));
        var result = detail.submit(current,parent,(api,s) -> {
            if (draft) return api.saveDraft(s,target.anchor(),parent,text);
            api.comment(s.pull(),s.changes(),target.anchor(),parent,text);
            return null;
        });
        result.thenRun(() -> {
            sent = true;
            detail.unsent.remove(target,initialText);
            detail.unsent.remove(target,text);
            SwingUtilities.invokeLater(() -> { if (!disposed) close.run(); });
        });
        return result.copy();
    }

    @Override public boolean requestFocusInWindow() {
        if (disposed) return false;
        model.requestFocus();
        SwingUtilities.invokeLater(() -> {
            if (!disposed) scrollRectToVisible(new java.awt.Rectangle(0,0,getWidth(),getHeight()));
        });
        return true;
    }

    @Override public void dispose() {
        disposed = true;
        String text = model.getText().getValue();
        if (snapshot.isFor(detail.data.row()) && Objects.equals(snapshot.row().me(),detail.data.row().me())
            && detail.owner.active(detail)) {
            if (sent || text.isBlank()) detail.unsent.remove(target,initialText);
            else detail.unsent.put(target,text);
        }
        CoroutineScopeKt.cancel(scope,(CancellationException)null);
    }
}
