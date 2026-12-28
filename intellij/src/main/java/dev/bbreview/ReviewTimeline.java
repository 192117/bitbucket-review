package dev.bbreview;

import com.intellij.collaboration.ui.ComponentListPanelFactory;
import com.intellij.collaboration.ui.codereview.CodeReviewTimelineUIUtil;
import com.intellij.collaboration.ui.codereview.timeline.StatusMessageComponentFactory;
import com.intellij.collaboration.ui.codereview.timeline.StatusMessageType;
import com.intellij.ui.CollectionListModel;
import com.intellij.collaboration.ui.codereview.CodeReviewChatItemUIUtil.ComponentType;
import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.openapi.util.Disposer;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.CoroutineScopeKt;
import java.util.concurrent.CancellationException;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.panels.NonOpaquePanel;
import com.intellij.ui.components.panels.VerticalLayout;
import com.intellij.util.ui.JBFont;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import static com.intellij.collaboration.ui.CollaborationToolsUIUtilKt.VerticalListPanel;
import static dev.bbreview.Ui.*;
import static dev.bbreview.ReviewData.place;
import static dev.bbreview.ReviewStyle.*;

final class ReviewTimeline extends JBScrollPane implements Disposable {
    private static final int PAGE = 30;
    private final ReviewDetail detail;
    private final ReviewData data;
    private final Feed feed = new Feed();
    private final List<Entry> items = new ArrayList<>();
    private final List<Future<?>> work = new ArrayList<>();
    private boolean disposed;
    private Disposable pageLifetime = Disposer.newDisposable();
    private CoroutineScope scope = CommentEditor.uiScope();
    private JComponent target;
    private boolean discussionsOnly;

    private record Entry(long time, ReviewEvent event, Note root) {}

    ReviewTimeline(ReviewDetail detail, Note focus) {
        this.detail = detail;
        data = detail.data;
        setBorder(JBUI.Borders.empty());
        setViewportBorder(null);
        setHorizontalScrollBarPolicy(HORIZONTAL_SCROLLBAR_NEVER);
        setViewportView(feed);
        feed.setBorder(JBUI.Borders.empty(CodeReviewTimelineUIUtil.HEADER_VERT_PADDING,
            CodeReviewTimelineUIUtil.ITEM_HOR_PADDING));
        Pull p = data.pull();
        var title = text(p.title()+"  #"+p.id());
        title.setFont(JBFont.h2().asBold());
        feed.add(title);
        var summary = new NonOpaquePanel(new VerticalLayout(GAP));
        String repo = data.connection().project()+"/"+data.connection().repo();
        String source = p.sourceProject()+"/"+p.sourceRepo();
        var branches = text((source.equalsIgnoreCase(repo) ? repo : source)+" · "+p.sourceBranch()+" → "+
            (source.equalsIgnoreCase(repo) ? "" : repo+" · ")+p.targetBranch());
        branches.setForeground(UIUtil.getContextHelpForeground());
        summary.add(branches);
        if (!p.description().isBlank()) summary.add(ReviewBody.create(detail.owner.project,data,p.description(),this));
        if (!p.reviewers().isEmpty()) {
            var people = text("Ревьюеры  ·  "+p.reviewers().stream()
                .map(person -> ReviewData.shortName(person.name())+" — "+ReviewData.state(person.status())).collect(Collectors.joining("   •   ")));
            people.setToolTipText("Ревьюеры · "+p.reviewers().stream().map(Person::name).collect(Collectors.joining(", ")));
            people.setForeground(UIUtil.getContextHelpForeground());
            summary.add(people);
        }
        var actions = Ui.wrap(link("Открыть в Bitbucket ↗",detail::browse));
        var input = new NonOpaquePanel(new BorderLayout());
        input.setVisible(false);
        if (detail.writable()) actions.add(link("Комментировать PR",() -> {
            if (disposed || !detail.writable()) return;
            if (input.getComponentCount()==0) {
                var form = new CommentEditor(detail,null,null,() -> {
                    Disposer.dispose((CommentEditor)input.getComponent(0));
                    input.removeAll();
                    input.setVisible(false);
                });
                Disposer.register(this,form);
                input.add(form);
                input.setVisible(true);
                summary.revalidate();
            }
            input.getComponent(0).requestFocusInWindow();
        }));
        if (!data.notes().isEmpty()) {
            var toggle = new com.intellij.ui.components.ActionLink("Обсуждения · "+data.notes().size());
            toggle.addActionListener(e -> {
                discussionsOnly = !discussionsOnly;
                toggle.setText(discussionsOnly ? "Все события" : "Обсуждения · "+data.notes().size());
                entries();
                replacePage(0);
            });
            actions.add(toggle);
        }
        summary.add(actions);
        summary.add(input);
        if (detail.writable() && !data.drafts().isEmpty()) {
            var pending = link("Черновики · "+data.drafts().size()+" · К ревью…",detail::decision);
            pending.setToolTipText("Включая черновики из браузера. Их пока видите только вы.");
            summary.add(bar(pending,null,null));
            for (Draft draft : data.drafts()) {
                if (draft.parentId()==0 || data.notes().stream().noneMatch(n -> n.contains(draft.parentId())))
                    summary.add(draftBlock(draft,true));
            }
        }
        feed.add(card(p.author().name(),p.created(),summary));
        entries();
        int pos = 0;
        if (focus!=null) {
            for (int i=0;i<items.size();i++) {
                Note n = items.get(i).root();
                if (n!=null && n.id()==focus.id()) { pos=i; break; }
            }
        }
        page(pos / PAGE * PAGE,focus);
    }

