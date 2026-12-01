package com.paicli.review;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReviewDiffCollectorTest {

    @Test
    void collectsEmptyWorkingTreeWithoutChanges(@TempDir Path repo) throws Exception {
        initGitRepo(repo);
        Files.writeString(repo.resolve("App.java"), "class App {}\n");
        git(repo, "add", "App.java");
        git(repo, "commit", "-m", "init");

        ReviewDiffCollector collector = new ReviewDiffCollector(repo);
        ReviewDiffBundle bundle = collector.collect(ReviewOptions.workingTree(""));

        assertTrue(bundle.isEmpty());
        assertTrue(bundle.changedFiles().isEmpty());
        assertFalse(bundle.truncated());
    }

    @Test
    void collectsStagedUnstagedAndUntrackedWhileFilteringSensitivePaths(@TempDir Path repo) throws Exception {
        initGitRepo(repo);
        Files.writeString(repo.resolve("App.java"), "class App {\n    int v = 1;\n}\n");
        Files.writeString(repo.resolve("Helper.java"), "class Helper {}\n");
        git(repo, "add", ".");
        git(repo, "commit", "-m", "init");

        // Staged change
        Files.writeString(repo.resolve("App.java"), "class App {\n    int v = 2;\n}\n");
        git(repo, "add", "App.java");

        // Unstaged change
        Files.writeString(repo.resolve("Helper.java"), "class Helper {\n    void ping() {}\n}\n");

        // Untracked normal file & sensitive/ignored files
        Files.writeString(repo.resolve("NewUtil.java"), "class NewUtil {}\n");
        Files.writeString(repo.resolve(".env"), "API_KEY=super-secret-value\n");
        Files.writeString(repo.resolve(".env.prod"), "SECRET=top-secret\n");
        Files.createDirectories(repo.resolve("target"));
        Files.writeString(repo.resolve("target/generated.txt"), "build-noise\n");

        ReviewDiffCollector collector = new ReviewDiffCollector(repo);

        // 1. Working tree mode
        ReviewDiffBundle working = collector.collect(ReviewOptions.workingTree(""));
        assertFalse(working.isEmpty());
        assertTrue(working.changedFiles().contains("App.java"));
        assertTrue(working.changedFiles().contains("Helper.java"));
        assertTrue(working.changedFiles().contains("NewUtil.java"));
        assertFalse(working.changedFiles().contains(".env"));
        assertFalse(working.diffText().contains("super-secret-value"));
        assertFalse(working.diffText().contains("top-secret"));
        assertFalse(working.diffText().contains("build-noise"));
        assertFalse(working.skippedPaths().isEmpty());
        assertFalse(working.skippedPaths().toString().contains(".env"));

        // 2. Staged mode only sees App.java
        ReviewDiffBundle staged = collector.collect(ReviewOptions.staged(""));
        assertEquals(List.of("App.java"), staged.changedFiles());
        assertTrue(staged.diffText().contains("+    int v = 2;"));
        assertFalse(staged.diffText().contains("Helper.java"));
    }

    @Test
    void collectsBaseRefDiffBetweenBranches(@TempDir Path repo) throws Exception {
        initGitRepo(repo);
        Files.writeString(repo.resolve("Main.java"), "class Main { int x = 1; }\n");
        git(repo, "add", "Main.java");
        git(repo, "commit", "-m", "base");
        git(repo, "branch", "-M", "main");

        git(repo, "checkout", "-b", "feature");
        Files.writeString(repo.resolve("Main.java"), "class Main { int x = 42; }\n");
        git(repo, "add", "Main.java");
        git(repo, "commit", "-m", "feature update");

        ReviewDiffCollector collector = new ReviewDiffCollector(repo);
        ReviewDiffBundle bundle = collector.collect(ReviewOptions.baseRef("main", "HEAD", ""));

        assertFalse(bundle.isEmpty());
        assertEquals(List.of("Main.java"), bundle.changedFiles());
        assertTrue(bundle.diffText().contains("+class Main { int x = 42; }"));
    }

    @Test
    void truncatesLargeDiffAtConfiguredBudget(@TempDir Path repo) throws Exception {
        StringBuilder largePatch = new StringBuilder();
        largePatch.append("diff --git a/Big.java b/Big.java\n")
                .append("--- a/Big.java\n")
                .append("+++ b/Big.java\n")
                .append("@@ -1,1 +1,200 @@\n");
        for (int i = 0; i < 200; i++) {
            largePatch.append("+    String line").append(i).append(" = \"0123456789abcdef0123456789abcdef\";\n");
        }
        Files.writeString(repo.resolve("large.patch"), largePatch.toString(), StandardCharsets.UTF_8);

        ReviewDiffCollector collector = new ReviewDiffCollector(repo, 1024);
        ReviewDiffBundle bundle = collector.collect(ReviewOptions.patchFile("large.patch", repo, ""));

        assertFalse(bundle.isEmpty());
        assertTrue(bundle.truncated());
        assertTrue(bundle.totalRawBytes() > 1024);
        assertTrue(bundle.diffText().getBytes(StandardCharsets.UTF_8).length <= 1024);
        assertEquals(List.of("Big.java"), bundle.changedFiles());
    }

    @Test
    void patchModeFiltersSensitiveDiffSections(@TempDir Path repo) throws Exception {
        String patch = """
                diff --git a/.env b/.env
                --- a/.env
                +++ b/.env
                @@ -1 +1 @@
                -OLD=1
                +API_KEY=leaked-token
                diff --git a/Safe.java b/Safe.java
                --- a/Safe.java
                +++ b/Safe.java
                @@ -1 +1 @@
                -int a = 1;
                +int a = 2;
                """;
        Files.writeString(repo.resolve("mixed.diff"), patch, StandardCharsets.UTF_8);

        ReviewDiffCollector collector = new ReviewDiffCollector(repo);
        ReviewDiffBundle bundle = collector.collect(ReviewOptions.patchFile("mixed.diff", repo, ""));

        assertEquals(List.of("Safe.java"), bundle.changedFiles());
        assertFalse(bundle.diffText().contains("leaked-token"));
        assertEquals(1, bundle.skippedPaths().size());
        assertFalse(bundle.skippedPaths().toString().contains(".env"));
    }

    @Test
    void collectsChineseTrackedUntrackedSpacedPathsAndOctalPatch(@TempDir Path repo) throws Exception {
        initGitRepo(repo);
        // Intentionally leave core.quotePath at default (true) to prove collector passes -c core.quotePath=false
        Files.writeString(repo.resolve("中文已跟踪文档.md"), "旧内容\n", StandardCharsets.UTF_8);
        git(repo, "add", ".");
        git(repo, "commit", "-m", "init chinese");

        Files.writeString(repo.resolve("中文已跟踪文档.md"), "新内容\n", StandardCharsets.UTF_8);
        Files.writeString(repo.resolve("项目事实梳理_未跟踪测试.md"), "未跟踪中文内容\n", StandardCharsets.UTF_8);
        Files.createDirectories(repo.resolve("sub dir"));
        Files.writeString(repo.resolve("sub dir/Spaced File.java"), "class Spaced {}\n", StandardCharsets.UTF_8);

        ReviewDiffCollector collector = new ReviewDiffCollector(repo);
        ReviewDiffBundle working = collector.collect(ReviewOptions.workingTree(""));

        assertFalse(working.isEmpty());
        assertTrue(working.changedFiles().contains("中文已跟踪文档.md"), working.changedFiles().toString());
        assertTrue(working.changedFiles().contains("项目事实梳理_未跟踪测试.md"), working.changedFiles().toString());
        assertTrue(working.changedFiles().contains("sub dir/Spaced File.java"), working.changedFiles().toString());
        assertTrue(working.diffText().contains("+新内容"));
        assertTrue(working.diffText().contains("+未跟踪中文内容"));

        // External patch with default Git octal-quoted UTF-8 header ("b/\344\270\255\346\226\207.txt" -> "中文.txt")
        String octalPatch = "diff --git \"a/\\344\\270\\255\\346\\226\\207.txt\" \"b/\\344\\270\\255\\346\\226\\207.txt\"\n"
                + "--- \"a/\\344\\270\\255\\346\\226\\207.txt\"\n"
                + "+++ \"b/\\344\\270\\255\\346\\226\\207.txt\"\n"
                + "@@ -1 +1 @@\n-old\n+new\n";
        Files.writeString(repo.resolve("octal.patch"), octalPatch, StandardCharsets.UTF_8);
        ReviewDiffBundle fromOctal = collector.collect(ReviewOptions.patchFile("octal.patch", repo, ""));
        assertEquals(List.of("中文.txt"), fromOctal.changedFiles());
    }

    @Test
    void collectsPureGitRenameWithSpaces(@TempDir Path repo) throws Exception {
        initGitRepo(repo);
        Files.writeString(repo.resolve("LegacyService.java"), "class LegacyService {}\n", StandardCharsets.UTF_8);
        git(repo, "add", ".");
        git(repo, "commit", "-m", "base");
        git(repo, "branch", "-M", "main");

        git(repo, "checkout", "-b", "rename-branch");
        Files.createDirectories(repo.resolve("new module"));
        git(repo, "mv", "LegacyService.java", "new module/Renamed Service.java");
        git(repo, "commit", "-m", "pure 100% rename");

        ReviewDiffCollector collector = new ReviewDiffCollector(repo);
        ReviewDiffBundle bundle = collector.collect(ReviewOptions.baseRef("main", "HEAD", ""));

        assertFalse(bundle.isEmpty());
        assertEquals(List.of("new module/Renamed Service.java"), bundle.changedFiles());
        assertTrue(bundle.diffText().contains("rename to new module/Renamed Service.java"));
    }

    @Test
    void collectsCurrentRepositoryWorkingTreeWithoutInvalidPathCrash() throws Exception {
        Path realRepo = currentTestRepository();
        ReviewDiffCollector collector = new ReviewDiffCollector(realRepo);
        ReviewDiffBundle bundle = collector.collect(ReviewOptions.workingTree(""));
        assertNotNull(bundle);
    }

    @Test
    void rejectsConflictingAndSensitiveSidesBeforePublishingEitherPath(
            @TempDir(cleanup = CleanupMode.NEVER) Path repo) throws Exception {
        String patch = """
                diff --git a/.env-private b/Safe.java
                similarity index 100%
                rename from .env-private
                rename to Safe.java
                diff --git a/Readable.java b/dir/.ENV-secret
                similarity index 100%
                copy from Readable.java
                copy to dir/.ENV-secret
                diff --git a/Alpha.java b/Beta.java
                similarity index 100%
                rename from Other.java
                rename to Beta.java
                diff --git a/Visible.java b/Visible.java
                --- a/Visible.java
                +++ b/conflict.java
                @@ -1 +1 @@
                -invalid-old
                +invalid-new
                diff --git a/Delete.java b/Delete.java
                new file mode 100644
                --- a/Delete.java
                +++ /dev/null
                @@ -1 +0,0 @@
                -wrong-null-side
                diff --git a/Unknown.java b/Unknown.java
                copy to Unknown.java
                diff --git a/a/Old Name.java b/b/New Name.java
                similarity index 100%
                rename from a/Old Name.java
                rename to b/New Name.java
                diff --git a/a/Source.java b/b/Destination.java
                similarity index 100%
                copy from a/Source.java
                copy to b/Destination.java
                diff --git a/Good.java b/Good.java
                --- a/Good.java
                +++ b/Good.java
                @@ -1 +1 @@
                --- a/just-hunk-text
                +++ b/just-hunk-text
                diff --git a/Added.java b/Added.java
                new file mode 100644
                --- /dev/null
                +++ b/Added.java
                @@ -0,0 +1 @@
                +new
                diff --git a/Deleted.java b/Deleted.java
                deleted file mode 100644
                --- a/Deleted.java
                +++ /dev/null
                @@ -1 +0,0 @@
                -old
                """;
        ReviewDiffBundle bundle = collectPatch(repo, patch, ReviewDiffCollector.DEFAULT_MAX_DIFF_BYTES);

        assertEquals(List.of("b/New Name.java", "b/Destination.java", "Good.java", "Added.java", "Deleted.java"),
                bundle.changedFiles());
        assertEquals(6, bundle.skippedPaths().size());
        assertFalse(bundle.skippedPaths().toString().contains(".env-private"));
        assertFalse(bundle.diffText().contains(".env-private"));
        assertFalse(bundle.diffText().contains(".ENV-secret"));
        assertFalse(bundle.diffText().contains("invalid-new"));
        assertFalse(bundle.diffText().contains("wrong-null-side"));
        assertTrue(bundle.diffText().contains("+++ b/just-hunk-text"));
    }

    @Test
    void readsBoundedPatchPrefixAndKeepsWholeUnicodeCodePoints(
            @TempDir(cleanup = CleanupMode.NEVER) Path repo) throws Exception {
        String header = "diff --git a/😀.java b/😀.java\n--- a/😀.java\n+++ b/😀.java\n@@ -1 +1 @@\n-old\n+";
        int bytesBeforeEmoji = header.getBytes(StandardCharsets.UTF_8).length;
        String patch = header + "x".repeat(ReviewDiffCollector.MAX_INPUT_BYTES - bytesBeforeEmoji - 2)
                + "😀" + "y".repeat(4096);
        ReviewDiffBundle large = collectPatch(repo, patch, ReviewDiffCollector.DEFAULT_MAX_DIFF_BYTES);

        assertEquals(List.of("😀.java"), large.changedFiles());
        assertTrue(large.truncated());
        assertEquals(ReviewDiffCollector.MAX_INPUT_BYTES - 2, large.totalRawBytes());
        assertTrue(large.diffText().getBytes(StandardCharsets.UTF_8).length <= 64 * 1024);
        assertFalse(large.diffText().contains("\uFFFD"));

        ReviewDiffBundle splitCodePoint = collectPatch(repo, header + "new\n", 16);
        assertEquals("diff --git a/", splitCodePoint.diffText());
        ReviewDiffBundle wholeCodePoint = collectPatch(repo, header + "new\n", 17);
        assertEquals("diff --git a/😀", wholeCodePoint.diffText());
        ReviewDiffBundle small = collectPatch(repo, header + "new\n", 1024);
        assertEquals((header + "new").getBytes(StandardCharsets.UTF_8).length, small.totalRawBytes());
        assertEquals(header + "new", small.diffText());
        assertFalse(small.truncated());
    }

    @Test
    void drainsBothProcessPipesAndRetainsOnlyBoundedOutput() throws Exception {
        ReviewDiffCollector.Captured captured = ReviewDiffCollector.captureProcess(
                subprocess("flood"), Duration.ofSeconds(10), 4097);
        assertTrue(captured.truncated());
        assertEquals(4097, captured.bytes().length);
        assertEquals("x".repeat(4095), captured.text());
    }

    @Test
    void timesOutWhenChildKeepsBothPipesOpen() {
        IOException failure = assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> assertThrows(IOException.class, () -> ReviewDiffCollector.captureProcess(
                        subprocess("hang"), Duration.ofMillis(900), 4096)));
        assertTrue(failure.getMessage().contains("超时"));
    }

    @Test
    void collectsKnownChangesBetweenExistingRepositoryCommits() throws Exception {
        Path repo = currentTestRepository();
        if (System.getProperty("taoplan.review.test.repo") == null) {
            for (String revision : List.of("026eb3c", "1abc686", "d7d9ef9")) {
                Process probe = new ProcessBuilder("git", "rev-parse", "--verify", "--quiet", revision + "^{commit}")
                        .directory(repo.toFile()).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                int exit = probe.waitFor();
                assumeTrue(exit != 1, "Git checkout does not include historical revision " + revision);
                assertEquals(0, exit, "Could not inspect checkout history");
            }
        }
        assertExistingChange(repo, "026eb3c", "docs/evaluation-delivery-status.md", "首版交付状态");
        assertExistingChange(repo, "1abc686", ".github/workflows/evaluation-deterministic.yml", "evaluation");
        String migration = gitOutput(repo, "diff", "--name-status", "--find-renames", "1abc686...d7d9ef9", "--");
        assertTrue(migration.contains("evaluation/cases/normalize-null-fix.json\tevaluation/suites/coding/cases/normalize-null-fix.json"));
        ReviewDiffBundle bundle = new ReviewDiffCollector(repo).collect(ReviewOptions.baseRef("1abc686", "d7d9ef9", ""));
        assertTrue(bundle.changedFiles().contains("evaluation/suites/coding/cases/normalize-null-fix.json"));
    }

    private static Path currentTestRepository() {
        String explicitRepo = System.getProperty("taoplan.review.test.repo");
        Path repo = Path.of(explicitRepo == null ? "" : explicitRepo).toAbsolutePath();
        if (explicitRepo == null) {
            assumeTrue(Files.exists(repo.resolve(".git")), "Source snapshot has no Git checkout metadata");
        }
        return repo;
    }

    private static ReviewDiffBundle collectPatch(Path repo, String patch, int budget) throws IOException {
        Path file = Files.createTempFile(repo, "review-", ".patch");
        Files.writeString(file, patch, StandardCharsets.UTF_8);
        return new ReviewDiffCollector(repo, budget)
                .collect(ReviewOptions.patchFile(file.getFileName().toString(), repo, ""));
    }

    private static ProcessBuilder subprocess(String mode) {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path java = Files.exists(bin.resolve("java.exe")) ? bin.resolve("java.exe") : bin.resolve("java");
        return new ProcessBuilder(java.toString(), "-cp", System.getProperty("java.class.path"),
                ChildProcess.class.getName(), mode);
    }

    public static class ChildProcess {
        public static void main(String[] args) throws Exception {
            if ("hang".equals(args[0])) {
                System.out.print("waiting");
                System.out.flush();
                Thread.sleep(30_000);
                return;
            }
            System.out.write(("x".repeat(4095) + "😀").getBytes(StandardCharsets.UTF_8));
            byte[] data = "a".repeat(8192).getBytes(StandardCharsets.UTF_8);
            for (int i = 0; i < 512; i++) {
                System.err.write(data);
                System.out.write(data);
            }
        }
    }

    private static void assertExistingChange(Path repo, String base, String path, String excerpt) throws Exception {
        assertTrue(gitOutput(repo, "diff", "--name-only", base + "...d7d9ef9", "--", path).contains(path));
        assertTrue(gitOutput(repo, "diff", base + "...d7d9ef9", "--", path).contains(excerpt));
        ReviewDiffBundle bundle = new ReviewDiffCollector(repo).collect(ReviewOptions.baseRef(base, "d7d9ef9", ""));
        assertTrue(bundle.changedFiles().contains(path));
        assertTrue(bundle.diffText().contains(excerpt));
    }

    private static void initGitRepo(Path repo) throws Exception {
        git(repo, "init");
        git(repo, "config", "user.email", "test@example.com");
        git(repo, "config", "user.name", "Test User");
        git(repo, "config", "core.autocrlf", "false");
    }

    private static void git(Path dir, String... args) throws Exception {
        gitOutput(dir, args);
    }

    private static String gitOutput(Path dir, String... args) throws Exception {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        Process p = new ProcessBuilder(cmd)
                .directory(dir.toFile())
                .redirectErrorStream(true)
                .start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int code = p.waitFor();
        if (code != 0) {
            throw new IOException("git failed (" + code + "): " + output);
        }
        return output;
    }
}
