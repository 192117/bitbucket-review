package dev.bbreview;

import com.intellij.ide.BrowserUtil;
import com.intellij.ide.passwordSafe.PasswordSafe;
import com.intellij.ide.impl.TrustedProjects;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.JBColor;
import com.intellij.ui.SimpleListCellRenderer;
import com.intellij.ui.TitledSeparator;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBPasswordField;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBFont;
import com.intellij.util.ui.UIUtil;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import java.awt.BorderLayout;
import java.awt.GridBagConstraints;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import dev.bbreview.Mapping.Remote;
import dev.bbreview.Settings.Account;
import dev.bbreview.Settings.Binding;
import dev.bbreview.Settings.Data;
import static dev.bbreview.Ui.*;
import static dev.bbreview.ReviewStyle.*;

public final class ReviewConfigurable implements Configurable {
    private static final String AUTO = "Авто", MANUAL = "Вручную", OFF = "Отключено";
    static final String SSL_RISK = "Проверка SSL отключена. Токен и данные могут быть перехвачены.";
    private final Project project;
    private final String scope;
    private final Map<String, char[]> tokens = new HashMap<>();
    private final Set<String> changed = new HashSet<>();
    private Data baseline, draft;
    private boolean loading, dirty;

    private ComboBox<Remote> remotes;
    private ComboBox<String> mode;
    private ComboBox<Account> accounts;
    private JBTextField key, slug;
    private JBTextArea path, address, hint, warning, testResult;
    private JButton edit, removeAccount, removeRepo, test;
    private ActionLink alias, rebind;
    private final Map<AgentBridge.Access, JBCheckBox> agents = new java.util.EnumMap<>(AgentBridge.Access.class);
    private ComboBox<String> agentScope;
    private JBTextField agentKeys;

    public ReviewConfigurable(Project project) {
        this.project = project;
        scope = Settings.scope(project);
    }

    @Override public String getDisplayName() { return "Bitbucket"; }
    @Override public boolean isModified() {
        return dirty || draft != null && (!baseline.agentPermissions.equals(draft.agentPermissions)
            || !baseline.agentScopes.equals(draft.agentScopes));
    }

    private static JBTextArea help(String value) {
        var note = text(value);
        note.setFont(JBFont.small());
        note.setForeground(UIUtil.getContextHelpForeground());
        return note;
    }

    private static FormBuilder form() {
        // FormBuilder scales its insets. Keep all value fields aligned at both edges.
        return new FormBuilder() {
            @Override protected int getFill(JComponent c) {
                return c instanceof JComboBox<?> || c instanceof JTextField
                    ? GridBagConstraints.HORIZONTAL : super.getFill(c);
            }
        }.setVerticalGap(GAP).setHorizontalGap(inset());
    }

