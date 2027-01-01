package dev.bbreview;

import com.intellij.credentialStore.CredentialAttributes;
import com.intellij.credentialStore.CredentialAttributesKt;
import com.intellij.ide.impl.TrustedProjects;
import com.intellij.ide.passwordSafe.PasswordSafe;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.RoamingType;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.project.Project;
import git4idea.repo.GitRepositoryManager;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// Keep even the non-secret settings out of version control and Settings Sync.
@Service(Service.Level.APP)
@State(name = "BbReviewSettings", storages = @Storage(value = "bbReview.xml", roamingType = RoamingType.DISABLED))
public final class Settings implements PersistentStateComponent<Settings.Data> {
    public static final class Account {
        public String id = "";
        public String server = "";
        public String login = "";
        public boolean write;

        public Account() {}
        Account(String server, String login, boolean write) {
            this.id = UUID.randomUUID().toString();
            this.server = server;
            this.login = login;
            this.write = write;
        }

        @Override public String toString() { return login + "  ·  " + server; }
    }

    public static final class Binding {
        public String scope = "";
        public String root = "";
        public String remote = "";
        public String fingerprint = "";
        public String account = "";
        public String projectKey = "";
        public String slug = "";
        public boolean disabled;
    }

    public static final class Data {
        public List<Account> accounts = new ArrayList<>();
        public List<String> projectAccounts = new ArrayList<>();
        public List<Binding> bindings = new ArrayList<>();
        public List<String> insecureServers = new ArrayList<>();
        public List<String> agentPermissions = new ArrayList<>();
        // Keyed by IDE project and account ID. Absent entries keep repository-only access.
        public Map<String, String> agentScopes = new LinkedHashMap<>();
        public Map<String, String> aliases = new LinkedHashMap<>();

        // The editor replaces complete Account/Binding entries, never mutates shared ones.
        Data copy() {
            Data d = new Data();
            d.accounts.addAll(accounts);
            d.projectAccounts.addAll(projectAccounts);
            d.bindings.addAll(bindings);
            d.insecureServers.addAll(insecureServers);
            d.agentPermissions.addAll(agentPermissions);
            d.agentScopes.putAll(agentScopes);
            d.aliases.putAll(aliases);
            return d;
        }

        Account account(String id) {
            return accounts.stream().filter(a -> a.id.equals(id)).findFirst().orElse(null);
        }

        Account account(String server, String login) {
            return accounts.stream().filter(a -> a.server.equals(server) && a.login.equals(login)).findFirst().orElse(null);
        }

        void enable(String scope, Account a) {
            if (!enabled(scope, a)) projectAccounts.add(scope + "/" + a.id);
        }

        boolean enabled(String scope, Account a) {
            return projectAccounts.contains(scope + "/" + a.id);
        }

        void remove(Account a) {
            accounts.remove(a);
            projectAccounts.removeIf(key -> key.endsWith("/" + a.id));
            agentScopes.keySet().removeIf(key -> key.endsWith("/" + a.id));
            // Explicit bindings retain the old opaque ID and remain suspended after deletion.
            if (accounts.stream().noneMatch(other -> other.server.equals(a.server))) {
                insecureServers.remove(a.server);
                aliases.values().removeIf(a.server::equals);
            }
        }
    }

    private volatile Data state = new Data();
    @Override public Data getState() { return state; }
    @Override public void loadState(Data data) { state = data; }

    static Settings get() { return ApplicationManager.getApplication().getService(Settings.class); }

    static String scope(Project project) {
        return project.getLocationHash() + "/" + project.getBasePath();
    }

    static List<Mapping.Remote> remotes(Project project) {
        if (project.isDefault() || project.isDisposed() || !TrustedProjects.isTrusted(project)) return List.of();
        List<Mapping.Remote> result = new ArrayList<>();
        for (var repo : GitRepositoryManager.getInstance(project).getRepositories()) {
            for (var remote : repo.getRemotes()) {
                result.add(Mapping.remote(repo.getRoot().getPath(), remote.getName(), remote.getUrls(), remote.getPushUrls()));
            }
        }
        return result;
    }

    static List<Connection> connections(Project project) {
        if (project.isDefault() || project.isDisposed() || !TrustedProjects.isTrusted(project)) return List.of();
        return Mapping.connections(get().state, scope(project), remotes(project));
    }

    static boolean writeEnabled(Connection c) {
        Data d = get().state;
        Account account = d.account(c.server(), c.login());
        return account != null && account.write && c.insecure() == d.insecureServers.contains(c.server());
    }

    static CredentialAttributes attributes(Account account) {
        String identity = account.id + " " + account.login + " " + account.server;
        return new CredentialAttributes(CredentialAttributesKt.generateServiceName("Bitbucket Review", identity), account.login);
    }

    static String token(Connection c) throws IOException {
        Data d = get().state;
        Account account = d.account(c.server(), c.login());
        if (account == null || c.insecure() != d.insecureServers.contains(c.server()))
            throw new IOException("Настройки изменились. Обновите список PR.");
        return storedToken(account);
    }

    static String storedToken(Account account) throws IOException {
        String token = PasswordSafe.getInstance().getPassword(attributes(account));
        if (token == null || token.isBlank()) throw new IOException("Укажите личный HTTP-токен в настройках Bitbucket.");
        return token;
    }
}
