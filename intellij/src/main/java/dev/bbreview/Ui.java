package dev.bbreview;

import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.SearchTextField;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.util.ui.AvatarIcon;
import com.intellij.util.ui.AvatarPresentation;
import com.intellij.util.ui.JBFont;
import com.intellij.util.ui.WrapLayout;
import static dev.bbreview.ReviewStyle.*;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.*;
import com.intellij.util.ui.JBUI;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import java.awt.*;
import java.awt.event.*;
import java.time.*;
import java.time.format.DateTimeFormatter;

final class Ui {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yy HH:mm");

    static String time(long millis) {
        return millis > 0 ? DATE.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())) : "";
    }

    static JPanel row(Component... parts) {
        return line(new FlowLayout(FlowLayout.LEADING,px(RELATED),0),parts);
    }

    static JPanel wrap(Component... parts) {
        var panel = line(new WrapLayout(FlowLayout.LEADING,px(GAP),px(TIGHT)),parts);
        panel.setMinimumSize(JBUI.emptySize());
        return panel;
    }

    private static JPanel line(LayoutManager layout,Component[] parts) {
        JPanel p = new JPanel(layout);
        p.setOpaque(false);
        for (var c : parts) p.add(c);
        return p;
    }

    static JPanel bar(Component left, Component center, Component right) {
        JPanel p = new JPanel(new BorderLayout(px(RELATED), 0));
        if (left != null) p.add(left, BorderLayout.WEST);
        if (center != null) p.add(center);
        if (right != null) p.add(right, BorderLayout.EAST);
        return p;
    }

    static JPanel box(Component top, Component center, Component bottom) {
        JPanel p = new JPanel(new BorderLayout(0, px(GAP)));
        if (top != null) p.add(top, BorderLayout.NORTH);
        if (center != null) p.add(center);
        if (bottom != null) p.add(bottom, BorderLayout.SOUTH);
        return p;
    }

    static JButton action(String text, Runnable task) {
        JButton b = new JButton(text);
        b.addActionListener(e -> task.run());
        return b;
    }

    static JButton icon(Icon icon, String name, Runnable task) {
        JButton b = action("", task);
        b.setIcon(icon);
        b.setToolTipText(name);
        b.getAccessibleContext().setAccessibleName(name);
        b.setBorder(JBUI.Borders.empty(TIGHT));
        b.setPreferredSize(ActionToolbar.DEFAULT_MINIMUM_BUTTON_SIZE);
        b.setMinimumSize(ActionToolbar.DEFAULT_MINIMUM_BUTTON_SIZE);
        b.setMargin(JBUI.insets(0));
        b.setContentAreaFilled(false);
        b.setRolloverEnabled(true);
        b.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) { b.setContentAreaFilled(true); }
            @Override public void mouseExited(MouseEvent e) { b.setContentAreaFilled(false); }
        });
        return b;
    }

    static JLabel plain(String text) {
        JLabel label = new JLabel();
        label.putClientProperty("html.disable", Boolean.TRUE);
        label.setText(text);
        return label;
    }

    static JBTextArea text(String value) {
        JBTextArea t = new JBTextArea(value);
        t.setEditable(false);
        t.setLineWrap(true);
        t.setWrapStyleWord(true);
        t.setMinimumSize(JBUI.emptySize());
        t.setOpaque(false);
        t.setFont(JBFont.label());
        t.setForeground(JBColor.foreground());
        t.setCaretPosition(0);
        return t;
    }

    static JBTextField search(String hint, Runnable update) {
        JBTextField field = new JBTextField();
        field.getEmptyText().setText(hint);
        field.getDocument().addDocumentListener(new DocumentAdapter() {
            @Override protected void textChanged(DocumentEvent e) { update.run(); }
        });
        return field;
    }

    static SearchTextField searchBox(String hint, Runnable update) {
        SearchTextField field = new SearchTextField(false);
        field.getTextEditor().getEmptyText().setText(hint);
        field.addDocumentListener(new DocumentAdapter() {
            @Override protected void textChanged(DocumentEvent e) { update.run(); }
        });
        return field;
    }

    static ActionLink link(String text, Runnable task) {
        var link = new ActionLink();
        link.putClientProperty("html.disable",true);
        link.setText(text);
        link.addActionListener(e -> task.run());
        return link;
    }

    static JBScrollPane scroll(Component component) {
        var pane = new JBScrollPane(component);
        pane.setBorder(JBUI.Borders.empty());
        pane.setViewportBorder(null);
        return pane;
    }

    static Icon initials(String name, int size) {
        String display = name.isBlank() ? "?" : name.strip();
        String[] parts = display.split("\\s+",3);
        StringBuilder initials = new StringBuilder();
        for (int i=0;i<Math.min(2,parts.length);i++)
            initials.appendCodePoint(Character.toUpperCase(parts[i].codePointAt(0)));
        // AvatarIcon paints light initials. Keep both gradient stops legible on either IDE theme.
        float hue = Math.floorMod(display.hashCode(),360)/360f;
        return new AvatarIcon(size,1.0,new AvatarPresentation() {
            @Override public String getShortName() { return initials.toString(); }
            @Override public Color getColor1() { return Color.getHSBColor(hue,.56f,.50f); }
            @Override public Color getColor2() { return Color.getHSBColor(hue+.08f,.74f,.43f); }
        });
    }

    static void activate(JComponent where, Runnable task) {
        where.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER,0), "openItem");
        where.getActionMap().put("openItem", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) { task.run(); }
        });
        where.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e) && e.getClickCount() == 2) task.run();
            }
        });
    }
}
