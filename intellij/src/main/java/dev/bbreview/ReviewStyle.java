package dev.bbreview;

import com.intellij.ide.ui.UISettings;
import com.intellij.ui.JBColor;
import com.intellij.util.ui.JBUI;

/** Unscaled gaps for plugin-owned layouts. Native component insets take precedence. */
final class ReviewStyle {
    static final int TIGHT = 2, RELATED = 4, GAP = 8, INSET = 12, GROUP = 16, SECTION = 24;
    static final JBColor WARNING = JBColor.lazy(JBUI.CurrentTheme.Label::warningForeground);

    private ReviewStyle() {}

    static int px(int units) {
        return JBUI.scale(units);
    }

    static int inset() {
        return UISettings.getInstance().getCompactMode() ? GAP : INSET;
    }

    static int group() {
        return UISettings.getInstance().getCompactMode() ? INSET : GROUP;
    }
}
