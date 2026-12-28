package dev.bbreview;

import com.intellij.collaboration.ui.ComponentListPanelFactory;
import com.intellij.collaboration.ui.codereview.details.*;
import com.intellij.collaboration.ui.codereview.avatar.CodeReviewAvatarUtils;
import com.intellij.collaboration.ui.codereview.CodeReviewChatItemUIUtil.ComponentType;
import com.intellij.collaboration.ui.codereview.details.data.ReviewRequestState;
import com.intellij.collaboration.ui.codereview.details.data.ReviewState;
import com.intellij.collaboration.ui.codereview.details.model.*;
import com.intellij.icons.AllIcons;
import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.CollectionListModel;
import com.intellij.ui.ColoredListCellRenderer;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.panels.VerticalLayout;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.SwingTextTrimmer;
import com.intellij.util.ui.UIUtil;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.CoroutineScopeKt;
import kotlinx.coroutines.channels.BufferOverflow;
import kotlinx.coroutines.flow.*;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.datatransfer.StringSelection;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.stream.Collectors;

import static com.intellij.collaboration.ui.CollaborationToolsUIUtilKt.HorizontalListPanel;
import static dev.bbreview.ReviewStyle.*;
import static kotlinx.coroutines.flow.StateFlowKt.MutableStateFlow;

final class ReviewHeader implements CodeReviewDetailsViewModel, CodeReviewChangesViewModel<ReviewCommit>, CodeReviewBranchesViewModel {
    private final ReviewDetail detail;
    private final CoroutineScope scope = CommentEditor.uiScope();
    private final MutableStateFlow<String> title = MutableStateFlow("");
    private final MutableStateFlow<String> description = MutableStateFlow("");
    private final MutableStateFlow<String> branch = MutableStateFlow("");
    private final MutableStateFlow<ReviewRequestState> state = MutableStateFlow(ReviewRequestState.OPENED);
    private final CollectionListModel<Person> reviewers = new CollectionListModel<>();
    private final MutableStateFlow<List<ReviewCommit>> commits = MutableStateFlow(List.of());
    private final MutableStateFlow<ReviewCommit> selected = MutableStateFlow(null);
    private final MutableStateFlow<Integer> index = MutableStateFlow(-1);
    private final MutableStateFlow<Boolean> checkedOut = MutableStateFlow(false);
    private final MutableSharedFlow<CodeReviewBranches> branchRequests = SharedFlowKt.MutableSharedFlow(0,1,BufferOverflow.DROP_OLDEST);
    private final JComponent branches;
    private final ActionLink branchLabel;
    private final JComponent chooser;
    private final JLabel builds = CodeReviewDetailsStatusComponentFactory.INSTANCE.ReviewDetailsStatusLabel("Bitbucket CI");
    private final JPanel checks = new JPanel(new BorderLayout(px(GAP),0));
    private final JBScrollPane reviewersPanel;
    private final JPanel footer = new JPanel(new VerticalLayout(TIGHT));
    final JPanel top = new JPanel(new VerticalLayout(RELATED)) {
        @Override public void doLayout() {
            super.doLayout();
            if (branchLabel==null || branchLabel.getText()==null || branches.getWidth()==0) return;
            // Trim only the label. The platform tooltip and branch operations keep the complete names.
            var metrics = branchLabel.getFontMetrics(branchLabel.getFont());
            int chrome = branches.getPreferredSize().width-metrics.stringWidth(branchLabel.getText());
            int available = branches.getWidth()-chrome;
            if (available<=0) return;
            String label = branch.getValue();
            if (metrics.stringWidth(label)>available) {
                var p = detail.data.pull();
                String target = " → "+SwingTextTrimmer.ELLIPSIS_IN_CENTER.trim(p.targetBranch(),metrics,available/2);
                int room = Math.max(0,available-metrics.stringWidth(target));
                label = PullList.plain(SwingTextTrimmer.ELLIPSIS_AT_RIGHT.trim(p.sourceBranch(),metrics,room)+target);
            }
            if (!label.equals(branchLabel.getText())) branchLabel.setText(label);
        }
    };

