package dev.bbreview;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** An optional local read by immutable object id. No paths or ref expressions from the PR reach Git. */
final class GitBlob {
    static String read(String git, String root, String id, int limit) throws InterruptedException {
        if (root == null || root.isBlank() || id == null || !id.matches("[0-9a-fA-F]{40}([0-9a-fA-F]{24})?")) return null;
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(git, "--no-replace-objects", "-C", root, "cat-file", "blob", id);
            pb.environment().put("GIT_NO_LAZY_FETCH", "1");
            pb.environment().put("GIT_ALLOW_PROTOCOL", "");
            pb.environment().put("GIT_TERMINAL_PROMPT", "0");
            pb.redirectError(ProcessBuilder.Redirect.DISCARD);
            process = pb.start();
            process.getOutputStream().close();
            Process proc = process;
            var watchdog = proc.onExit().orTimeout(4, TimeUnit.SECONDS).exceptionally(failure -> {
                if (failure instanceof TimeoutException) proc.destroyForcibly();
                return proc;
            });
            try (var in = proc.getInputStream()) {
                byte[] bytes = in.readNBytes(limit + 1);
                if (bytes.length > limit || proc.waitFor() != 0) return null;
                for (byte b : bytes) if (b == 0) return null;
                String value = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                if (value.startsWith("version https://git-lfs.github.com/spec/")) return null;
                return value.replace("\r\n", "\n").replace('\r','\n');
            } finally {
                watchdog.cancel(false);
            }
        } catch (IOException | SecurityException ex) {
            return null;
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
        }
    }
}