    @Override public JComponent createComponent() {
        if (project.isDefault() || !TrustedProjects.isTrusted(project))
            return text("Откройте доверенный проект, чтобы настроить Bitbucket.");

        remotes = new ComboBox<>(0);
        remotes.setRenderer(new SimpleListCellRenderer<Remote>() {
            @Override public void customize(JList<? extends Remote> list, Remote r, int index, boolean selected, boolean focused) {
                putClientProperty("html.disable", true);
                if (r == null) { setText(""); return; }
                Binding b = draft == null ? null : Mapping.binding(draft, scope, r);
                setText(!r.manual() || b == null ? r.title() : b.projectKey + "/" + b.slug + "  ·  без Git");
            }
        });
        accounts = new ComboBox<>(0);
        accounts.setRenderer(new SimpleListCellRenderer<Account>() {
            @Override public void customize(JList<? extends Account> list, Account a, int index, boolean selected, boolean focused) {
                putClientProperty("html.disable", true);
                setText(a == null ? "Выберите или добавьте аккаунт" : a.toString());
            }
        });
        mode = new ComboBox<>(new String[]{AUTO, MANUAL, OFF});
        mode.setMinLength(MANUAL.length());
        key = new JBTextField();
        slug = new JBTextField();
        key.getEmptyText().setText("Ключ проекта");
        slug.getEmptyText().setText("Имя из URL репозитория");
        hint = help("");
        path = help("");
        address = help("");
        warning = text(SSL_RISK);
        warning.setForeground(WARNING);
        testResult = text("");
        testResult.getAccessibleContext().setAccessibleName("Результат проверки подключения");
        edit = link("Изменить", () -> accountDialog(selected()));
        removeAccount = link("Удалить", this::deleteAccount);
        removeRepo = link("Убрать", this::deleteManual);
        test = action("Проверить подключение", this::testConnection);
        alias = new ActionLink("");
        alias.addActionListener(e -> changeAlias());
        rebind = new ActionLink("Подтвердить новый адрес");
        rebind.addActionListener(e -> { updateBinding(); showRemote(); });

        remotes.addActionListener(e -> { if (!loading) showRemote(); });
        mode.addActionListener(e -> {
            if (loading) return;
            updateBinding();
            showRemote();
        });
        accounts.addActionListener(e -> {
            if (loading || selected() == null) return;
            setExplicit();
        });
        var fields = new DocumentAdapter() {
            @Override protected void textChanged(DocumentEvent e) {
                if (!loading) updateBinding();
            }
        };
        key.getDocument().addDocumentListener(fields);
        slug.getDocument().addDocumentListener(fields);
        var builder = form()
            .addComponent(new TitledSeparator("Репозитории проекта"))
            .addLabeledComponent("Git remote", remotes)
            .addComponentToRightColumn(path, RELATED)
            .addComponentToRightColumn(address, TIGHT)
            .addComponentToRightColumn(wrap(link("Без Git…", this::addManual), removeRepo), RELATED)
            .addLabeledComponent("Режим", mode, inset())
            .addComponentToRightColumn(hint, RELATED)
            .addComponentToRightColumn(rebind, RELATED)
            .addComponent(new TitledSeparator("Подключение"), group())
            .addLabeledComponent("Аккаунт", accounts)
            .addComponentToRightColumn(help("Выбранный аккаунт будет доступен для автоопределения в этом проекте."), RELATED)
            .addComponentToRightColumn(wrap(link("Добавить…", () -> accountDialog(null)), edit, removeAccount), RELATED)
            .addComponentToRightColumn(warning)
            .addLabeledComponent("Ключ проекта", key, inset())
            .addLabeledComponent("Репозиторий", slug)
            .addComponentToRightColumn(alias, RELATED)
            .addComponentToRightColumn(test, inset())
            .addComponentToRightColumn(testResult, RELATED);
        if (ApplicationManager.getApplication().getExtensionArea().hasExtensionPoint("com.intellij.mcpServer.mcpToolset")) {
            builder.addComponent(new TitledSeparator("Агенты · JetBrains MCP"), group());
            agentScope = new ComboBox<>(new String[]{"Подключённый репозиторий", "Выбранные проекты", "Все доступные репозитории"});
            agentKeys = new JBTextField();
            agentKeys.getEmptyText().setText("Ключи проектов через запятую, например APP, CORE");
            agentKeys.getAccessibleContext().setAccessibleName("Ключи проектов Bitbucket для MCP");
            agentScope.addActionListener(event -> changeAgentScope());
            agentKeys.getDocument().addDocumentListener(new DocumentAdapter() {
                @Override protected void textChanged(DocumentEvent event) { changeAgentScope(); }
            });
            for (var access : AgentBridge.Access.values()) {
                var box = new JBCheckBox(access.label);
                agents.put(access, box);
                builder.addComponent(box, RELATED);
                box.addActionListener(event -> {
                    access.set(draft,scope,box.isSelected());
                    if (access == AgentBridge.Access.READ && !box.isSelected()) {
                        for (var account : draft.accounts) draft.agentScopes.remove(scope + "/" + account.id);
                        showAgentScope();
                    }
                    updatePermissions();
                });
                if (access == AgentBridge.Access.READ) {
                    builder.addLabeledComponent("Область MCP", agentScope, RELATED)
                        .addComponentToRightColumn(agentKeys, RELATED)
                        .addComponentToRightColumn(help("Для выбранного аккаунта. При смене области заново разрешите черновики и публикацию."), RELATED);
                }
            }
            builder.addComponent(help("Агент может передать код и обсуждения своему провайдеру. " +
                "Изменение и удаление черновиков, публикацию и смену ветки вы подтверждаете в IDE."),RELATED);
        }
        JPanel panel = new JPanel(new BorderLayout());
        panel.add(builder.getPanel(), BorderLayout.NORTH);
        reset();
        return panel;
    }

