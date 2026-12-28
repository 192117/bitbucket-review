package dev.bbreview;

import java.net.URI;
import java.util.Locale;

import static java.nio.charset.StandardCharsets.UTF_8;

// Keep only the numeric id. URLs from Markdown are never used as request destinations.
record Attachment(String id, String name) {
    static boolean validId(String value) {
        return value != null && value.matches("[1-9][0-9]{0,18}") &&
            (value.length()<19 || value.compareTo("9223372036854775807")<=0);
    }

    static boolean validName(String name) {
        return name!=null && !name.isBlank() && name.equals(name.strip()) && !name.equals(".") && !name.equals("..")
            && name.getBytes(UTF_8).length<=255 && name.codePoints().noneMatch(c ->
                c=='/' || c=='\\' || c==':' || c=='"' || Character.isISOControl(c)
                    || Character.getType(c)==Character.FORMAT || Character.getType(c)==Character.SURROGATE);
    }

    static Attachment parse(Connection connection,long repoId,String src) {
        if (connection==null || src==null || src.isBlank() || src.length()>4096) return null;
        if (src.startsWith("attachment:")) {
            String[] ids=src.substring("attachment:".length()).split("/",-1);
            return ids.length==2 && repoId>0 && ids[0].equals(Long.toString(repoId)) && validId(ids[1])
                ? new Attachment(ids[1],"") : null;
        }
        try {
            URI server=URI.create(connection.server());
            URI link=URI.create(src);
            if (!"https".equalsIgnoreCase(server.getScheme()) || server.getHost()==null || link.isOpaque()
                || link.getRawUserInfo()!=null || link.getRawQuery()!=null || link.getRawFragment()!=null
                || src.startsWith("//") || !link.normalize().equals(link)) return null;
            if (link.isAbsolute() && (!"https".equalsIgnoreCase(link.getScheme())
                || !server.getHost().equalsIgnoreCase(link.getHost()) || port(server)!=port(link))) return null;
            String raw=link.getRawPath().toLowerCase(Locale.ROOT);
            if (raw.contains("%2f") || raw.contains("%5c") || raw.contains("%25")) return null;
            String path=link.getPath();
            if (path.startsWith("/")) {
                String prefix=server.getPath().replaceFirst("/+$","")+"/";
                if (!path.startsWith(prefix)) return null;
                path=path.substring(prefix.length());
            }
            path=path.replaceFirst("^rest/api/(?:1\\.0|latest)/","");
            String[] parts=path.split("/",-1);
            if (parts.length!=6 && parts.length!=7 || !parts[0].equals("projects") || !parts[2].equals("repos")
                || !parts[1].equalsIgnoreCase(connection.project()) || !parts[3].equalsIgnoreCase(connection.repo())
                || !parts[4].equals("attachments") || !validId(parts[5])) return null;
            if (parts.length==6) return new Attachment(parts[5],"");
            return validName(parts[6]) ? new Attachment(parts[5],parts[6]) : null;
        } catch (IllegalArgumentException ex) { return null; }
    }

    private static int port(URI uri) { return uri.getPort()<0 ? 443 : uri.getPort(); }
}