    ReviewHeader(ReviewDetail detail,JComponent history) {
        this.detail = detail;
        var menu = new DefaultActionGroup();
        menu.add(DumbAwareAction.create("Открыть в Bitbucket", e -> detail.browse()));
        menu.add(DumbAwareAction.create("Скопировать ссылку на PR", e -> copy(getUrl())));
        menu.add(DumbAwareAction.create("Скопировать имя целевой ветки", e -> copy(detail.data.pull().targetBranch())));
        var heading = CodeReviewDetailsTitleComponentFactory.INSTANCE.create(scope,this,"Открыть в Bitbucket",
            menu,() -> ReviewMarkdown.pane(""));
        top.add(ReviewDetailsUIUtil.INSTANCE.createTitlePanel(heading,history));
        branches = CodeReviewDetailsBranchComponentFactory.INSTANCE.create(scope,this);
        branchLabel = UIUtil.findComponentOfType(branches,ActionLink.class);
        chooser = CodeReviewDetailsCommitsComponentFactory.INSTANCE.create(scope,this,ReviewHeader::presentation);
        // Keep both branch names readable in a narrow review tool window.
        top.add(branches);
        top.add(chooser);
        top.add(CodeReviewDetailsCommitInfoComponentFactory.INSTANCE.create(scope,selected,ReviewHeader::presentation,
            () -> ReviewMarkdown.pane("")));
        var details = ReviewDetailsUIUtil.INSTANCE;
        var people = ComponentListPanelFactory.INSTANCE.createVertical(reviewers,0,ReviewHeader::reviewerStatus);
        reviewersPanel = new JBScrollPane(people) {
            @Override public java.awt.Dimension getPreferredSize() {
                var size = super.getPreferredSize();
                size.height = Math.min(size.height,px(details.getSTATUSES_MAX_HEIGHT()));
                return size;
            }
        };
        reviewersPanel.setBorder(JBUI.Borders.empty());
        reviewersPanel.setViewportBorder(null);
        reviewersPanel.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        footer.add(checks);
        footer.add(reviewersPanel);
        checks.setVisible(false);
        chooser.setVisible(false);
    }

    // Before 263 the high-level factory always put the name first, hiding the status in narrow panels.
    // Use its native row components with the same insets and a status-first label on every platform.
    private static final int REVIEWER_INSET = 3;
    private static JComponent reviewerStatus(Person person) {
        var state = switch (person.status()) {
            case "APPROVED" -> ReviewState.ACCEPTED;
            case "NEEDS_WORK" -> ReviewState.WAIT_FOR_UPDATES;
            default -> ReviewState.NEED_REVIEW;
        };
        var details = ReviewDetailsUIUtil.INSTANCE;
        var label = CodeReviewDetailsStatusComponentFactory.INSTANCE.ReviewDetailsStatusLabel("Code review status: reviewer");
        String prefix = ReviewData.state(person.status())+" · ";
        label.setText(prefix+ReviewData.shortName(person.name()));
        label.setToolTipText(prefix+person.name());
        label.setIcon(CodeReviewAvatarUtils.INSTANCE.createIconWithOutline(
            Ui.initials(person.name(),ComponentType.COMPACT.getIconSize()),details.getReviewStateIconBorder(state)));
        label.setIconTextGap(px(GAP));
        var row = HorizontalListPanel(GAP);
        row.setBorder(JBUI.Borders.empty(REVIEWER_INSET,0));
        row.add(new JLabel(details.getReviewStateIcon(state)));
        row.add(label);
        return row;
    }

    JComponent statuses() { return footer; }

    void update(Pull p) {
        String caption = p.title().strip();
        if (caption.codePointCount(0,caption.length()) > 120)
            caption = caption.substring(0,caption.offsetByCodePoints(0,117)).stripTrailing()+"…";
        title.setValue(StringUtil.escapeXmlEntities(caption));
        description.setValue(StringUtil.escapeXmlEntities(p.description()));
        state.setValue(switch(p.state()) {
            case "MERGED" -> ReviewRequestState.MERGED;
            case "OPEN" -> p.draft() ? ReviewRequestState.DRAFT : ReviewRequestState.OPENED;
            default -> ReviewRequestState.CLOSED;
        });
        updateBranch();
        var people = p.reviewers().stream().distinct().toList();
        reviewers.replaceAll(people);
        reviewersPanel.setVisible(!people.isEmpty());
        reviewersPanel.setToolTipText(people.isEmpty() ? null : "Ревьюеры · "+people.stream()
            .map(pers -> pers.name()+" — "+ReviewData.state(pers.status())).collect(Collectors.joining(" · ")));
        setCommit(null);
        setCommits(List.of());
        setChecks(List.of());
    }

    private static CommitPresentation presentation(ReviewCommit commit) {
        String[] parts = commit.message().strip().split("\\R",2);
        String body = parts.length==1 ? "" : StringUtil.escapeXmlEntities(parts[1].strip()).replace("\n","<br>");
        return new CommitPresentation(StringUtil.escapeXmlEntities(parts[0]),body,
            StringUtil.escapeXmlEntities(commit.author()),new Date(commit.time()));
    }

    void setCommits(List<ReviewCommit> items) {
        commits.setValue(items);
        chooser.setVisible(!items.isEmpty());
    }

    void setCommit(ReviewCommit commit) {
        selected.setValue(commit);
        index.setValue(commit==null ? -1 : commits.getValue().indexOf(commit));
        checks.setVisible(commit==null && checks.getComponentCount()>0);
    }