    private Remote remote() { return (Remote) remotes.getSelectedItem(); }
    private Account selected() { return (Account) accounts.getSelectedItem(); }

    private void showAgentScope() {
        if (agentScope == null) return;
        boolean previous = loading;
        loading = true;
        String value = selected() == null ? "" : draft.agentScopes.getOrDefault(scope + "/" + selected().id, "");
        agentScope.setSelectedIndex(value.isEmpty() ? 0 : value.equals(AgentScope.ALL) ? 2 : 1);
        agentKeys.setText(value.startsWith(AgentScope.KEYS) ? value.substring(AgentScope.KEYS.length()) : "");
        loading = previous;
        updatePermissions();
    }

    private void changeAgentScope() {
        if (loading || selected() == null) return;
        String id = scope + "/" + selected().id;
        switch (agentScope.getSelectedIndex()) {
            case 1 -> draft.agentScopes.put(id, AgentScope.KEYS + agentKeys.getText());
            case 2 -> draft.agentScopes.put(id, AgentScope.ALL);
            default -> draft.agentScopes.remove(id);
        }
        AgentBridge.Access.DRAFTS.set(draft, scope, false);
        AgentBridge.Access.PUBLISH.set(draft, scope, false);
        updatePermissions();
    }

    private void updatePermissions() {
        if (agentScope != null) {
            agentScope.setEnabled(AgentBridge.Access.READ.allowed(draft, scope) && selected() != null && accounts.isEnabled());
            agentKeys.setVisible(agentScope.getSelectedIndex() == 1);
            agentKeys.setEnabled(agentScope.isEnabled());
        }
        agents.forEach((access,box) -> {
            box.setEnabled(access == AgentBridge.Access.READ || AgentBridge.Access.READ.allowed(draft,scope));
            box.setSelected(access.allowed(draft,scope));
        });
    }

    @Override public void reset() {
        if (remotes == null) return;
        discardTokens();
        changed.clear();
        baseline = Settings.get().getState();
        draft = baseline.copy();
        updatePermissions();
        dirty = false;
        loading = true;
        List<Remote> entries = new ArrayList<>(Settings.remotes(project));
        for (Binding b : draft.bindings)
            if (b.scope.equals(scope) && b.root.isEmpty()) entries.add(Mapping.manual(b.remote));
        if (entries.isEmpty()) entries.add(Mapping.manual(UUID.randomUUID().toString()));
        remotes.setModel(new DefaultComboBoxModel<>(entries.toArray(Remote[]::new)));
        showRemote();
    }

