package com.paicli.review;

import com.paicli.policy.PolicyException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/**
 * 只读 Diff 收集器。限制输入、保留的区块和 UTF-8 预览，并在公开区块前核对两侧路径。
 */
public class ReviewDiffCollector {
    public static final int DEFAULT_MAX_DIFF_BYTES = 64 * 1024;
    static final int MAX_INPUT_BYTES = 2 * 1024 * 1024;
    private static final int MAX_UNTRACKED_FILE_BYTES = 64 * 1024;
    private static final int MAX_HEADER_LINE_CHARS = 8192;
    private static final Duration GIT_TIMEOUT = Duration.ofSeconds(30);
    private static final String DIFF_HEADER = "diff --git ";
    private static final String NULL_PATH = "/dev/null";
    private static final Pattern MODE = Pattern.compile("[0-7]{6}");
    private static final Pattern EXTENDED_HEADER = Pattern.compile(
            "index [0-9a-fA-F]+\\.\\.[0-9a-fA-F]+(?: [0-7]{6})?|(?:old|new) mode [0-7]{6}"
                    + "|(?:similarity|dissimilarity) index [0-9]{1,3}%");
    private static final List<String> DIFF_COMMAND = List.of(
            "diff", "--no-color", "--no-ext-diff", "--no-textconv", "--no-relative", "--find-renames",
            "--src-prefix=a/", "--dst-prefix=b/", "--unified=3");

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
        Preview preview = new Preview(maxDiffBytes);
        String description;
        switch (options.mode()) {
            case WORKING_TREE -> {
                collectGitDiff(preview, "--cached");
                collectGitDiff(preview);
                collectUntrackedFiles(git(List.of("ls-files", "-z", "--others", "--exclude-standard")), preview);
                description = "本地工作区变更（staged + unstaged + 未跟踪文件）";
            }
            case STAGED -> {
                collectGitDiff(preview, "--cached");
                description = "暂存区变更（git diff --cached）";
            }
            case BASE_REF -> {
                ReviewOptions.validateGitRef(options.baseRef(), "base ref");
                ReviewOptions.validateGitRef(options.headRef(), "head ref");
                String range = options.baseRef() + "..." + options.headRef();
                collectGitDiff(preview, range);
                description = "分支对比变更（" + range + "）";
            }
            case PATCH_FILE -> {
                String validated = ReviewOptions.validatePatchPath(options.patchPath(), projectRoot);
                Path patch;
                try {
                    patch = ReviewPathPolicy.resolveAllowed(projectRoot, validated);
                } catch (PolicyException | InvalidPathException e) {
                    throw new IllegalArgumentException("--patch 路径不可审查");
                }
                if (!Files.isRegularFile(patch)) {
                    throw new IOException("补丁路径不是普通文件");
                }
                Captured input = readFilePrefix(patch, MAX_INPUT_BYTES);
                if (isBinary(input.bytes())) {
                    throw new IOException("补丁文件疑似二进制内容，无法审查");
                }
                collectFilteredDiff(input, preview);
                description = "补丁文件（" + validated + "）";
            }
            default -> throw new IllegalArgumentException("未知审查模式");
        }
        return preview.build(options.mode(), description);
    }

    private void collectGitDiff(Preview preview, String... args) throws IOException {
        List<String> command = new ArrayList<>(DIFF_COMMAND);
        command.addAll(List.of(args));
        command.add("--");
        collectFilteredDiff(git(command), preview);
    }

    private Captured git(List<String> args) throws IOException {
        List<String> command = new ArrayList<>(List.of("git", "--no-optional-locks", "-c", "core.quotePath=false"));
        command.addAll(args);
        return captureProcess(new ProcessBuilder(command).directory(projectRoot.toFile()), GIT_TIMEOUT, MAX_INPUT_BYTES);
    }

    static Captured captureProcess(ProcessBuilder builder, Duration timeout, int limit) throws IOException {
        Process process = builder.start();
        long deadline = System.nanoTime() + timeout.toNanos();
        InputStream stdout = process.getInputStream();
        InputStream stderr = process.getErrorStream();
        FutureTask<Captured> output = new FutureTask<>(() -> {
            try (stdout) {
                return capture(stdout, limit, true);
            }
        });
        FutureTask<Void> errors = new FutureTask<>(() -> {
            try (stderr) {
                stderr.transferTo(java.io.OutputStream.nullOutputStream());
            }
            return null;
        });
        startDaemon(output, "stdout");
        startDaemon(errors, "stderr");

        boolean finished = false;
        try {
            process.getOutputStream().close();
            if (!process.waitFor(remaining(deadline), TimeUnit.NANOSECONDS)) {
                throw new TimeoutException();
            }
            Captured captured = output.get(remaining(deadline), TimeUnit.NANOSECONDS);
            errors.get(remaining(deadline), TimeUnit.NANOSECONDS);
            finished = true;
            if (process.exitValue() != 0) {
                // Git diagnostics can include paths and raw patch text.
                throw new IOException("审查子进程失败 (exit=" + process.exitValue() + ")");
            }
            return captured;
        } catch (TimeoutException e) {
            throw new IOException("审查子进程超时（" + timeout.toMillis() + " ms）", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("审查子进程被中断", e);
        } catch (ExecutionException e) {
            throw new IOException("审查子进程输出读取失败", e);
        } finally {
            if (!finished) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                // Closing a pipe can wait for its reader's lock. Keep that wait off the review thread.
                startDaemon(() -> closePipe(stdout), "close-stdout");
                startDaemon(() -> closePipe(stderr), "close-stderr");
            }
        }
    }

    private static long remaining(long deadline) throws TimeoutException {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            throw new TimeoutException();
        }
        return remaining;
    }

    private static void startDaemon(Runnable task, String name) {
        Thread thread = new Thread(task, "paicli-review-" + name);
        thread.setDaemon(true);
        thread.start();
    }

    private static void closePipe(InputStream stream) {
        try {
            stream.close();
        } catch (IOException ignored) {
            // The process may already have closed the pipe.
        }
    }

    private void collectUntrackedFiles(Captured paths, Preview preview) throws IOException {
        preview.truncated |= paths.truncated();
        String names = paths.text();
        int remaining = MAX_INPUT_BYTES;
        for (int start = 0, end; (end = names.indexOf('\0', start)) >= 0; start = end + 1) {
            if (remaining == 0) {
                preview.truncated = true;
                return;
            }
            String path = validateRelativePath(names.substring(start, end));
            if (path == null || ReviewPathPolicy.isSensitiveOrIgnoredPath(path)) {
                preview.skip();
                continue;
            }
            Path file;
            try {
                file = ReviewPathPolicy.resolveAllowed(projectRoot, path);
            } catch (PolicyException | InvalidPathException e) {
                preview.skip();
                continue;
            }
            if (!Files.isRegularFile(file)) {
                continue;
            }
            int limit = Math.min(MAX_UNTRACKED_FILE_BYTES, remaining);
            Captured input = readFilePrefix(file, limit);
            // Count names and preview overhead too, so a list of empty files cannot accumulate unbounded work.
            remaining = Math.max(0, remaining - input.bytes().length - path.length() - 128);
            if (isBinary(input.bytes())) {
                preview.skip();
                continue;
            }
            String text = input.text().replace("\r\n", "\n");
            String[] lines = text.split("\n", -1);
            String section = DIFF_HEADER + "a/" + path + " b/" + path
                    + "\nnew file mode 100644\n--- /dev/null\n+++ b/" + path
                    + "\n@@ -0,0 +1," + lines.length + " @@\n+" + String.join("\n+", lines);
            preview.truncated |= input.truncated();
            if (input.truncated()) {
                section += "\n+... (未跟踪文件内容超过预览上限，已截断)";
            }
            preview.add(path, section);
        }
    }

    private static void collectFilteredDiff(Captured input, Preview preview) {
        preview.truncated |= input.truncated();
        String text = input.text().replace("\r\n", "\n");
        int start = text.startsWith(DIFF_HEADER) ? 0 : nextBlock(text, 0);
        while (start >= 0) {
            int next = nextBlock(text, start);
            String section = text.substring(start, next < 0 ? text.length() : next);
            String path = parseSectionPath(section, next < 0 && input.truncated());
            if (path == null) {
                preview.skip();
            } else {
                preview.add(path, section.stripTrailing());
            }
            start = next;
        }
    }

    private static int nextBlock(String text, int start) {
        int next = text.indexOf("\n" + DIFF_HEADER, start);
        return next < 0 ? -1 : next + 1;
    }

    private static String parseSectionPath(String section, boolean partial) {
        int headerEnd = section.indexOf('\n');
        if (headerEnd < 0 || headerEnd > MAX_HEADER_LINE_CHARS) {
            return null;
        }

        String from = null;
        String to = null;
        String renameFrom = null;
        String renameTo = null;
        String copyFrom = null;
        String copyTo = null;
        boolean added = false;
        boolean deleted = false;
        boolean inHunk = false;
        for (int start = headerEnd + 1; start < section.length(); ) {
            int end = section.indexOf('\n', start);
            if (end < 0) {
                if (partial && !inHunk) {
                    return null;
                }
                end = section.length();
            }
            if (!inHunk && end - start > MAX_HEADER_LINE_CHARS) {
                return null;
            }
            String line = section.substring(start, end);
            start = end + 1;
            if (line.startsWith("@@ ")) {
                inHunk = true;
                continue;
            }
            if (inHunk) {
                if (!line.isEmpty() && " +-".indexOf(line.charAt(0)) < 0
                        && !line.equals("\\ No newline at end of file")) {
                    return null;
                }
                continue;
            }

            if (line.startsWith("--- ")) {
                if (from != null || (from = sidePath(line.substring(4), "a/", true)) == null) {
                    return null;
                }
            } else if (line.startsWith("+++ ")) {
                if (to != null || (to = sidePath(line.substring(4), "b/", true)) == null) {
                    return null;
                }
            } else if (line.startsWith("rename from ")) {
                if (renameFrom != null || (renameFrom = sidePath(line.substring(12), "", false)) == null) {
                    return null;
                }
            } else if (line.startsWith("rename to ")) {
                if (renameTo != null || (renameTo = sidePath(line.substring(10), "", false)) == null) {
                    return null;
                }
            } else if (line.startsWith("copy from ")) {
                if (copyFrom != null || (copyFrom = sidePath(line.substring(10), "", false)) == null) {
                    return null;
                }
            } else if (line.startsWith("copy to ")) {
                if (copyTo != null || (copyTo = sidePath(line.substring(8), "", false)) == null) {
                    return null;
                }
            } else if (line.startsWith("new file mode ")) {
                if (added || !MODE.matcher(line.substring(14)).matches()) {
                    return null;
                }
                added = true;
            } else if (line.startsWith("deleted file mode ")) {
                if (deleted || !MODE.matcher(line.substring(18)).matches()) {
                    return null;
                }
                deleted = true;
            } else if (!line.isBlank() && !EXTENDED_HEADER.matcher(line).matches()) {
                // Binary and unrecognized extended headers must not be included.
                return null;
            }
        }

        boolean rename = renameFrom != null || renameTo != null;
        boolean copy = copyFrom != null || copyTo != null;
        if ((!inHunk && partial) || (from == null) != (to == null) || (inHunk && from == null)
                || rename && (renameFrom == null || renameTo == null) || copy && (copyFrom == null || copyTo == null)
                || rename && copy || added && deleted) {
            return null;
        }
        boolean noSource = NULL_PATH.equals(from);
        boolean noTarget = NULL_PATH.equals(to);
        if (noSource && noTarget || (rename || copy) && (added || deleted || noSource || noTarget)
                || from != null && (added && !noSource || deleted && !noTarget)) {
            return null;
        }

        String declaredFrom = rename ? renameFrom : copy ? copyFrom : null;
        String declaredTo = rename ? renameTo : copy ? copyTo : null;
        if (declaredFrom != null && from != null && (!declaredFrom.equals(from) || !declaredTo.equals(to))) {
            return null;
        }

        String primaryPath = noTarget ? from : to;
        String expectedFrom = declaredFrom != null ? declaredFrom : noSource ? primaryPath : from;
        String expectedTo = declaredTo != null ? declaredTo : noTarget ? primaryPath : to;
        PathPair pair = matchGitHeader(section.substring(DIFF_HEADER.length(), headerEnd),
                expectedFrom, expectedTo, rename || copy);
        if (pair == null || ReviewPathPolicy.isSensitiveOrIgnoredPath(pair.from())
                || ReviewPathPolicy.isSensitiveOrIgnoredPath(pair.to())) {
            return null;
        }
        return noTarget || deleted ? pair.from() : pair.to();
    }

    private static PathPair matchGitHeader(String header, String from, String to, boolean movement) {
        PathPair match = null;
        int candidates = 0;
        for (int pos = header.indexOf(' '); pos >= 0; pos = header.indexOf(' ', pos + 1)) {
            if (!header.startsWith("b/", pos + 1) && !header.startsWith("\"b/", pos + 1)) {
                continue;
            }
            if (++candidates > 32) {
                return null; // Bound ambiguous unquoted header parsing.
            }
            String leftPath = sidePath(header.substring(0, pos), "a/", false);
            String rightPath = sidePath(header.substring(pos + 1), "b/", false);
            if (leftPath == null || rightPath == null
                    || from != null && !from.equals(leftPath) || to != null && !to.equals(rightPath)
                    || !movement && !leftPath.equals(rightPath)) {
                continue;
            }
            if (match != null) {
                return null;
            }
            match = new PathPair(leftPath, rightPath);
        }
        return match;
    }

    private record PathPair(String from, String to) {
    }

    private static String sidePath(String raw, String prefix, boolean fileMarker) {
        if (fileMarker) {
            int tab = raw.indexOf('\t');
            if (tab >= 0) {
                raw = raw.substring(0, tab);
            }
            if (NULL_PATH.equals(raw)) {
                return NULL_PATH;
            }
        }
        String unquoted = unquoteGitPath(raw);
        if (unquoted == null || !unquoted.startsWith(prefix)) {
            return null;
        }
        return validateRelativePath(unquoted.substring(prefix.length()));
    }

    private static String validateRelativePath(String path) {
        if (path.isBlank() || path.startsWith("/") || path.indexOf('\\') >= 0 || path.indexOf(':') >= 0
                || path.indexOf('\uFFFD') >= 0 || path.codePoints().anyMatch(Character::isISOControl)) {
            return null;
        }
        for (String segment : path.split("/", -1)) {
            if (segment.isBlank() || segment.equals(".") || segment.equals("..")) {
                return null;
            }
        }
        try {
            return Path.of(path).isAbsolute() ? null : path;
        } catch (InvalidPathException e) {
            return null;
        }
    }

    static String unquoteGitPath(String value) {
        if (!value.startsWith("\"")) {
            return value.indexOf('"') < 0 ? value : null;
        }
        if (value.length() < 2 || !value.endsWith("\"")) {
            return null;
        }
        String inner = value.substring(1, value.length() - 1);
        ByteArrayOutputStream decoded = new ByteArrayOutputStream(inner.length());
        for (int i = 0; i < inner.length(); ) {
            int codePoint = inner.codePointAt(i);
            i += Character.charCount(codePoint);
            if (codePoint == '"') {
                return null;
            }
            if (codePoint != '\\') {
                decoded.writeBytes(new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8));
                continue;
            }
            if (i >= inner.length()) {
                return null;
            }
            char escape = inner.charAt(i++);
            if (escape == '\\' || escape == '"') {
                decoded.write(escape);
            } else if (escape >= '0' && escape <= '3' && i + 1 < inner.length()
                    && isOctal(inner.charAt(i)) && isOctal(inner.charAt(i + 1))) {
                decoded.write(Integer.parseInt(inner.substring(i - 1, i + 2), 8));
                i += 2;
            } else {
                // Other valid Git escapes are control characters, which cannot be reviewed as paths.
                return null;
            }
        }
        return decoded.toString(StandardCharsets.UTF_8);
    }

    private static boolean isOctal(char c) {
        return c >= '0' && c <= '7';
    }

    private static Captured readFilePrefix(Path file, int limit) throws IOException {
        try (InputStream stream = Files.newInputStream(file)) {
            return capture(stream, limit, false);
        }
    }

    private static Captured capture(InputStream stream, int limit, boolean drain) throws IOException {
        byte[] bytes = stream.readNBytes(limit);
        boolean truncated = bytes.length == limit && stream.read() != -1;
        if (drain && truncated) {
            stream.transferTo(java.io.OutputStream.nullOutputStream());
        }
        return new Captured(bytes, truncated);
    }

    record Captured(byte[] bytes, boolean truncated) {
        String text() {
            int length = bytes.length;
            if (truncated && length > 0) {
                int lead = length - 1;
                while (lead > 0 && (bytes[lead] & 0xc0) == 0x80) {
                    lead--;
                }
                int first = bytes[lead] & 0xff;
                int width = first >= 0xf0 ? 4 : first >= 0xe0 ? 3 : first >= 0xc0 ? 2 : 1;
                if (length - lead < width) {
                    length = lead;
                }
            }
            return new String(bytes, 0, length, StandardCharsets.UTF_8);
        }
    }

    private static boolean isBinary(byte[] bytes) {
        for (int i = 0; i < Math.min(bytes.length, 8192); i++) {
            if (bytes[i] == 0) {
                return true;
            }
        }
        return false;
    }

    private static final class Preview {
        private final int limit;
        private final StringBuilder text = new StringBuilder();
        private final Set<String> changed = new LinkedHashSet<>();
        private final List<String> skipped = new ArrayList<>();
        private int measuredBytes;
        private int previewBytes;
        private boolean truncated;

        private Preview(int limit) {
            this.limit = limit;
        }

        private void skip() {
            skipped.add("[已过滤]");
        }

        private void add(String path, String section) {
            changed.add(path);
            byte[] bytes = section.getBytes(StandardCharsets.UTF_8);
            int separator = measuredBytes == 0 ? 0 : 2;
            boolean previewFull = previewBytes < measuredBytes;
            measuredBytes += bytes.length + separator;
            if (previewFull) {
                return;
            }

            int budget = limit - previewBytes - separator;
            if (bytes.length <= budget) {
                if (separator != 0) {
                    text.append("\n\n");
                }
                text.append(section);
                previewBytes += bytes.length + separator;
                return;
            }

            truncated = true;
            if (budget <= 0) {
                return;
            }
            int length = budget;
            while ((bytes[length] & 0xc0) == 0x80) {
                length--;
            }
            int newline = length;
            while (newline > 0 && bytes[newline - 1] != '\n') {
                newline--;
            }
            if (newline > 0) {
                length = newline - 1;
            }
            if (length > 0) {
                if (separator != 0) {
                    text.append("\n\n");
                }
                text.append(new String(bytes, 0, length, StandardCharsets.UTF_8));
                previewBytes += separator + length;
            }
        }

        private ReviewDiffBundle build(ReviewOptions.Mode mode, String source) {
            return new ReviewDiffBundle(mode, source, new ArrayList<>(changed), text.toString(), truncated, measuredBytes, skipped);
        }
    }
}