    // The status API describes builds, not the set of checks required to merge.
    void setChecks(List<BuildCheck> items) {
        checks.removeAll();
        checks.setVisible(!items.isEmpty() && selected.getValue()==null);
        if (items.isEmpty()) return;
        long passed = items.stream().filter(b -> b.state().equals("SUCCESSFUL")).count();
        boolean failed = items.stream().anyMatch(b -> b.state().equals("FAILED"));
        boolean pending = items.stream().anyMatch(b -> b.state().equals("INPROGRESS"));
        builds.setIcon(failed ? AllIcons.General.Error : passed==items.size() ?
            AllIcons.General.GreenCheckmark : pending ? AllIcons.Actions.Refresh : AllIcons.General.Information);
        builds.setText("Сборки · "+passed+"/"+items.size()+(failed ? " · ошибка" : pending ? " · запуск" : ""));
        builds.setToolTipText("Успешно "+passed+" из "+items.size()+" · коммит "+ReviewData.shortHash(detail.data.pull().sourceHash()));
        var details = Ui.link("Подробнее",() -> JBPopupFactory.getInstance().createPopupChooserBuilder(items)
            .setTitle(builds.getToolTipText())
            .setNamerForFiltering(BuildCheck::name)
            .setRenderer(new ColoredListCellRenderer<BuildCheck>() {
                @Override protected void customizeCellRenderer(JList<? extends BuildCheck> list,BuildCheck build,
                                                               int index,boolean selected,boolean focus) {
                    append(build.name());
                    append(" · "+build.state(),SimpleTextAttributes.GRAYED_ATTRIBUTES);
                    setEnabled(ReviewMarkdown.https(build.url())!=null);
                }
            })
            .setItemChosenCallback(build -> {
                var url = ReviewMarkdown.https(build.url());
                if (url!=null) BrowserUtil.browse(url.toString(),detail.owner.project);
            }).createPopup().showUnderneathOf(builds));
        checks.add(builds);
        checks.add(details,BorderLayout.EAST);
        checks.revalidate();
    }

    @Override public String getNumber() { return "#"+detail.data.pull().id(); }
    @Override public String getUrl() { return detail.data.pull().url(); }
    @Override public StateFlow<String> getTitle() { return title; }
    @Override public StateFlow<String> getDescription() { return description; }
    @Override public StateFlow<ReviewRequestState> getReviewRequestState() { return state; }
    @Override public StateFlow<String> getSourceBranch() { return branch; }
    @Override public StateFlow<Boolean> isCheckedOut() { return checkedOut; }
    @Override public SharedFlow<CodeReviewBranches> getShowBranchesRequests() {
        return branchRequests;
    }
    private static void copy(String value) { CopyPasteManager.getInstance().setContents(new StringSelection(value)); }

    void updateBranch() {
        var p = detail.data.pull();
        checkedOut.setValue(detail.checkout.checkedOut());
        String path = p.sourceBranch()+" → "+p.targetBranch();
        branch.setValue(PullList.plain(path));
        branches.setToolTipText((checkedOut.getValue() ? "Ветка PR открыта локально" : "Действия с веткой PR")+" · "+path);
    }
    @Override public void showBranches() {
        var p = detail.data.pull();
        if (detail.checkout.canCheckout()) {
            branchRequests.tryEmit(new CodeReviewBranches(p.sourceBranch(),p.targetBranch(),true));
            return;
        }
        JBPopupFactory.getInstance().createPopupChooserBuilder(List.of(p.sourceBranch(),p.targetBranch()))
            .setRenderer(new ColoredListCellRenderer<String>() {
                @Override protected void customizeCellRenderer(JList<? extends String> list,String name,int index,
                                                                boolean selected,boolean focus) {
                    append(name);
                    append(index==0 ? " · исходная" : " · целевая",SimpleTextAttributes.GRAYED_ATTRIBUTES);
                }
            })
            .setTitle("Скопировать имя ветки").setItemChosenCallback(ReviewHeader::copy)
            .createPopup().showUnderneathOf(branches);
    }
    @Override public void fetchAndCheckoutRemoteBranch() { detail.checkout.request(null); }

    @Override public StateFlow<List<ReviewCommit>> getReviewCommits() { return commits; }
    @Override public StateFlow<ReviewCommit> getSelectedCommit() { return selected; }
    @Override public StateFlow<Integer> getSelectedCommitIndex() { return index; }
    @Override public String commitHash(ReviewCommit commit) { return ReviewData.shortHash(commit.id()); }
    @Override public void selectCommit(int position) {
        if (position < -1 || position>=commits.getValue().size() || index.getValue()==position) return;
        detail.chooseCommit(position==-1 ? null : commits.getValue().get(position));
    }
    @Override public void selectNextCommit() { selectCommit(index.getValue()+1); }
    @Override public void selectPreviousCommit() { selectCommit(index.getValue()-1); }
    void dispose() { CoroutineScopeKt.cancel(scope,(CancellationException)null); }
}
