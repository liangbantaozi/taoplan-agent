package com.paicli.review;

import com.paicli.policy.PathGuard;
import com.paicli.policy.PolicyException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 只读 Diff 收集器：安全调用 git 或读取项目内补丁文件，过滤敏感/噪音路径并按字节上限截断。
 */
public class ReviewDiffCollector {
    public static final int DEFAULT_MAX_DIFF_BYTES = 64 * 1024;
    private static final int MAX_UNTRACKED_FILE_BYTES = 64 * 1024;
    private static final long GIT_TIMEOUT_SECONDS = 30;
    private static final Set<String> IGNORED_DIRS = Set.of(
            ".git", "target", ".home", ".m2", "tmp", "backups"
    );

    private final Path projectRoot;
    private final int maxDiffBytes;

    public ReviewDiffCollector(Path projectRoot) {
        this(projectRoot, DEFAULT_MAX_DIFF_BYTES);
    }

    public ReviewDiffCollector(Path projectRoot, int maxDiffBytes) {
        this.projectRoot = Objects.requireNonNull(projectRoot, "projectRoot").toAbsolutePath().normalize();
        if (maxDiffBytes <= 0) {
            throw new IllegalArgumentException("maxDiffBytes must be positive");
        }
        this.maxDiffBytes = maxDiffBytes;
    }

    public ReviewDiffBundle collect(ReviewOptions options) throws IOException {
        Objects.requireNonNull(options, "options");
        return switch (options.mode()) {
            case WORKING_TREE -> collectWorkingTree();
            case STAGED -> collectStaged();
            case BASE_REF -> collectBaseRef(options.baseRef(), options.headRef());
            case PATCH_FILE -> collectPatchFile(options.patchPath());
        };
    }

    private ReviewDiffBundle collectWorkingTree() throws IOException {
        String stagedDiff = runGit(List.of("git", "diff", "--cached", "--no-color", "--unified=3", "--"));
        String unstagedDiff = runGit(List.of("git", "diff", "--no-color", "--unified=3", "--"));
        String untrackedOut = runGit(List.of("git", "ls-files", "--others", "--exclude-standard"));

        List<String> sections = new ArrayList<>();
        Set<String> changedFiles = new LinkedHashSet<>();
        Set<String> skippedPaths = new LinkedHashSet<>();

        collectFilteredDiff(stagedDiff, sections, changedFiles, skippedPaths);
        collectFilteredDiff(unstagedDiff, sections, changedFiles, skippedPaths);
        collectUntrackedFiles(untrackedOut, sections, changedFiles, skippedPaths);

        return buildBundle(
                ReviewOptions.Mode.WORKING_TREE,
                "本地工作区变更（staged + unstaged + 未跟踪文件）",
                sections,
                changedFiles,
                skippedPaths
        );
    }

    private ReviewDiffBundle collectStaged() throws IOException {
        String stagedDiff = runGit(List.of("git", "diff", "--cached", "--no-color", "--unified=3", "--"));
        List<String> sections = new ArrayList<>();
        Set<String> changedFiles = new LinkedHashSet<>();
        Set<String> skippedPaths = new LinkedHashSet<>();

        collectFilteredDiff(stagedDiff, sections, changedFiles, skippedPaths);

        return buildBundle(
                ReviewOptions.Mode.STAGED,
                "暂存区变更（git diff --cached）",
                sections,
                changedFiles,
                skippedPaths
        );
    }

    private ReviewDiffBundle collectBaseRef(String baseRef, String headRef) throws IOException {
        ReviewOptions.validateGitRef(baseRef, "base ref");
        ReviewOptions.validateGitRef(headRef, "head ref");
        String range = baseRef + "..." + headRef;
        String diff = runGit(List.of("git", "diff", "--no-color", "--unified=3", range, "--"));

        List<String> sections = new ArrayList<>();
        Set<String> changedFiles = new LinkedHashSet<>();
        Set<String> skippedPaths = new LinkedHashSet<>();

        collectFilteredDiff(diff, sections, changedFiles, skippedPaths);

        return buildBundle(
                ReviewOptions.Mode.BASE_REF,
                "分支对比变更（" + range + "）",
                sections,
                changedFiles,
                skippedPaths
        );
    }

    private ReviewDiffBundle collectPatchFile(String patchPath) throws IOException {
        String validated = ReviewOptions.validatePatchPath(patchPath, projectRoot);
        Path safePath;
        try {
            safePath = new PathGuard(projectRoot.toString()).resolveSafe(validated);
        } catch (PolicyException e) {
            throw new IllegalArgumentException("--patch 路径越界: " + e.getMessage(), e);
        }
        if (!Files.exists(safePath) || !Files.isRegularFile(safePath)) {
            throw new IOException("补丁文件不存在或不是普通文件: " + validated);
        }
        byte[] rawBytes = Files.readAllBytes(safePath);
        if (isBinary(rawBytes)) {
            throw new IOException("补丁文件疑似二进制内容，无法审查: " + validated);
        }
        String content = new String(rawBytes, StandardCharsets.UTF_8);

        List<String> sections = new ArrayList<>();
        Set<String> changedFiles = new LinkedHashSet<>();
        Set<String> skippedPaths = new LinkedHashSet<>();

        collectFilteredDiff(content, sections, changedFiles, skippedPaths);

        return buildBundle(
                ReviewOptions.Mode.PATCH_FILE,
                "补丁文件（" + validated + "）",
                sections,
                changedFiles,
                skippedPaths
        );
    }

