package com.paicli.review;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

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
        assertTrue(working.skippedPaths().contains(".env"));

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
        assertTrue(bundle.skippedPaths().contains(".env"));
    }

    private static void initGitRepo(Path repo) throws Exception {
        git(repo, "init");
        git(repo, "config", "user.email", "test@example.com");
        git(repo, "config", "user.name", "Test User");
        git(repo, "config", "core.autocrlf", "false");
    }

    private static void git(Path dir, String... args) throws Exception {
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
    }
}
