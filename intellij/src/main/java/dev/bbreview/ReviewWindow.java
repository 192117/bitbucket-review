package dev.bbreview;

import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.*;
import com.intellij.openapi.wm.*;
import com.intellij.ui.content.ContentFactory;
import org.jetbrains.annotations.NotNull;

public final class ReviewWindow implements ToolWindowFactory, DumbAware {
    static final String ID = "Bitbucket Pull Requests";

    @Override public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow window) {
        ReviewPanel panel = new ReviewPanel(project, window);
        var content = ContentFactory.getInstance().createContent(panel, "Bitbucket", false);
        content.setCloseable(false);
        content.setDisposer(panel);
        window.getContentManager().addContent(content);
        panel.attach(content);
    }

    static void configure(Project project) {
        ShowSettingsUtil.getInstance().showSettingsDialog(project, ReviewConfigurable.class);
    }

    public static final class Open extends DumbAwareAction {
        @Override public void actionPerformed(@NotNull AnActionEvent e) {
            if (e.getProject() == null) return;
            ToolWindow window = ToolWindowManager.getInstance(e.getProject()).getToolWindow(ID);
            if (window != null) window.activate(null);
        }
    }

    public static final class Configure extends DumbAwareAction {
        @Override public void actionPerformed(@NotNull AnActionEvent e) {
            if (e.getProject() != null) configure(e.getProject());
        }
    }
}