    private void entries() {
        items.clear();
        if (!discussionsOnly) for (var event : data.events()) {
            if (!"OPENED".equals(event.action()) || data.pull().created()<=0)
                items.add(new Entry(event.created(),event,null));
        }
        for (Note note : data.notes()) items.add(new Entry(note.created(),null,note));
        items.sort(Comparator.comparingLong(Entry::time));
    }

    private void page(int start,Note focus) {
        if (start>0) {
            var previous = link("← Предыдущие события",() -> replacePage(Math.max(0,start-PAGE)));
            feed.add(previous);
        }
        int end = Math.min(items.size(),start+PAGE);
        var page = new CollectionListModel<>(items.subList(start,end));
        var block = ComponentListPanelFactory.INSTANCE.createVertical(page,
            CodeReviewTimelineUIUtil.ITEM_VERT_PADDING,item -> entry(item,focus));
        feed.add(block);
        if (target!=null) followTarget(block);
        if (end<items.size()) feed.add(link("Следующие события →",() -> replacePage(end)));
    }

    private JComponent entry(Entry item,Note focus) {
        if (item.root()!=null) {
            boolean highlight = focus!=null && focus.id()==item.root().id();
            var panel = discussion(item.root(),highlight);
            if (highlight) target=panel;
            return panel;
        }
        ReviewEvent e=item.event();
        var caption = text(eventName(e.action())+(e.details().isBlank() ? "" : " · "+e.details()));
        var status = switch(e.action()) {
            case "APPROVED","MERGED" -> StatusMessageType.SUCCESS;
            case "NEEDS_WORK" -> StatusMessageType.WARNING;
            case "DECLINED" -> StatusMessageType.ERROR;
            case "RESCOPED","UPDATED" -> StatusMessageType.SECONDARY_INFO;
            default -> StatusMessageType.INFO;
        };
        return card(e.author(),e.created(),StatusMessageComponentFactory.INSTANCE.create(caption,status));
    }

    private void replacePage(int start) {
        closePage();
        pageLifetime = Disposer.newDisposable();
        scope = CommentEditor.uiScope();
        target=null;
        while (feed.getComponentCount()>2) feed.remove(2);
        page(start,null);
        feed.revalidate();
        feed.repaint();
        SwingUtilities.invokeLater(() -> {
            if (!disposed) getVerticalScrollBar().setValue(feed.getComponent(2).getY());
        });
    }

