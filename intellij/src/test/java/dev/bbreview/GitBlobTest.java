package dev.bbreview;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.DeflaterOutputStream;
import java.util.HexFormat;
import java.security.MessageDigest;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class GitBlobTest {
    // Temporary Git object database, no working copy, credentials, branches or remote.
    private static String object(Path repository, String content) throws Exception {
        byte[] raw = ("blob " + content.getBytes(UTF_8).length + "\0" + content).getBytes(UTF_8);
        String id = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(raw));
        Path dir = Files.createDirectories(repository.resolve("objects/" + id.substring(0,2)));
        try (var stream = new DeflaterOutputStream(Files.newOutputStream(dir.resolve(id.substring(2))))) {
            stream.write(raw);
        }
        return id;
    }

    public static void main(String[] args) throws Exception {
        Path repo = Files.createTempDirectory("blob with spaces ");
        Files.createDirectory(repo.resolve("refs"));
        Files.writeString(repo.resolve("HEAD"), "0".repeat(40) + "\n");
        String root = repo.toString().replace('\\','/'); // IntelliJ VFS paths also use '/' on Windows.
        String id = object(repo,"тест\r\nок");
        assert "тест\nок".equals(GitBlob.read("git",root,id,128));
        assert GitBlob.read("git",root,id,3) == null;
        assert GitBlob.read("git",root,object(repo,"binary\0"),128) == null;
        assert GitBlob.read("git",root,object(repo,"version https://git-lfs.github.com/spec/v1\n"),128) == null;
        assert GitBlob.read("git",root,"--help",128) == null;
        assert GitBlob.read("git",root,"f".repeat(40),128) == null;
        assert GitBlob.read("git","",id,128) == null;
        System.out.println("GitBlobTest OK");
    }
}
