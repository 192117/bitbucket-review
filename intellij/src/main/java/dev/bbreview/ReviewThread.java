package dev.bbreview;

import com.intellij.collaboration.ui.codereview.comment.CodeReviewCommentUIUtil;
import com.intellij.collaboration.ui.codereview.timeline.CollapsibleTimelineItemViewModel;
import com.intellij.collaboration.ui.codereview.timeline.TimelineDiffComponentFactory;
import com.intellij.collaboration.ui.codereview.timeline.thread.CodeReviewFoldableThreadViewModel;
import com.intellij.collaboration.ui.codereview.timeline.thread.CodeReviewResolvableItemViewModel;
import com.intellij.collaboration.ui.codereview.user.CodeReviewUser;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.WrapLayout;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.flow.MutableStateFlow;
import kotlinx.coroutines.flow.StateFlow;

import javax.swing.*;
import java.awt.FlowLayout;
import java.awt.event.ActionListener;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.function.Function;
import java.util.function.Consumer;

import static dev.bbreview.ReviewStyle.*;
import static kotlinx.coroutines.flow.StateFlowKt.MutableStateFlow;

// The platform owns the controls. A refreshed Bitbucket snapshot replaces this view model.
final class ReviewThread implements CodeReviewFoldableThreadViewModel, CodeReviewResolvableItemViewModel,
        CollapsibleTimelineItemViewModel, CodeReviewFoldableThreadViewModel.RepliesStateData {
    private final ReviewDetail detail;
    private final Note note;
    private final List<Note> replies;
    private final Consumer<ReviewThread> expand;
    private final MutableStateFlow<Boolean> collapsed = MutableStateFlow(true);
    private final MutableStateFlow<Boolean> folded = MutableStateFlow(true);

    ReviewThread(ReviewDetail detail, Note note, Consumer<ReviewThread> expand) {
        this.detail = detail;
        this.note = note;
        this.replies = ThreadUi.flatten(note.replies());
        this.expand = expand;
    }

    JComponent controls(CoroutineScope scope) {
        var actions = CodeReviewCommentUIUtil.INSTANCE.createFoldedThreadControlsIn(scope,this,
            (user,size) -> Ui.initials(((Author)user).name(),size));
        // Keep the native reply group intact while Resolve can move onto its own row.
        actions.setLayout(new WrapLayout(FlowLayout.LEADING,px(GAP),px(TIGHT)));
        actions.setMinimumSize(JBUI.emptySize());
        return actions;
    }

    JComponent file(CoroutineScope scope, Function<CoroutineScope,JComponent> preview) {
        ActionListener jump = e -> detail.jump(note);
        return TimelineDiffComponentFactory.INSTANCE.createDiffWithHeader(
            scope,this,note.anchor().path(),MutableStateFlow(jump),preview::apply);
    }

    @Override public StateFlow<Boolean> getCollapsible() { return MutableStateFlow(note.anchor()!=null && note.anchor().line()>0); }
    @Override public StateFlow<Boolean> getCollapsed() { return collapsed; }
    @Override public void setCollapsed(boolean value) { collapsed.setValue(value); }
    @Override public StateFlow<Boolean> getCanCreateReplies() { return MutableStateFlow(detail.writable() && !note.resolved()); }
    @Override public StateFlow<Boolean> isBusy() { return MutableStateFlow(detail.writing()); }
    @Override public StateFlow<Boolean> getRepliesFolded() { return folded; }
    @Override public void unfoldReplies() {
        if (note.anchor()!=null && note.anchor().line()>0) setCollapsed(false);
        showReplies();
    }
    void showReplies() {
        folded.setValue(false);
        expand.accept(this);
    }
    void fold() {
        folded.setValue(true);
        setCollapsed(true);
    }

    @Override public StateFlow<Boolean> isResolved() { return MutableStateFlow(note.resolved()); }
    @Override public StateFlow<Boolean> getCanChangeResolvedState() {
        return MutableStateFlow(detail.writable() && note.transitionable() && !detail.data.pendingReply(note));
    }
    @Override public void changeResolvedState() { detail.resolve(note); }
    @Override public StateFlow<RepliesStateData> getRepliesState() { return MutableStateFlow(this); }
    @Override public int getRepliesCount() { return replies.size(); }
    @Override public Date getLastReplyDate() {
        long date = replies.stream().mapToLong(Note::created).max().orElse(0);
        return date==0 ? null : new Date(date);
    }

    private record Author(String name) implements CodeReviewUser {
        @Override public String getAvatarUrl() { return ""; }
    }

    @Override public Set<CodeReviewUser> getRepliesAuthors() {
        return replies.stream().map(reply -> new Author(reply.author()))
            .collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
