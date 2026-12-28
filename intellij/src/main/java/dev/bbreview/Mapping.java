package dev.bbreview;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

import static dev.bbreview.Settings.*;

/** Git addresses can suggest a registered account. They never supply the API endpoint. */
final class Mapping {
    private static final Pattern SCP = Pattern.compile("^(?:[^/@:]+@)?([\\w.-]+):/*(.+)$");
    private static final Pattern PATH_PART = Pattern.compile("[\\p{L}\\p{N}~_.-]+");

    record Address(String host, String clean, String project, String slug) {}
    record Remote(String root, String name, String fingerprint, Address fetch, String push) {
        boolean manual() { return root.isEmpty(); }
        boolean matches(String scope, Binding b) {
            return b.scope.equals(scope) && b.root.equals(root) && b.remote.equals(name);
        }
        String title() {
            if (manual()) return "Без привязки к Git";
            return root.substring(Math.max(root.lastIndexOf('/'), root.lastIndexOf('\\')) + 1) + "  ·  " + name;
        }
    }

    static boolean validPart(String part) {
        return PATH_PART.matcher(part).matches() && !part.equals(".") && !part.equals("..");
    }

    static String server(String input) {
        URI uri = URI.create(input.strip());
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null ||
            uri.getPort() > 65535 || uri.getPort() == 0 || uri.getRawAuthority().endsWith(":") || uri.getRawUserInfo() != null ||
            uri.getRawQuery() != null || uri.getRawFragment() != null)
            throw new IllegalArgumentException();
        String path = uri.getRawPath().replaceFirst("/+$", "");
        if (!path.isEmpty()) for (String part : path.substring(1).split("/")) {
            if (!validPart(part)) throw new IllegalArgumentException();
        }
        return "https://" + authority(uri) + path;
    }

    private static String authority(URI uri) {
        int port = uri.getPort();
        boolean standard = port < 0 || port == 443 && "https".equalsIgnoreCase(uri.getScheme());
        return uri.getHost().toLowerCase(Locale.ROOT) + (standard ? "" : ":" + port);
    }

    static Address parse(String remote) {
        try {
            // A Windows drive prefix is ambiguous with SCP's host:path syntax.
            if (remote.length() >= 2 && remote.charAt(1) == ':' && Character.isLetter(remote.charAt(0))) return null;
            var scp = SCP.matcher(remote);
            if (!remote.contains("://") && scp.matches()) remote = "ssh://" + scp.group(1) + "/" + scp.group(2);
            URI uri = URI.create(remote);
            if (uri.getHost() == null || uri.getScheme() == null) return null;
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            if (!List.of("https", "ssh", "http", "git").contains(scheme)) return null;
            String path = uri.getRawPath().replaceFirst("/+$", "").replaceFirst("\\.git$", "");
            if (path.isEmpty()) return null;
            String[] parts = path.substring(1).split("/");
            for (String part : parts) if (!validPart(part)) return null;
            return new Address(uri.getHost().toLowerCase(Locale.ROOT), scheme + "://" + authority(uri) + path,
                parts.length < 2 ? "" : parts[parts.length - 2], parts[parts.length - 1]);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    static Remote remote(String root, String name, List<String> urls, Collection<String> pushes) {
        List<Address> fetch = urls.stream().map(Mapping::parse).distinct().toList();
        Address single = fetch.size() == 1 ? fetch.getFirst() : null;
        String push = pushes.stream().map(Mapping::parse).filter(a -> a != null && !a.equals(single))
            .map(Address::clean).distinct().collect(java.util.stream.Collectors.joining(", "));
        // Detect URL changes without serializing URLs, embedded credentials or query parameters.
        String signature = signature(urls) + "\n\n" + signature(pushes);
        String fingerprint = UUID.nameUUIDFromBytes(signature.getBytes(StandardCharsets.UTF_8)).toString();
        return new Remote(root, name, fingerprint, single, push);
    }

    private static String signature(Collection<String> urls) {
        return urls.stream().map(url -> {
            Address a = parse(url);
            return a == null ? url : a.clean;
        }).collect(java.util.stream.Collectors.joining("\n"));
    }

    static Remote manual(String id) { return new Remote("", id, "", null, ""); }

    static String aliasKey(String scope, Remote remote) { return scope + "/" + remote.fetch.host; }

    static Account autoAccount(Data d, String scope, Remote remote) {
        Address url = remote.fetch;
        if (url == null || url.project.isBlank()) return null;
        String alias = d.aliases.get(aliasKey(scope, remote));
        Account match = null;
        for (Account account : d.accounts) {
            if (!d.enabled(scope, account)) continue;
            if (alias != null ? !account.server.equals(alias) : !matchesServer(account.server, url)) continue;
            if (match != null) return null;
            match = account;
        }
        return match;
    }

    private static boolean matchesServer(String server, Address url) {
        String suffix = "/" + url.project + "/" + url.slug;
        if (url.clean.startsWith("ssh://")) {
            URI web = URI.create(server);
            if (!web.getHost().equalsIgnoreCase(url.host)) return false;
            String path = URI.create(url.clean).getRawPath();
            return path.equals(suffix) || path.equals("/scm" + suffix)
                    || path.equals(web.getRawPath() + suffix) || path.equals(web.getRawPath() + "/scm" + suffix);
        }
        return url.clean.equals(server + "/scm" + suffix) || url.clean.equals(server + suffix);
    }

    static Binding binding(Data d, String scope, Remote remote) {
        return d.bindings.stream().filter(b -> remote.matches(scope, b)).findFirst().orElse(null);
    }

    static Connection resolve(Data d, String scope, Remote remote) {
        Binding binding = binding(d, scope, remote);
        if (binding != null && (binding.disabled || !remote.fingerprint.equals(binding.fingerprint))) return null;
        Account account = binding == null ? autoAccount(d, scope, remote) : d.account(binding.account);
        if (account == null || !d.enabled(scope, account)) return null;
        String key = binding == null ? remote.fetch.project : binding.projectKey;
        String slug = binding == null ? remote.fetch.slug : binding.slug;
        if (!validPart(key) || !validPart(slug)) return null;
        return new Connection(account.server, key, slug, account.login, d.insecureServers.contains(account.server),
            remote.root, remote.manual() ? "" : remote.name);
    }

    static List<Connection> connections(Data d, String scope, List<Remote> git) {
        List<Remote> all = new ArrayList<>(git);
        for (Binding b : d.bindings) if (b.scope.equals(scope) && b.root.isEmpty()) all.add(manual(b.remote));
        var result = new LinkedHashMap<List<String>, Connection>();
        for (Remote remote : all) {
            Connection c = resolve(d, scope, remote);
            if (c != null) result.putIfAbsent(List.of(c.server(), c.login(), c.project(), c.repo()), c);
        }
        return List.copyOf(result.values());
    }
}