    // Earlier Markdown and images can change the target's position after the first layout.
    private void followTarget(JComponent block) {
        var anchor = target;
        var listener = new ComponentAdapter() {
            int last = -1;
            @Override public void componentMoved(ComponentEvent e) { scroll(); }
            @Override public void componentResized(ComponentEvent e) { scroll(); }
            void scroll() {
                if (disposed || target!=anchor || !SwingUtilities.isDescendingFrom(anchor,feed)) return;
                var bar = getVerticalScrollBar();
                if (bar.getValueIsAdjusting() || (last>=0 && bar.getValue()!=last)) {
                    // The user has started navigating independently.
                    anchor.removeComponentListener(this);
                    block.removeComponentListener(this);
                    return;
                }
                int y = SwingUtilities.convertPoint(anchor,0,0,feed).y;
                bar.setValue(Math.max(0,y-JBUI.scale(CodeReviewTimelineUIUtil.ITEM_VERT_PADDING)));
                last = bar.getValue();
            }
        };
        anchor.addComponentListener(listener);
        block.addComponentListener(listener);
        SwingUtilities.invokeLater(listener::scroll);
    }

    private static String eventName(String action) {
        return switch(action) {
            case "OPENED" -> "Открыт pull request";
            case "APPROVED" -> "Одобрено";
            case "UNAPPROVED" -> "Одобрение отозвано";
            case "REVIEWED" -> "Ревью отправлено";
            case "NEEDS_WORK" -> "Запрошены правки";
            case "RESCOPED" -> "Обновлены изменения";
            case "UPDATED" -> "Обновлены данные PR";
            case "MERGED" -> "Выполнено слияние";
            case "DECLINED" -> "PR отклонён";
            case "REOPENED" -> "PR открыт повторно";
            case "REVIEWER_ADDED" -> "Назначен ревьюер";
            case "REVIEWER_REMOVED" -> "Удалён ревьюер";
            default -> action;
        };
    }

    private JComponent discussion(Note n,boolean highlight) {
        var group = VerticalListPanel(0);
        var body = VerticalListPanel(CodeReviewTimelineUIUtil.VERTICAL_GAP);
        var replies = VerticalListPanel(CodeReviewTimelineUIUtil.VERTICAL_GAP);
        var responses = new NonOpaquePanel();
        var input = new NonOpaquePanel();
        var padding = ComponentType.FULL_SECONDARY.getInputPaddingInsets();
        input.setBorder(JBUI.Borders.empty(padding.top,padding.left,padding.bottom,inset()));
        input.setVisible(false);
        var controls = new NonOpaquePanel(new BorderLayout());
        var lifetime = pageLifetime;
        var message = ReviewBody.create(detail.owner.project,data,n.text(),lifetime);
        var shortText = plain(n.text().strip().replaceAll("\\s+"," "));
        shortText.setMinimumSize(JBUI.emptySize());
        shortText.setForeground(UIUtil.getContextHelpForeground());
        shortText.setVisible(n.resolved());
        message.setVisible(!n.resolved());
        Runnable collapse = () -> {
            if (input.getComponentCount()>0) {
                Disposer.dispose((CommentEditor)input.getComponent(0));
                input.removeAll();
                input.setVisible(false);
            }
            replies.setVisible(false);
            controls.setVisible(true);
            message.setVisible(!n.resolved());
            shortText.setVisible(n.resolved());
            group.revalidate();
            group.repaint();
        };
        var thread = new ReviewThread(detail,n,vm -> {
            if (disposed || lifetime!=pageLifetime || replies.isVisible()) return;
            controls.setVisible(false);
            shortText.setVisible(false);
            message.setVisible(true);
            replies.setVisible(true);
            if (!n.replies().isEmpty() && responses.getComponentCount()==0) {
                responses.setContent(ThreadUi.replies(n.replies(),ComponentType.FULL_SECONDARY,
                    reply -> ReviewBody.create(detail.owner.project,data,reply.text(),lifetime)));
            }
            if (detail.writable() && !n.resolved()) {
                var form = new CommentEditor(detail,null,n,() -> { vm.fold(); collapse.run(); });
                Disposer.register(lifetime,form);
                input.setContent(form);
                input.setVisible(true);
                if (body.isShowing()) form.requestFocusInWindow();
            }
            group.revalidate();
            group.repaint();
        });
        replies.setVisible(false);
        var actions = Ui.wrap();
        actions.setBorder(JBUI.Borders.emptyLeft(ComponentType.FULL.getFullLeftShift()-GAP));
        actions.add(link("Свернуть",() -> {
            thread.fold();
            collapse.run();
        }));
        if (n.resolved() && thread.getCanChangeResolvedState().getValue())
            actions.add(link("Открыть обсуждение",thread::changeResolvedState));
        replies.add(actions);
        if (!n.replies().isEmpty()) replies.add(responses);
        controls.add(thread.controls(scope));
        if (n.resolved()) {
            body.add(shortText);
            if (n.replies().isEmpty()) controls.add(link("Показать",thread::unfoldReplies),BorderLayout.EAST);
        }
        Anchor a = n.anchor();
        if (a!=null) {
            boolean current = data.current(a) && data.file(a)!=null;
            var location = current ? thread.file(scope,cs -> preview(cs,a)) : text("Старая привязка · "+data.shortPlace(a));
            if (!current) location.setForeground(UIUtil.getContextHelpForeground());
            location.setToolTipText("Файл · "+place(a));
            body.add(location);
        }
        body.add(message);
        body.add(controls);
        group.add(ThreadUi.card(n.author(),n.created(),body,ComponentType.FULL,n.resolved()));
        group.add(replies);
        for (Draft draft : data.drafts()) if (n.contains(draft.parentId())) {
            var pending = draftBlock(draft,false);
            pending.setBorder(JBUI.Borders.empty(ComponentType.FULL_SECONDARY.getInputPaddingInsets()));
            group.add(pending);
        }
        group.add(input);
        if (highlight && (!n.replies().isEmpty() || data.pendingReply(n))) thread.showReplies();
        return ThreadUi.frame(group,n.resolved(),highlight);
    }

