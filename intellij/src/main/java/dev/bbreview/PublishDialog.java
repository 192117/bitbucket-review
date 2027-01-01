package dev.bbreview;

import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.ui.components.ActionLink;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.panels.VerticalLayout;
import com.intellij.util.ui.JBFont;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.JBUI;

import javax.swing.*;
import java.awt.Dimension;
import java.io.IOException;
import java.util.List;

import static dev.bbreview.ReviewStyle.*;

final class PublishDialog extends DialogWrapper {
    private static final int COLUMNS = 48;
    private static final int PREVIEW_ROWS = 10;

    interface Mutation {
        List<Draft> run(Bitbucket api, ReviewData snapshot, String text) throws IOException;
    }
    private final Project project;
    private final ReviewDetail detail;
    private final ReviewData snapshot;
    private final Mutation mutation;
    private final String context;
    private final Note focus;
    private final ComboBox<String> decision;
    private final boolean review;
    private boolean busy;
    private boolean submitted;
    private AgentBridge agent;
    private String outcome = "cancelled";

    // Agent operations use the same preview and explicit IDE confirmation as manual review.
    String confirmAgent(AgentBridge request, String proposedStatus) {
        agent = request;
        setTitle("Запрос агента · " + getTitle());
        if (decision != null) decision.setSelectedIndex(switch (proposedStatus) {
            case "APPROVED" -> 1;
            case "NEEDS_WORK" -> 2;
            default -> 0;
        });
        showAndGet();
        return outcome;
    }

    PublishDialog(ReviewDetail detail, String title, String context, Note focus, Mutation mutation) {
        this(detail,title,context,focus,false,mutation);
    }

    PublishDialog(ReviewDetail detail) {
        this(detail,"Проверить ревью",
            "Будут опубликованы все ваши черновики в этом PR, включая созданные в браузере. "+
            "До отправки не меняйте их в других окнах."+
            (detail.data.canDecide() ? "\nBitbucket может добавить вас в ревьюеры." : ""),
            detail.data.notes().stream().filter(detail.data::pendingReply).findFirst().orElse(null),
            true,(api,s,status) -> { api.publishReview(s,status); return null; });
    }

    private PublishDialog(ReviewDetail detail, String title, String context, Note focus,
                          boolean review, Mutation mutation) {
        this(detail.owner.project,detail.data,detail,title,context,focus,review,mutation);
    }

    // A background PR has no editor. Preview exactly what was requested, then let the MCP call recheck access.
    static boolean confirmBackground(Project project, ReviewData data, String status) {
        String decision = switch (status) {
            case "APPROVED" -> "Одобрить";
            case "NEEDS_WORK" -> "Запросить правки";
            default -> "Только комментарии";
        };
        boolean drafts = !data.drafts().isEmpty();
        String context = "Решение — "+decision+"."+
            (drafts ? "\nБудут опубликованы все ваши черновики в этом PR, включая созданные в браузере." : "")+
            (!status.equals("COMMENTS") ? "\nBitbucket может добавить вас в ревьюеры." : "");
        var dialog = new PublishDialog(project,data,null,drafts ? "Проверить ревью" : decision,context,null,drafts,null);
        dialog.setTitle("Запрос агента · "+dialog.getTitle());
        return dialog.showAndGet();
    }

    private PublishDialog(Project project, ReviewData snapshot, ReviewDetail detail, String title, String context,
                          Note focus, boolean review, Mutation mutation) {
        super(project, true);
        this.project = project;
        this.detail = detail;
        this.snapshot = snapshot;
        this.context = context;
        this.mutation = mutation;
        this.focus = focus;
        this.review = review;
        decision = detail != null && review && snapshot.canDecide() ?
            new ComboBox<>(new String[]{"Только комментарии","Одобрить","Запросить правки"}) : null;
        setTitle(title);
        setOKButtonText(review ? "Опубликовать всё ("+snapshot.drafts().size()+")" : title);
        setCancelButtonText("Отмена");
        init();
    }

