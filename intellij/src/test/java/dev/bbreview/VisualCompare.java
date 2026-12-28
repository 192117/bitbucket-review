package dev.bbreview;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/** Compare captures made on the same OS, IDE build, font set and scale. Never update baselines. */
public final class VisualCompare {
    // Ignore minor antialiasing and transient cursor/spinner differences.
    private static final int CHANNEL_TOLERANCE = 8;
    private static final double MAX_CHANGED_FRACTION = 0.001;

    public static void main(String[] args) throws IOException {
        if (args.length != 4) {
            throw new IllegalArgumentException("Expected gallery|matrix|profile <baseline> <actual> <output>");
        }
        Path baseline = Path.of(args[1]).toRealPath();
        Path actual = Path.of(args[2]).toRealPath();
        Path output = Files.createDirectories(Path.of(args[3])).toRealPath();
        if (Files.isSameFile(baseline, actual) || output.startsWith(baseline) || output.startsWith(actual)) {
            throw new IllegalArgumentException("Use separate baseline, capture and output directories");
        }
        Path report = Files.createTempDirectory(output, "comparison-");
        var files = new java.util.TreeMap<Path, Path>();
        switch (args[0]) {
            case "gallery" -> {
                Path profile = Path.of("dark-normal-100");
                files.put(Path.of("detail.png"), profile.resolve("detail-360.png"));
                files.put(Path.of("list.png"), profile.resolve("list-360.png"));
                files.put(Path.of("timeline.png"), profile.resolve("timeline-480.png"));
                files.put(Path.of("diff.png"), profile.resolve("diff-unified.png"));
            }
            case "profile" -> pngs(baseline, actual).forEach(name -> files.put(name, name));
            case "matrix" -> {
                for (String theme : List.of("dark", "light"))
                    for (String density : List.of("normal", "compact"))
                        for (int scale : List.of(100, 125, 150)) {
                            Path profile = Path.of(theme + "-" + density + "-" + scale);
                            for (Path name : pngs(baseline.resolve(profile), actual.resolve(profile))) {
                                files.put(profile.resolve(name), profile.resolve(name));
                            }
                        }
            }
            default -> throw new IllegalArgumentException("Unknown comparison mode: " + args[0]);
        }

        int failures = 0;
        var log = new StringBuilder();
        for (var pair : files.entrySet()) {
            Path name = pair.getValue();
            try {
                var before = read(baseline.resolve(pair.getKey()));
                var after = read(actual.resolve(name));
                int width = before.getWidth(), height = before.getHeight();
                if (width != after.getWidth() || height != after.getHeight()) {
                    throw new IOException("expected " + width + "x" + height + ", got "
                            + after.getWidth() + "x" + after.getHeight());
                }
                int changed = highlight(before, after);
                double fraction = (double) changed / width / height;
                if (fraction > MAX_CHANGED_FRACTION) {
                    Path diff = report.resolve(name);
                    Files.createDirectories(diff.getParent());
                    ImageIO.write(after, "png", diff.toFile());
                    failures++;
                    log.append("FAIL ");
                }
                log.append(String.format(Locale.ROOT, "%s: %d pixels (%.4f%%)%n", name, changed, fraction * 100));
            } catch (IOException e) {
                failures++;
                log.append("FAIL ").append(name).append(": ").append(e.getMessage()).append('\n');
            }
        }
        Files.writeString(report.resolve("report.txt"), log);
        System.out.println("Visual comparison of " + files.size() + " PNGs, failures: " + failures + " | " + report);
        if (failures != 0) {
            log.toString().lines().filter(line -> line.startsWith("FAIL ")).forEach(System.err::println);
            throw new AssertionError("Screenshot regression");
        }
    }

    private static Set<Path> pngs(Path baseline, Path actual) throws IOException {
        var names = new TreeSet<Path>();
        for (Path directory : List.of(baseline, actual)) {
            try (var files = Files.newDirectoryStream(directory, "*.png")) {
                for (Path file : files) names.add(file.getFileName());
            }
        }
        if (names.isEmpty()) throw new IOException("No screenshots for " + baseline.getFileName());
        return names;
    }

    private static BufferedImage read(Path file) throws IOException {
        if (!Files.isRegularFile(file)) throw new IOException("Missing " + file);
        BufferedImage image = ImageIO.read(file.toFile());
        if (image == null) throw new IOException("Unreadable image " + file);
        return image;
    }

    private static int highlight(BufferedImage before, BufferedImage after) {
        int count = 0;
        for (int y = 0; y < after.getHeight(); y++) {
            for (int x = 0; x < after.getWidth(); x++) {
                int a = before.getRGB(x, y), b = after.getRGB(x, y);
                for (int shift = 0; shift < 32; shift += 8) {
                    if (Math.abs(((a >>> shift) & 255) - ((b >>> shift) & 255)) > CHANNEL_TOLERANCE) {
                        after.setRGB(x, y, 0xffff00ff);
                        count++;
                        break;
                    }
                }
            }
        }
        return count;
    }
}