    private JComponent preview(CoroutineScope cs, Anchor a) {
        var holder = new NonOpaquePanel(new BorderLayout());

        var app = ApplicationManager.getApplication();
        if (!detail.owner.active(detail) || data!=detail.data || !TrustedProjects.isProjectTrusted(detail.owner.project)
            || !Settings.connections(detail.owner.project).contains(data.connection())) {
            holder.add(previewHint("Обновите PR."));
            return holder;
        }
        holder.add(com.intellij.collaboration.ui.CollaborationToolsUIUtilKt.LoadingLabel("Загрузка…"));
        work.add(app.executeOnPooledThread(() -> {
            if (!CoroutineScopeKt.isActive(cs)) return;
            com.intellij.openapi.diff.impl.patch.PatchHunk result;
            try {
                var diff = detail.loadDiff(data,data.file(a));
                result = ReviewSnippet.hunk(diff,a);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (java.io.IOException e) { result = null; }
            var patch = result;
            app.invokeLater(() -> {
                if (disposed || !CoroutineScopeKt.isActive(cs) || data!=detail.data) return;
                var snippet = ReviewSnippet.create(cs,detail.owner.project,patch,a);
                holder.removeAll();
                holder.add(snippet==null ? previewHint("Фрагмент недоступен. Откройте полный дифф по имени файла.") : snippet);
                holder.revalidate();
                holder.repaint();
            });
        }));
        return holder;
    }

    private static JComponent previewHint(String message) {
        var hint = text(message);
        hint.setForeground(UIUtil.getContextHelpForeground());
        hint.setBorder(JBUI.Borders.empty(GAP,inset()));
        return hint;
    }

    private JComponent draftBlock(Draft draft,boolean showPlace) {
        var text = ReviewBody.create(detail.owner.project,data,draft.text(),showPlace ? this : pageLifetime);
        return DraftCard.create(data,draft,showPlace,() -> detail.deleteDraft(draft),text);
    }

    private static JComponent card(String author,long created,JComponent content) {
        return ThreadUi.card(author,created,content,ComponentType.FULL,false);
    }

    @Override public void dispose() {
        disposed=true;
        closePage();
    }

    private void closePage() {
        Disposer.dispose(pageLifetime);
        CoroutineScopeKt.cancel(scope,(CancellationException)null);
        work.forEach(f -> f.cancel(true));
        work.clear();
    }

    static final class Feed extends JPanel implements Scrollable {
        Feed() { super(new VerticalLayout(group())); }
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle r,int orientation,int direction) { return getFontMetrics(getFont()).getHeight(); }
        @Override public int getScrollableBlockIncrement(Rectangle r,int orientation,int direction) { return Math.max(1,r.height-getScrollableUnitIncrement(r,orientation,direction)); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }
}
