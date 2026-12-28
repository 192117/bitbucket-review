package dev.bbreview;

import com.intellij.util.xmlb.XmlSerializer;
import java.util.List;
import dev.bbreview.Settings.Account;
import dev.bbreview.Settings.Binding;
import dev.bbreview.Settings.Data;
import static dev.bbreview.Mapping.*;

/** Fully local. No project, keychain, network or actual remotes. */
public final class MappingTest {
    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    public static void main(String[] args) {
        var d = new Data();
        Account a = new Account(server("https://SITE.example:443/bitbucket/"), "reviewer", false);
        d.accounts.add(a);
        check(a.server.equals("https://site.example/bitbucket"), "Context root and canonical host");
        for (String invalid : List.of("http://site.example", "https://login:pw@site.example", "https://site.example:99999",
                "https://site.example?next=x", "https://site.example:/", "https://site.example#other", "https://site.example/%2e%2e",
                "https://site.example/api/../other", "https://site.example//other", "https://site.example\\@other.example", "no-url")) {
            try { server(invalid); throw new AssertionError("Invalid address accepted"); }
            catch (IllegalArgumentException expected) { }
        }

        String scope = "local-project";
        d.enable(scope, a);
        Account modified = new Account("https://other.example", a.login, false);
        modified.id = a.id;
        check(!Settings.attributes(a).getServiceName().equals(Settings.attributes(modified).getServiceName()),
            "Changing an endpoint does not expose a stored secret");
        modified.server = a.server;
        modified.login = "another-user";
        check(!Settings.attributes(a).getServiceName().equals(Settings.attributes(modified).getServiceName()),
            "Changing a login does not expose a stored secret");
        Remote ssh = remote("/a", "origin", List.of("ssh://git@gateway.example:7999/PRJ/billing.git"),
                List.of("https://alice:private@unrelated.example/scm/OTHER/fork.git"));
        check(ssh.fetch().clean().equals("ssh://gateway.example:7999/PRJ/billing"), "SSH username and port");
        check(!ssh.push().contains("private") && !ssh.push().contains("alice"), "Remove HTTPS credentials");
        check(resolve(d, scope, ssh) == null, "Unknown SSH gateway must not trigger automatic access");
        d.aliases.put(aliasKey(scope, ssh), a.server);
        check(resolve(d, "different-project", ssh) == null, "Alias belongs to one project");
        Connection c = resolve(d, scope, ssh);
        check(!c.insecure() && c.project().equals("PRJ") && c.repo().equals("billing"), "Default TLS and fetch priority");
        Remote scp = remote("/b", "upstream", List.of("git@gateway.example:PRJ/billing.git"), List.of());
        check(scp.fetch() != null && scp.fetch().host().equals("gateway.example"), "SCP remote");
        for (String local : List.of("C:/team/demo.git", "D:\\team\\demo.git", "e:team/demo.git", "//server/share/demo.git"))
            check(parse(local) == null, "Local or UNC path mistaken for an SSH host");
        check(remote("C:\\work folder\\demo", "origin", List.of(), List.of()).title().equals("demo  ·  origin"),
            "Windows checkout title");
        Remote web = remote("/c", "origin", List.of("https://site.example/bitbucket/scm/PRJ/billing.git"), List.of());
        check(connections(d, scope, List.of(ssh, scp, web)).size() == 1, "Duplicate remotes");
        check(resolve(d, scope, web) != null, "Web context /scm/");
        check(resolve(d, "different-project", web) == null, "Known server needs project opt-in");
        check(resolve(d, scope, remote("/c", "origin", List.of("https://site.example@untrusted.example/bitbucket/scm/PRJ/billing.git"),
            List.of())) == null, "Userinfo cannot spoof a server");
        check(resolve(d, scope, remote("/c", "origin", List.of("https://site.example.evil/bitbucket/scm/PRJ/billing.git"),
            List.of())) == null, "DNS suffix cannot spoof a server");
        check(remote("/c", "origin", List.of("https://alice:pwd@SITE.example:443/bitbucket/scm/PRJ/billing?token=hidden"),
            List.of()).fingerprint().equals(web.fingerprint()), "Fingerprint uses normalized URLs only");
        check(resolve(d, scope, remote("/c", "origin", List.of("https://site.example/other/scm/PRJ/billing.git"), List.of())) == null,
            "Context path matters");
        check(resolve(d, scope, remote("/c", "origin", List.of("ssh://git@site.example:7999/other/PRJ/billing.git"), List.of())) == null,
            "An SSH path for another installation needs confirmation");
        check(resolve(d, scope, remote("/c", "origin", List.of("ssh://git@site.example:7999/bitbucket/PRJ/billing.git"), List.of())) != null,
            "An SSH path may include the installation context");
        check(resolve(d, scope, remote("/a", "origin", List.of("git@gateway.example:PRJ/billing.git",
            "git@gateway.example:PRJ/other.git"), List.of())) == null, "Ambiguous fetch URLs");

        Account other = new Account(a.server, "writer", true);
        d.accounts.add(other);
        check(resolve(d, scope, ssh).login().equals(a.login), "Accounts stay inactive until selected in a project");
        d.enable(scope, other);
        check(resolve(d, scope, ssh) == null, "Ambiguous accounts");
        Binding binding = new Binding();
        binding.scope = scope;
        binding.root = ssh.root();
        binding.remote = ssh.name();
        binding.account = a.id;
        binding.fingerprint = ssh.fingerprint();
        binding.projectKey = "UPSTREAM";
        binding.slug = "service";
        d.bindings.add(binding);
        check(resolve(d, scope, ssh).project().equals("UPSTREAM"), "Manual mapping takes priority");
        check(resolve(d, "different-project", ssh) == null, "Manual mapping never applies to another project");
        Remote changed = remote("/a", "origin", List.of("git@gateway.example:OTHER/service.git"), List.of());
        check(resolve(d, scope, changed) == null, "Suspended after URL change");
        binding.disabled = true;
        check(resolve(d, scope, ssh) == null, "Disabled");
        binding.disabled = false;
        Data pending = d.copy();
        pending.insecureServers.add(a.server);
        check(resolve(pending, scope, ssh).insecure() && !resolve(d, scope, ssh).insecure(), "Unapplied settings are isolated");
        var saved = XmlSerializer.serialize(pending);
        var restored = XmlSerializer.deserialize(saved, Data.class);
        check(restored.aliases.equals(pending.aliases) && restored.account(other.id).write
                && resolve(pending, scope, ssh).equals(resolve(restored, scope, ssh)), "Settings survive XML round trip");
        Account different = new Account("https://other.example", a.login, false);
        pending.accounts.add(different);
        pending.enable(scope, different);
        Remote second = remote("/c", "origin", List.of("git@other.example:PRJ/billing.git"), List.of());
        check(!resolve(pending, scope, second).insecure(), "Exception isolated per endpoint");
        pending.remove(a);
        check(!pending.enabled(scope, a) && resolve(pending, scope, ssh) == null, "Removed account cannot fall back to another one");
        pending.remove(other);
        check(pending.insecureServers.isEmpty() && pending.aliases.isEmpty(), "Deleted server cleared");

        Binding manual = new Binding();
        manual.scope = scope;
        manual.remote = "id";
        manual.account = different.id;
        manual.projectKey = "PRJ";
        manual.slug = "billing";
        pending.bindings.add(manual);
        Connection detached = connections(pending, scope, List.of()).getFirst();
        check(detached.root().isEmpty() && detached.remote().isEmpty(), "Manual repository without working tree");
        check(connections(pending, "different-project", List.of()).isEmpty(), "Detached repositories are scoped");
        System.out.println("MappingTest OK");
    }
}