    @Override protected JComponent createCenterPanel() {
        Connection c = snapshot.connection();
        var heading = new JPanel(new VerticalLayout(RELATED));
        var title = Ui.text("#"+snapshot.pull().id()+"  ·  "+c.project()+"/"+c.repo()+"  ·  "+
            ReviewData.shortHash(snapshot.pull().sourceHash()));
        title.setFont(JBFont.label().asBold());
        heading.add(title);
        var account = Ui.text(c.login()+" @ "+c.server());
        account.setForeground(UIUtil.getContextHelpForeground());
        heading.add(account);
        if (c.insecure()) {
            var alert = Ui.text(ReviewConfigurable.SSL_RISK);
            alert.setForeground(WARNING);
            heading.add(alert);
        }

        var message = Ui.text(context);
        var metrics = message.getFontMetrics(message.getFont());
        int width = metrics.charWidth('m') * COLUMNS;
        int previewHeight = metrics.getHeight() * PREVIEW_ROWS;
        message.setSize(width, Short.MAX_VALUE);
        var link = new ActionLink("Проверить статус в Bitbucket");
        link.setExternalLinkIcon();
        link.addActionListener(e -> BrowserUtil.browse(snapshot.pull().url(),project));
        if (!review) {
            var scroll = Ui.scroll(message);
            scroll.setPreferredSize(new Dimension(width, Math.min(message.getPreferredSize().height+px(RELATED), previewHeight)));
            return Ui.box(heading,scroll,link);
        }

        message.setBorder(JBUI.Borders.empty(inset(),0,GAP,0));
        heading.add(message);
        var contents = new ReviewTimeline.Feed();
        contents.setBorder(JBUI.Borders.empty(GAP));
        for (Draft d : snapshot.drafts()) {
            contents.add(DraftCard.create(snapshot,d,true,detail==null ? null : () -> run((api,s) -> api.deleteDraft(s,d),"draft_deleted"),
                ReviewBody.create(project,snapshot,d.text(),getDisposable())));
        }
        var preview = new JBScrollPane(contents);
        preview.getAccessibleContext().setAccessibleName("Черновики к публикации");
        preview.setPreferredSize(new Dimension(width,previewHeight));
        var bottom = new JPanel(new VerticalLayout(GAP));
        bottom.setBorder(JBUI.Borders.emptyTop(GAP));
        if (decision!=null) {
            var label = new JBLabel("Решение");
            label.setLabelFor(decision);
            bottom.add(Ui.bar(label,decision,null));
        }
        bottom.add(link);
        return Ui.box(heading,preview,bottom);
    }

    @Override public void doCancelAction() {
        if (!busy) super.doCancelAction();
    }

    @Override protected void doOKAction() {
        if (detail==null) {
            super.doOKAction();
            return;
        }
        String code = decision==null ? "" : switch (decision.getSelectedIndex()) {
            case 1 -> "APPROVED";
            case 2 -> "NEEDS_WORK";
            default -> "";
        };
        run((api,s) -> mutation.run(api,s,code),review ? switch (code) {
            case "APPROVED" -> "published_approved";
            case "NEEDS_WORK" -> "published_needs_work";
            default -> "published_comments";
        } : "confirmed");
    }

    private void run(ReviewDetail.Mutation action, String success) {
        if (submitted) return;
        outcome = "unconfirmed";
        if (agent != null) {
            try { agent.recheck(); }
            catch (AgentBridge.Refused refused) {
                setErrorText("Доступ или PR изменился. Закройте окно и проверьте настройки.");
                setOKActionEnabled(false);
                return;
            }
        }
        busy = submitted = true;
        if (decision!=null) decision.setEnabled(false);
        setOKActionEnabled(false);
        setOKButtonText("Отправка…");
        getCancelAction().setEnabled(false);
        detail.submit(snapshot,focus,action).whenComplete((done,error) -> {
            if (isDisposed()) return;
            busy = false;
            if (error == null) {
                outcome = success;
                close(OK_EXIT_CODE);
            } else {
                setOKButtonText("Не подтверждено");
                getCancelAction().setEnabled(true);
                setCancelButtonText("Закрыть");
                setErrorText(error.getMessage());
            }
        });
    }
}
