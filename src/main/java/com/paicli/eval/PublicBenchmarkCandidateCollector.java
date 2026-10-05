package com.paicli.eval;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.FileVisitResult;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/** Builds a candidate patch by comparing files without consulting the candidate repository metadata. */
final class PublicBenchmarkCandidateCollector {
    static final String BASE_COMMIT = "4dfae77af3d543bea2782f85a154cc070290f086";
    private PublicBenchmarkCandidateCollector() {}

    static Collected collect(Path baseline, Path workspaceMount) throws Exception {
        return collect(baseline, workspaceMount, Limits.defaults(), System::nanoTime);
    }

    static Collected collect(Path baseline, Path workspaceMount, Limits limits,
                             java.util.function.LongSupplier clock) throws Exception {
        return collect(baseline, workspaceMount, limits, clock, PublicBenchmarkTaskSpec.pilot());
    }

    static Collected collect(Path baseline, Path workspaceMount, Limits limits,
                             java.util.function.LongSupplier clock, PublicBenchmarkTaskSpec spec) throws Exception {
        Budget budget = new Budget(limits, clock);
        Path candidate = workspaceMount.resolve("trial/workspace");
        requireDirectory(baseline, "trusted image baseline");
        requireDirectory(candidate, "Agent repository");

        Map<String, Path> baselineFiles = regularFiles(baseline, budget);
        Map<String, Path> candidateFiles = regularFiles(candidate, budget);
        TreeSet<String> allPaths = new TreeSet<>(baselineFiles.keySet());
        allPaths.addAll(candidateFiles.keySet());

        List<String> changedPaths = new ArrayList<>();
        ByteArrayOutputStream patch = new ByteArrayOutputStream();
        for (String path : allPaths) {
            budget.checkTime();
            Path beforePath = baselineFiles.get(path);
            Path afterPath = candidateFiles.get(path);
            if (beforePath == null || afterPath == null) {
                throw new IllegalArgumentException("candidate may not add or delete files: " + path);
            }
            boolean equal = Files.size(beforePath) == Files.size(afterPath)
                    && Files.mismatch(beforePath, afterPath) == -1;
            budget.checkTime();
            if (equal) continue;
            PublicBenchmarkRunner.validateCandidatePath(path, spec);
            rejectOversizedChangedFile(beforePath, path);
            rejectOversizedChangedFile(afterPath, path);
            byte[] before = readChangedFile(beforePath);
            byte[] after = readChangedFile(afterPath);
            changedPaths.add(path);
            writeFullFileDiff(patch, path, before, after);
            if (patch.size() > PublicBenchmarkRunner.MAX_CANDIDATE_PATCH_BYTES) {
                throw new IllegalArgumentException("candidate patch exceeds size limit");
            }
        }
        if (changedPaths.isEmpty()) throw new IllegalArgumentException("Agent produced no source changes");
        String hash = treeHash(baselineFiles, budget);
        budget.checkTime();
        return new Collected(List.copyOf(changedPaths), patch.toByteArray(), hash, budget.usage());
    }

    static List<String> baselineExportCommand(Path target, String image, String containerName) {
        return baselineExportCommand(target, image, containerName, PublicBenchmarkTaskSpec.pilot());
    }

    static List<String> baselineExportCommand(Path target, String image, String containerName, PublicBenchmarkTaskSpec spec) {
        String mount = "type=bind,src=" + target.toAbsolutePath().normalize() + ",dst=/baseline";
        String script = "set -euo pipefail; test -d /testbed; "
                + "test $(git -c safe.directory=/testbed -c core.hooksPath=/dev/null "
                + "-c core.fsmonitor=false -c diff.external= -C /testbed rev-parse HEAD) = '"
                + spec.identity().commit() + "'; "
                + "find /testbed -mindepth 1 -maxdepth 1 ! -name .git -printf '%P\\0' "
                + "| tar -C /testbed -cf - --null -T - "
                + "| tar -C /baseline --touch --no-same-owner --no-same-permissions "
                + "--no-overwrite-dir -xf -";
        return List.of("docker", "run", "--pull=never", "--name", containerName, "--network", "none",
                "--user", "65532:65532", "--cap-drop", "ALL",
                "--security-opt", "no-new-privileges:true", "--read-only",
                "--cpus", "1.0", "--memory", "536870912", "--pids-limit", "64",
                "--mount", mount, "--entrypoint", "bash", image,
                "--noprofile", "--norc", "-c", script);
    }