    private void collectUntrackedFiles(String untrackedOut,
                                       List<String> sections,
                                       Set<String> changedFiles,
                                       Set<String> skippedPaths) throws IOException {
        if (untrackedOut == null || untrackedOut.isBlank()) {
            return;
        }
        PathGuard guard = new PathGuard(projectRoot.toString());
        String[] lines = untrackedOut.replace("\r\n", "\n").split("\n");
        for (String rawLine : lines) {
            String rel = rawLine.trim().replace('\\', '/');
            if (rel.isEmpty()) {
                continue;
            }
            if (isSensitiveOrIgnoredPath(rel)) {
                skippedPaths.add(rel);
                continue;
            }
            Path file;
            try {
                file = guard.resolveSafe(rel);
            } catch (PolicyException e) {
                skippedPaths.add(rel);
                continue;
            }
            if (!Files.isRegularFile(file)) {
                continue;
            }
            byte[] bytes = readBoundedBytes(file, MAX_UNTRACKED_FILE_BYTES + 1);
            if (isBinary(bytes)) {
                skippedPaths.add(rel);
                continue;
            }
            boolean fileTruncated = bytes.length > MAX_UNTRACKED_FILE_BYTES;
            String text = new String(bytes, 0, Math.min(bytes.length, MAX_UNTRACKED_FILE_BYTES), StandardCharsets.UTF_8);
            String[] fileLines = text.replace("\r\n", "\n").split("\n", -1);
            StringBuilder section = new StringBuilder();
            section.append("diff --git a/").append(rel).append(" b/").append(rel).append('\n');
            section.append("new file mode 100644\n");
            section.append("--- /dev/null\n");
            section.append("+++ b/").append(rel).append('\n');
            section.append("@@ -0,0 +1,").append(fileLines.length).append(" @@\n");
            for (String line : fileLines) {
                section.append('+').append(line).append('\n');
            }
            if (fileTruncated) {
                section.append("+... (未跟踪文件内容超过预览上限，已截断)\n");
            }
            sections.add(section.toString().trim());
            changedFiles.add(rel);
        }
    }

    private void collectFilteredDiff(String rawDiff,
                                     List<String> sections,
                                     Set<String> changedFiles,
                                     Set<String> skippedPaths) {
        if (rawDiff == null || rawDiff.isBlank()) {
            return;
        }
        String normalized = rawDiff.replace("\r\n", "\n");
        List<String> rawSections = splitDiffSections(normalized);
        for (String section : rawSections) {
            if (section.isBlank()) {
                continue;
            }
            String path = extractPathFromSection(section);
            if (path != null && isSensitiveOrIgnoredPath(path)) {
                skippedPaths.add(path);
                continue;
            }
            if (isBinaryDiffSection(section)) {
                if (path != null) {
                    skippedPaths.add(path);
                }
                continue;
            }
            sections.add(section.trim());
            if (path != null && !path.isBlank()) {
                changedFiles.add(path);
            }
        }
    }

    private ReviewDiffBundle buildBundle(ReviewOptions.Mode mode,
                                         String sourceDescription,
                                         List<String> sections,
                                         Set<String> changedFiles,
                                         Set<String> skippedPaths) {
        String combined = String.join("\n\n", sections);
        byte[] rawUtf8 = combined.getBytes(StandardCharsets.UTF_8);
        int totalRawBytes = rawUtf8.length;
        if (totalRawBytes <= maxDiffBytes) {
            return new ReviewDiffBundle(
                    mode,
                    sourceDescription,
                    new ArrayList<>(changedFiles),
                    combined,
                    false,
                    totalRawBytes,
                    new ArrayList<>(skippedPaths)
            );
        }

        String truncatedText = truncateByLines(combined, maxDiffBytes);
        return new ReviewDiffBundle(
                mode,
                sourceDescription,
                new ArrayList<>(changedFiles),
                truncatedText,
                true,
                totalRawBytes,
                new ArrayList<>(skippedPaths)
        );
    }

    private static String truncateByLines(String text, int maxBytes) {
        String[] lines = text.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        int usedBytes = 0;
        for (String line : lines) {
            byte[] lineBytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
            if (usedBytes + lineBytes.length > maxBytes) {
                if (sb.isEmpty()) {
                    // Single line exceeds budget: slice safely on char boundary.
                    int limit = Math.max(1, maxBytes);
                    int acc = 0;
                    for (int i = 0; i < line.length(); i++) {
                        int charBytes = String.valueOf(line.charAt(i)).getBytes(StandardCharsets.UTF_8).length;
                        if (acc + charBytes > limit) {
                            break;
                        }
                        sb.append(line.charAt(i));
                        acc += charBytes;
                    }
                }
                break;
            }
            sb.append(line).append('\n');
            usedBytes += lineBytes.length;
        }
        return sb.toString().trim();
    }