    private void showRemote() {
        Remote r = remote();
        if (r == null) return;
        loading = true;
        Binding b = Mapping.binding(draft, scope, r);
        mode.setSelectedItem(b == null ? (r.manual() ? MANUAL : AUTO) : b.disabled ? OFF : MANUAL);
        mode.setEnabled(!r.manual());
        removeRepo.setVisible(r.manual() && (b != null || remotes.getItemCount() > 1));
        path.setText(r.manual() ? "Укажите проект и репозиторий Bitbucket вручную." : r.root());
        address.setVisible(!r.manual());
        address.setText((r.fetch() == null ? "Адрес Git не распознан однозначно" : r.fetch().clean())
                + (r.push().isEmpty() ? "" : "   ·   push: " + r.push()));
        boolean assigned = b != null && !b.disabled;
        boolean stale = assigned && !r.fingerprint().equals(b.fingerprint);
        Account account = assigned ? draft.account(b.account) : Mapping.autoAccount(draft, scope, r);
        accounts.setModel(new DefaultComboBoxModel<>(draft.accounts.toArray(Account[]::new)));
        accounts.setSelectedItem(account);
        accounts.setToolTipText(account == null ? null : account.toString());
        remotes.setToolTipText(r.manual() || r.fetch() == null ? null : r.fetch().clean());
        rebind.setVisible(stale);
        hint.setForeground(stale ? WARNING : UIUtil.getContextHelpForeground());
        address.setForeground(stale ? JBColor.foreground() : UIUtil.getContextHelpForeground());
        key.setText(assigned ? b.projectKey : r.fetch() == null ? "" : r.fetch().project());
        slug.setText(assigned ? b.slug : r.fetch() == null ? "" : r.fetch().slug());
        boolean explicit = MANUAL.equals(mode.getSelectedItem());
        boolean off = OFF.equals(mode.getSelectedItem());
        key.setEnabled(explicit && !stale);
        slug.setEnabled(explicit && !stale);
        accounts.setEnabled(!off && !stale);
        showAgentScope();
        edit.setEnabled(!off && account != null);
        removeAccount.setEnabled(!off && account != null);
        warning.setVisible(!off && account != null && draft.insecureServers.contains(account.server));
        if (off) hint.setText("Этот remote отключён. Автоматические запросы остановлены.");
        else if (stale) hint.setText("Адрес Git изменился. Сверьте его перед повторной привязкой.");
        else if (assigned && account == null) hint.setText("Выберите аккаунт для привязки.");
        else if (explicit) hint.setText("Привязка действует только для выбранного репозитория.");
        else if (account == null) hint.setText("Выберите или добавьте аккаунт, чтобы связать этот remote вручную.");
        else hint.setText("Определено по адресу Git. Для изменения полей выберите «Вручную».");
        String server = r.fetch() == null ? null : draft.aliases.get(Mapping.aliasKey(scope, r));
        alias.setVisible(!off && !stale && r.fetch() != null && (account != null || server != null));
        if (r.fetch() != null) alias.setText((server == null ? "Запомнить сервер для " : "Забыть правило для ") + r.fetch().host());
        alias.setToolTipText(alias.getText());
        testResult.setText("");
        test.setEnabled(!off && account != null && !stale);
        loading = false;
    }

    private void setExplicit() {
        loading = true;
        draft.enable(scope, selected());
        mode.setSelectedItem(MANUAL);
        updateBinding();
        showRemote();
    }

    private void updateBinding() {
        Remote r = remote();
        draft.bindings.removeIf(b -> r.matches(scope, b));
        if (!AUTO.equals(mode.getSelectedItem())) {
            Binding b = new Binding();
            b.scope = scope;
            b.root = r.root();
            b.remote = r.name();
            b.disabled = OFF.equals(mode.getSelectedItem());
            if (!b.disabled) {
                b.fingerprint = r.fingerprint();
                b.account = selected() == null ? "" : selected().id;
                b.projectKey = key.getText().strip();
                b.slug = slug.getText().strip();
            }
            draft.bindings.add(b);
        }
        changed.add(bindingId(r.root(), r.name()));
        testResult.setText("");
        remotes.repaint();
        dirty = true;
    }

    private static String bindingId(String root, String remote) { return root + "\n" + remote; }

    private void addManual() {
        Remote r = Mapping.manual(UUID.randomUUID().toString());
        remotes.addItem(r);
        remotes.setSelectedItem(r);
    }

    private void deleteManual() {
        Remote r = remote();
        dirty |= draft.bindings.removeIf(b -> r.matches(scope, b));
        if (remotes.getItemCount() == 1) remotes.addItem(Mapping.manual(UUID.randomUUID().toString()));
        remotes.removeItem(r);
        showRemote();
    }