    private static Map<String, Path> regularFiles(Path root, Budget budget) throws Exception {
        Map<String, Path> files = new TreeMap<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path path, BasicFileAttributes attributes) {
                budget.entry();
                Path relative = root.relativize(path);
                if (relative.getNameCount() > 0 && ".git".equalsIgnoreCase(relative.getName(0).toString())) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path path, BasicFileAttributes attributes) {
                budget.entry();
                Path relative = root.relativize(path);
                if (Files.isSymbolicLink(path) || attributes.isSymbolicLink()) {
                    throw new IllegalArgumentException("candidate tree contains a symbolic link: "
                            + portable(relative));
                }
                if (!attributes.isRegularFile()) {
                    throw new IllegalArgumentException("candidate tree contains a non-regular file: " + portable(relative));
                }
                budget.file(attributes.size());
                String value = portable(relative);
                // Unchanged upstream files may contain spaces (JavaParser issue2489 resource);
                // changed paths still pass the strict validateCandidatePath allow-list.
                if (value.isBlank() || value.contains("\n") || value.contains("\r") || value.contains("\t")) {
                    throw new IllegalArgumentException("candidate tree contains an unsupported path: " + value);
                }
                files.put(value, path);
                return FileVisitResult.CONTINUE;
            }
        });
        budget.checkTime();
        return files;
    }

    private static void rejectOversizedChangedFile(Path file, String relativePath) throws Exception {
        if (Files.size(file) > PublicBenchmarkRunner.MAX_CANDIDATE_PATCH_BYTES) {
            throw new IllegalArgumentException("changed file exceeds candidate size limit: " + relativePath);
        }
    }

    private static void writeFullFileDiff(ByteArrayOutputStream output, String path,
                                          byte[] before, byte[] after) {
        validateText(before, path);
        validateText(after, path);
        String oldText = new String(before, StandardCharsets.UTF_8);
        String newText = new String(after, StandardCharsets.UTF_8);
        write(output, "diff --git a/" + path + " b/" + path + "\n");
        write(output, "--- a/" + path + "\n");
        write(output, "+++ b/" + path + "\n");
        List<String> oldLines = lines(oldText);
        List<String> newLines = lines(newText);
        write(output, "@@ -" + range(oldLines.size()) + " +" + range(newLines.size()) + " @@\n");
        writeLines(output, oldLines, '-', oldText.endsWith("\n"));
        writeLines(output, newLines, '+', newText.endsWith("\n"));
    }

    private static void validateText(byte[] bytes, String path) {
        if (bytes.length > PublicBenchmarkRunner.MAX_CANDIDATE_PATCH_BYTES) {
            throw new IllegalArgumentException("changed file exceeds candidate size limit: " + path);
        }
        for (byte value : bytes) {
            if (value == 0) throw new IllegalArgumentException("candidate contains binary content: " + path);
        }
        String decoded = new String(bytes, StandardCharsets.UTF_8);
        if (!java.util.Arrays.equals(bytes, decoded.getBytes(StandardCharsets.UTF_8))) {
            throw new IllegalArgumentException("candidate is not valid UTF-8 text: " + path);
        }
    }

    private static List<String> lines(String text) {
        if (text.isEmpty()) return List.of();
        String[] values = text.split("\n", -1);
        int count = text.endsWith("\n") ? values.length - 1 : values.length;
        return List.of(values).subList(0, count);
    }

    private static String range(int lines) {
        return lines == 0 ? "0,0" : "1," + lines;
    }

    private static void writeLines(ByteArrayOutputStream output, List<String> lines,
                                   char prefix, boolean finalNewline) {
        for (int i = 0; i < lines.size(); i++) {
            write(output, prefix + lines.get(i) + "\n");
            if (i == lines.size() - 1 && !finalNewline) {
                write(output, "\\ No newline at end of file\n");
            }
        }
    }

    private static void write(ByteArrayOutputStream output, String value) {
        output.writeBytes(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String treeHash(Map<String, Path> files, Budget budget) throws Exception {
        var digest = java.security.MessageDigest.getInstance("SHA-256");
        long hashedBytes = 0;
        byte[] buffer = new byte[8192];
        for (Map.Entry<String, Path> entry : files.entrySet()) {
            budget.checkTime();
            digest.update(entry.getKey().getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            try (var input = Files.newInputStream(entry.getValue())) {
                int count;
                while ((count = input.read(buffer)) != -1) {
                    hashedBytes += count;
                    if (hashedBytes > budget.limits.maxBytes()) {
                        throw new IllegalArgumentException("collection byte budget exceeded during hash");
                    }
                    budget.checkTime();
                    digest.update(buffer, 0, count);
                }
            }
            digest.update((byte) 0);
        }
        return java.util.HexFormat.of().formatHex(digest.digest());
    }

    private static byte[] readChangedFile(Path path) throws Exception {
        try (var input = Files.newInputStream(path)) {
            byte[] bytes = input.readNBytes((int) PublicBenchmarkRunner.MAX_CANDIDATE_PATCH_BYTES + 1);
            if (bytes.length > PublicBenchmarkRunner.MAX_CANDIDATE_PATCH_BYTES) {
                throw new IllegalArgumentException("changed file exceeds candidate size limit");
            }
            return bytes;
        }
    }

    // Combined baseline + candidate metadata totals. Root and skipped .git directory count as
    // entries; skipped descendants do not. File bytes are logical sizes observed during traversal.
    record Limits(long maxEntries, long maxFiles, long maxBytes, long maxElapsedMillis) {
        Limits {
            if (maxEntries <= 0 || maxFiles <= 0 || maxBytes <= 0 || maxElapsedMillis <= 0
                    || maxElapsedMillis > Long.MAX_VALUE / 1_000_000) {
                throw new IllegalArgumentException("collection limits must be positive and finite");
            }
        }
        static Limits defaults() { return new Limits(50_000, 25_000, 512L * 1024 * 1024, 60_000); }
    }

    record Usage(long entries, long files, long bytes) {}

    private static final class Budget {
        private final Limits limits;
        private final java.util.function.LongSupplier clock;
        private final long started;
        private long entries;
        private long files;
        private long bytes;

        Budget(Limits limits, java.util.function.LongSupplier clock) {
            this.limits = java.util.Objects.requireNonNull(limits);
            this.clock = java.util.Objects.requireNonNull(clock);
            started = clock.getAsLong();
        }
        void checkTime() {
            // Cooperative: cannot interrupt a blocking filesystem/OS operation.
            if (clock.getAsLong() - started > limits.maxElapsedMillis() * 1_000_000) {
                throw new IllegalArgumentException("collection elapsed time budget exceeded");
            }
        }
        void entry() {
            checkTime();
            if (++entries > limits.maxEntries()) throw new IllegalArgumentException("collection entry budget exceeded");
        }
        void file(long size) {
            if (++files > limits.maxFiles()) throw new IllegalArgumentException("collection file budget exceeded");
            if (size < 0 || size > limits.maxBytes() - bytes) {
                throw new IllegalArgumentException("collection byte budget exceeded");
            }
            bytes += size;
        }
        Usage usage() { return new Usage(entries, files, bytes); }
    }

    private static void requireDirectory(Path path, String label) {
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) {
            throw new IllegalArgumentException(label + " must be a non-symlink directory");
        }
    }

    private static String portable(Path path) {
        return path.toString().replace('\\', '/');
    }

    record Collected(List<String> changedPaths, byte[] patch, String baselineTreeSha256, Usage usage) {
        Collected {
            changedPaths = List.copyOf(changedPaths);
            patch = patch.clone();
        }

        @Override public byte[] patch() { return patch.clone(); }
    }
}
