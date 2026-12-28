package dev.bbreview;

import com.intellij.collaboration.ui.CollaborationToolsUIUtil;
import com.intellij.collaboration.ui.CollaborationToolsUIUtilKt;
import com.intellij.collaboration.ui.ComponentListPanelFactory;
import com.intellij.collaboration.ui.codereview.CodeReviewChatItemUIUtil;
import com.intellij.collaboration.ui.codereview.CodeReviewChatItemUIUtil.ComponentType;
import com.intellij.collaboration.ui.codereview.CodeReviewTimelineUIUtil;
import com.intellij.collaboration.ui.codereview.timeline.thread.TimelineThreadCommentsPanel;
import com.intellij.ui.CollectionListModel;
import com.intellij.ui.ColorUtil;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.panels.NonOpaquePanel;
import com.intellij.util.ui.JBFont;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import kotlin.Unit;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.LayoutManager;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static com.intellij.collaboration.ui.CollaborationToolsUIUtilKt.VerticalListPanel;
import static dev.bbreview.ReviewStyle.*;

/** One native review surface per discussion, shared by the timeline and diff inlays. */
final class ThreadUi {
    private static final Method FOCUS_PANEL = PlatformApi.find(CollaborationToolsUIUtilKt.class,
        "FocusAwareClippingRoundedPanel", int.class, Color.class, LayoutManager.class);
    private static final Color ACCENT = JBUI.CurrentTheme.Link.Foreground.ENABLED;
    private static final JBColor OUTLINE = JBColor.lazy(() -> ColorUtil.mix(UIUtil.getPanelBackground(),JBColor.foreground(),.30));
    private static final JBColor ACTIVE_BACKGROUND = JBColor.lazy(() -> ColorUtil.mix(UIUtil.getPanelBackground(),ACCENT,.12));
    private static final JBColor OPEN_BACKGROUND = JBColor.lazy(() -> ColorUtil.mix(UIUtil.getPanelBackground(),JBColor.foreground(),.055));

    static JComponent frame(JComponent body, boolean resolved, boolean highlight) {
        var border = highlight ? ACCENT : OUTLINE;
        JPanel panel = FOCUS_PANEL == null
            ? CollaborationToolsUIUtilKt.ClippingRoundedPanel(GAP,border,new BorderLayout())
            : PlatformApi.call(FOCUS_PANEL,null,GAP,border,new BorderLayout());
        panel.setBackground(highlight ? ACTIVE_BACKGROUND : resolved ? JBColor.PanelBackground : OPEN_BACKGROUND);
        panel.add(body);
        return panel;
    }

    static JComponent card(String author,long created,JComponent content,ComponentType type,boolean resolved) {
        var header = new NonOpaquePanel(new BorderLayout(px(RELATED),0));
        var title = CodeReviewTimelineUIUtil.INSTANCE.createTitleTextPane(ReviewData.shortName(author),null,null);
        title.setToolTipText("Автор · "+author);
        header.add(title);
        if (created>0 || resolved) {
            var date = Ui.plain(Ui.time(created));
            date.setFont(JBFont.small());
            date.setForeground(UIUtil.getContextHelpForeground());
            date.setMinimumSize(JBUI.emptySize());
            var badge = resolved ? CollaborationToolsUIUtil.INSTANCE.createTagLabel("РЕШЕНО") : null;
            var metadata = Ui.bar(null,created>0 ? date : null,badge);
            metadata.setOpaque(false);
            header.add(metadata,BorderLayout.EAST);
        }
        return CodeReviewChatItemUIUtil.INSTANCE.build(type,size -> Ui.initials(author,size),content,builder -> {
            builder.withHeader(header,null);
            builder.setIconTooltip("Автор · "+author);
            return Unit.INSTANCE;
        });
    }

    static List<Note> flatten(List<Note> notes) {
        if (notes.stream().allMatch(n -> n.replies().isEmpty())) return notes;
        List<Note> result = new ArrayList<>();
        for (Note note : notes) {
            result.add(note);
            result.addAll(flatten(note.replies()));
        }
        return result;
    }

    static JComponent replies(List<Note> replies,ComponentType type,Function<Note,JComponent> content) {
        var notes = flatten(replies);
        Function<Note,JComponent> item = n -> card(n.author(),n.created(),content.apply(n),type,false);
        if (notes.size()<=TimelineThreadCommentsPanel.FOLD_THRESHOLD)
            return ComponentListPanelFactory.INSTANCE.createVertical(new CollectionListModel<>(notes),0,item::apply);

        // As in the GitLab diff, build hidden messages (and their attachments) only when expanded.
        var panel = VerticalListPanel(0);
        panel.add(item.apply(notes.getFirst()));
        var middle = new NonOpaquePanel();
        var hidden = new CollectionListModel<>(notes.subList(1,notes.size()-1));
        var more = TimelineThreadCommentsPanel.Companion.createUnfoldComponent(hidden.getSize(),event -> {
            middle.setContent(ComponentListPanelFactory.INSTANCE.createVertical(hidden,0,item::apply));
            return Unit.INSTANCE;
        });
        more.setBorder(JBUI.Borders.empty(RELATED,type.getFullLeftShift(),RELATED,0));
        middle.setContent(more);
        panel.add(middle);
        panel.add(item.apply(notes.getLast()));
        return panel;
    }
}