    private void changeAlias() {
        Remote r = remote();
        String id = Mapping.aliasKey(scope, r);
        if (!draft.aliases.containsKey(id)) {
            String affected = Settings.remotes(project).stream()
                .filter(g -> g.fetch() != null && g.fetch().host().equals(r.fetch().host()))
                .filter(g -> Mapping.binding(draft, scope, g) == null)
                .map(Remote::title).collect(Collectors.joining("\n"));
            String message = "Для хоста " + r.fetch().host() + " в этом проекте будет использоваться " + selected().server
                    + ". Явные привязки не изменятся.\n\nСейчас в режиме Авто:\n" + (affected.isBlank() ? "Нет" : affected);
            if (Messages.showYesNoDialog(project, message, "Правило для хоста", "Сохранить", "Отмена", Messages.getQuestionIcon()) != Messages.YES) return;
            draft.aliases.put(id, selected().server);
        } else draft.aliases.remove(id);
        dirty = true;
        showRemote();
    }

    private void accountDialog(Account previous) {
        AccountEditor dialog = new AccountEditor(previous);
        if (!dialog.showAndGet()) return;
        Account updated = dialog.result;
        dirty = true;
        if (previous != null) draft.accounts.set(draft.accounts.indexOf(previous), updated);
        else draft.accounts.add(updated);
        draft.insecureServers.remove(updated.server);
        if (dialog.insecure.isSelected()) draft.insecureServers.add(updated.server);
        if (dialog.secret.length != 0) wipe(tokens.put(updated.id, dialog.secret));
        if (previous == null && !rebind.isVisible() && !OFF.equals(mode.getSelectedItem())) {
            loading = true;
            accounts.addItem(updated);
            accounts.setSelectedItem(updated);
            setExplicit();
        } else showRemote();
    }

    private final class AccountEditor extends DialogWrapper {
        private final JBTextField server = new JBTextField(34);
        private final JBTextField login = new JBTextField();
        private final JBPasswordField password = new JBPasswordField();
        private final JBCheckBox insecure = new JBCheckBox("Отключить проверку SSL");
        private final JBCheckBox write = new JBCheckBox("Разрешить комментарии и решения");
        private final JBTextArea alert = text("");
        private final Account previous;
        private Account result;
        private char[] secret;

        AccountEditor(Account old) {
            super(project);
            previous = old;
            setTitle(old == null ? "Новый аккаунт Bitbucket" : "Аккаунт Bitbucket");
            setOKButtonText(old == null ? "Добавить" : "Готово");
            server.getEmptyText().setText("https://bitbucket.example.org");
            login.getEmptyText().setText("Имя пользователя Bitbucket");
            // A change in the destination or login requires a new profile and an explicit new token.
            if (old != null) {
                server.setText(old.server);
                server.setEditable(false);
                login.setText(old.login);
                login.setEditable(false);
                write.setSelected(old.write);
                insecure.setSelected(draft.insecureServers.contains(old.server));
                password.getEmptyText().setText("Пустое поле сохранит текущий токен");
            }
            server.getDocument().addDocumentListener(new DocumentAdapter() {
                @Override protected void textChanged(DocumentEvent e) {
                    if (password.getDocument().getLength() > 0) password.setText("");
                    try { insecure.setSelected(draft.insecureServers.contains(Mapping.server(server.getText()))); }
                    catch (IllegalArgumentException ex) { insecure.setSelected(false); }
                }
            });
            login.getDocument().addDocumentListener(new DocumentAdapter() {
                @Override protected void textChanged(DocumentEvent e) {
                    if (password.getDocument().getLength() > 0) password.setText("");
                }
            });
            insecure.addItemListener(e -> showSslState());
            showSslState();
            init();
        }