    private static List<String> splitDiffSections(String diff) {
        List<String> result = new ArrayList<>();
        String[] lines = diff.split("\n", -1);
        StringBuilder current = new StringBuilder();
        boolean sawGitHeader = false;
        for (String line : lines) {
            if (line.startsWith("diff --git ")) {
                if (sawGitHeader && !current.isEmpty()) {
                    result.add(current.toString());
                    current.setLength(0);
                }
                sawGitHeader = true;
            }
            current.append(line).append('\n');
        }
        if (!current.isEmpty()) {
            result.add(current.toString());
        }
        return result;
    }

    private static String extractPathFromSection(String section) {
        String[] lines = section.split("\n");
        String fallbackA = null;
        for (String line : lines) {
            if (line.startsWith("+++ b/")) {
                return cleanDiffPath(line.substring("+++ b/".length()));
            }
            if (line.startsWith("+++ ") && !line.startsWith("+++ /dev/null")) {
                return cleanDiffPath(line.substring("+++ ".length()));
            }
            if (line.startsWith("--- a/")) {
                fallbackA = cleanDiffPath(line.substring("--- a/".length()));
            }
            if (line.startsWith("diff --git ")) {
                String[] parts = line.split("\\s+");
                if (parts.length >= 4) {
                    String bPath = parts[3];
                    if (bPath.startsWith("b/")) {
                        fallbackA = cleanDiffPath(bPath.substring(2));
                    }
                }
            }
        }
        return fallbackA;
    }

    private static String cleanDiffPath(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        int tab = trimmed.indexOf('\t');
        if (tab >= 0) {
            trimmed = trimmed.substring(0, tab).trim();
        }
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length() >= 2) {
            trimmed = trimmed.substring(1, trimmed.length() - 1);
        }
        trimmed = trimmed.replace('\\', '/');
        if (trimmed.startsWith("a/") || trimmed.startsWith("b/")) {
            trimmed = trimmed.substring(2);
        }
        if (trimmed.startsWith("./")) {
            trimmed = trimmed.substring(2);
        }
        return trimmed;
    }

    private static boolean isBinaryDiffSection(String section) {
        return section.contains("GIT binary patch")
                || section.contains("Binary files ") && section.contains(" differ");
    }

    static boolean isSensitiveOrIgnoredPath(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return false;
        }
        String normalized = relativePath.trim().replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        if (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        String[] segments = normalized.split("/");
        for (String seg : segments) {
            if (seg.isEmpty()) {
                continue;
            }
            String lower = seg.toLowerCase(Locale.ROOT);
            if (IGNORED_DIRS.contains(lower)) {
                return true;
            }
        }
        String fileName = segments.length == 0 ? normalized : segments[segments.length - 1];
        String lowerName = fileName.toLowerCase(Locale.ROOT);
        return ".env".equals(lowerName) || lowerName.startsWith(".env.");
    }

    private static byte[] readBoundedBytes(Path file, int maxBytes) throws IOException {
        try (InputStream in = Files.newInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int remaining = maxBytes;
            int read;
            while (remaining > 0 && (read = in.read(buf, 0, Math.min(buf.length, remaining))) != -1) {
                out.write(buf, 0, read);
                remaining -= read;
            }
            return out.toByteArray();
        }
    }

    private static boolean isBinary(byte[] bytes) {
        int limit = Math.min(bytes.length, 8192);
        for (int i = 0; i < limit; i++) {
            if (bytes[i] == 0) {
                return true;
            }
        }
        return false;
    }

    private String runGit(List<String> command) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(projectRoot.toFile());
        Process process = pb.start();

        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        Thread errThread = new Thread(() -> {
            try (InputStream err = process.getErrorStream()) {
                err.transferTo(stderr);
            } catch (IOException ignored) {
            }
        }, "paicli-review-git-stderr");
        errThread.setDaemon(true);
        errThread.start();

        try (InputStream in = process.getInputStream()) {
            in.transferTo(stdout);
        }

        boolean finished;
        try {
            finished = process.waitFor(GIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            errThread.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new IOException("git 命令被中断", e);
        }

        if (!finished) {
            process.destroyForcibly();
            throw new IOException("git 命令超时（" + GIT_TIMEOUT_SECONDS + "s）");
        }
        int exit = process.exitValue();
        if (exit != 0) {
            String errMsg = stderr.toString(StandardCharsets.UTF_8).trim();
            throw new IOException("git 命令执行失败 (exit=" + exit + ")"
                    + (errMsg.isEmpty() ? "" : ": " + errMsg));
        }
        return stdout.toString(StandardCharsets.UTF_8);
    }
}