        private void showSslState() {
            alert.setText(insecure.isSelected() ? SSL_RISK : "Сертификат и имя сервера будут проверены.");
            alert.setForeground(insecure.isSelected() ? WARNING : UIUtil.getContextHelpForeground());
        }

        @Override public JComponent getPreferredFocusedComponent() { return previous == null ? server : password; }

        @Override protected JComponent createCenterPanel() {
            ActionLink profile = new ActionLink("Управление токенами Bitbucket");
            profile.setExternalLinkIcon();
            profile.addActionListener(e -> {
                if (login.getText().isBlank()) {
                    Messages.showErrorDialog(login, "Сначала укажите логин.", "Bitbucket");
                    return;
                }
                try { BrowserUtil.browse(Mapping.server(server.getText()) + "/plugins/servlet/access-tokens/users/"
                            + URLEncoder.encode(login.getText().strip(), StandardCharsets.UTF_8) + "/manage"); }
                catch (IllegalArgumentException ex) { Messages.showErrorDialog(server, "Сначала укажите HTTPS-адрес.", "Bitbucket"); }
            });
            return form()
                .addLabeledComponent("Адрес сервера", server)
                .addComponentToRightColumn(insecure, RELATED)
                .addComponentToRightColumn(alert, TIGHT)
                .addComponentToRightColumn(help("Режим SSL общий для всех аккаунтов на этом сервере."), TIGHT)
                .addLabeledComponent("Логин", login, group())
                .addLabeledComponent("HTTP-токен", password)
                .addComponentToRightColumn(profile, RELATED)
                .addComponentToRightColumn(help("Токен хранится в Password Safe. Для смены адреса или логина добавьте новый аккаунт."), RELATED)
                .addComponentToRightColumn(write, group())
                .addComponentToRightColumn(help("По умолчанию доступен просмотр. Для записи может потребоваться Repository write."), TIGHT)
                .getPanel();
        }

        @Override protected ValidationInfo doValidate() {
            String url;
            try { url = Mapping.server(server.getText()); }
            catch (IllegalArgumentException ex) { return new ValidationInfo("Укажите HTTPS-адрес сервера без параметров и логина.", server); }
            String user = login.getText().strip();
            if (user.isBlank() || user.matches(".*[\\s:<>].*")) return new ValidationInfo("Проверьте логин Bitbucket.", login);
            if (previous == null && draft.account(url, user) != null)
                return new ValidationInfo("Такой аккаунт уже добавлен. Выберите «Изменить».", login);
            if (previous == null && password.getDocument().getLength() == 0)
                return new ValidationInfo("Укажите личный HTTP-токен.", password);
            return null;
        }

        @Override protected void doOKAction() {
            if (doValidate() != null) return;
            result = new Account(Mapping.server(server.getText()), login.getText().strip(), write.isSelected());
            if (previous != null) result.id = previous.id;
            secret = password.getPassword();
            super.doOKAction();
        }

        @Override protected void dispose() {
            password.setText("");
            super.dispose();
        }
    }

    private void deleteAccount() {
        Account a = selected();
        if (Messages.showYesNoDialog(project, "После применения аккаунт и токен будут удалены из IDE для всех проектов.",
                "Удалить аккаунт " + a.login + "?", "Удалить", "Отмена", Messages.getWarningIcon()) != Messages.YES) return;
        draft.remove(a);
        draft.bindings.removeIf(b -> b.scope.equals(scope) && b.account.equals(a.id) && b.root.isEmpty()
                && b.projectKey.isBlank() && b.slug.isBlank());
        wipe(tokens.remove(a.id));
        dirty = true;
        showRemote();
    }

    private void testConnection() {
        if (!TrustedProjects.isTrusted(project)) return;
        testResult.setForeground(UIUtil.getErrorForeground());
        Connection c = Mapping.resolve(draft, scope, remote());
        if (c == null) {
            testResult.setText("Проверьте аккаунт, ключ проекта и имя репозитория.");
            return;
        }
        Account account = draft.account(c.server(), c.login());
        if (account == null || account != selected() || Settings.get().getState() != baseline) {
            testResult.setText("Настройки изменились. Сбросьте форму и выберите аккаунт заново.");
            return;
        }
        char[] pending = tokens.get(account.id);
        try {
            String result = ProgressManager.getInstance().runProcessWithProgressSynchronously(
                (ThrowableComputable<String, IOException>) () -> {
                    String token = pending == null ? Settings.storedToken(account) : new String(pending);
                    try (Bitbucket api = new Bitbucket(c, token)) { return api.testConnection(); }
                }, "Проверка подключения к Bitbucket", true, project);
            testResult.setForeground(JBColor.foreground());
            testResult.setText(result);
        } catch (ProcessCanceledException ignored) {
            testResult.setForeground(UIUtil.getContextHelpForeground());
            testResult.setText("Проверка отменена.");
        } catch (IOException e) {
            testResult.setText(e.getMessage());
        } catch (RuntimeException e) {
            testResult.setText("Не удалось проверить подключение. Проверьте доступ к Password Safe.");
        }
    }

    @Override public void apply() throws ConfigurationException {
        if (!isModified()) return;
        if (!TrustedProjects.isTrusted(project)) throw new ConfigurationException("Откройте доверенный проект.");
        if (Settings.get().getState() != baseline)
            throw new ConfigurationException("Настройки изменились в другом окне. Обновите их и повторите.");
        for (Binding b : draft.bindings) {
            if (!b.scope.equals(scope) || b.disabled || !changed.contains(bindingId(b.root, b.remote))) continue;
            if (b.account.isEmpty() || !Mapping.validPart(b.projectKey) || !Mapping.validPart(b.slug))
                throw new ConfigurationException("Укажите аккаунт, ключ проекта и имя репозитория для " +
                    (b.root.isEmpty() ? "ручной привязки." : b.root + " / " + b.remote));
        }
        for (Account account : draft.accounts) {
            String value = draft.agentScopes.get(scope + "/" + account.id);
            if (value == null || value.equals(AgentScope.ALL)) continue;
            try {
                if (!value.startsWith(AgentScope.KEYS)) throw new IllegalArgumentException();
                AgentScope.parseKeys(value.substring(AgentScope.KEYS.length()));
            } catch (IllegalArgumentException ex) {
                throw new ConfigurationException("Укажите ключи проектов MCP через запятую для " + account + ".");
            }
        }
        List<Account> removed = baseline.accounts.stream().filter(a -> draft.account(a.id) == null).toList();
        if (!tokens.isEmpty() || !removed.isEmpty()) {
            try {
                ProgressManager.getInstance().runProcessWithProgressSynchronously(() -> {
                    PasswordSafe safe = PasswordSafe.getInstance();
                    tokens.forEach((id, value) -> safe.setPassword(Settings.attributes(draft.account(id)), new String(value)));
                    for (Account old : removed) safe.setPassword(Settings.attributes(old), null);
                }, "Сохранение в Password Safe", false, project);
            } catch (ProcessCanceledException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new ConfigurationException("Не удалось сохранить данные в Password Safe.");
            }
        }
        Settings.get().loadState(draft);
        baseline = draft;
        draft = baseline.copy();
        discardTokens();
        changed.clear();
        // Changing MCP access alone must not close review tabs or refetch Bitbucket data.
        if (!dirty) return;
        dirty = false;
        for (Project p : ProjectManager.getInstance().getOpenProjects())
            if (!p.isDisposed()) ReviewPanel.settingsChanged(p);
    }

    private static void wipe(char[] value) {
        if (value != null) Arrays.fill(value, '\0');
    }

    private void discardTokens() {
        tokens.values().forEach(ReviewConfigurable::wipe);
        tokens.clear();
    }

    @Override public void disposeUIResources() {
        discardTokens();
        agents.clear();
        agentScope = null;
        agentKeys = null;
        remotes = null;
        draft = baseline = null;
        dirty = false;
    }
}
