package com.paicli.review;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReviewOptionsTest {

    @Test
    void parsesWorkingTreeDefaultAndFocusPrompt() {
        ReviewOptions empty = ReviewOptions.parse("");
        assertEquals(ReviewOptions.Mode.WORKING_TREE, empty.mode());
        assertEquals("", empty.focusPrompt());

        ReviewOptions focused = ReviewOptions.parse("重点检查空指针和并发安全");
        assertEquals(ReviewOptions.Mode.WORKING_TREE, focused.mode());
        assertEquals("重点检查空指针和并发安全", focused.focusPrompt());
    }

    @Test
    void parsesStagedWithFocusPrompt() {
        ReviewOptions opts = ReviewOptions.parse("--staged 检查 SQL 注入与边界条件");
        assertEquals(ReviewOptions.Mode.STAGED, opts.mode());
        assertEquals("检查 SQL 注入与边界条件", opts.focusPrompt());
    }

    @Test
    void parsesBaseRefAndTripleDotShorthand() {
        ReviewOptions base = ReviewOptions.parse("--base main 关注异常处理");
        assertEquals(ReviewOptions.Mode.BASE_REF, base.mode());
        assertEquals("main", base.baseRef());
        assertEquals("HEAD", base.headRef());
        assertEquals("关注异常处理", base.focusPrompt());

        ReviewOptions range = ReviewOptions.parse("origin/main...feature/pr-2 检查并发");
        assertEquals(ReviewOptions.Mode.BASE_REF, range.mode());
        assertEquals("origin/main", range.baseRef());
        assertEquals("feature/pr-2", range.headRef());
        assertEquals("检查并发", range.focusPrompt());
    }

    @Test
    void parsesValidRelativePatchPath(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("changes.diff"), "diff --git a/A.java b/A.java\n");
        ReviewOptions opts = ReviewOptions.parse("--patch changes.diff 重点看安全", tempDir);
        assertEquals(ReviewOptions.Mode.PATCH_FILE, opts.mode());
        assertEquals("changes.diff", opts.patchPath());
        assertEquals("重点看安全", opts.focusPrompt());
    }

    @Test
    void rejectsUnknownFlagsAndConflictingModes() {
        assertThrows(IllegalArgumentException.class, () -> ReviewOptions.parse("--unknown"));
        assertThrows(IllegalArgumentException.class, () -> ReviewOptions.parse("--staged --base main"));
        assertThrows(IllegalArgumentException.class, () -> ReviewOptions.parse("--base"));
        assertThrows(IllegalArgumentException.class, () -> ReviewOptions.parse("--patch"));
    }

    @Test
    void rejectsMaliciousGitRefs() {
        assertThrows(IllegalArgumentException.class, () -> ReviewOptions.parse("--base --output=/tmp/x"));
        assertThrows(IllegalArgumentException.class, () -> ReviewOptions.parse("--base -main"));
        assertThrows(IllegalArgumentException.class, () -> ReviewOptions.parse("--base main..HEAD"));
        assertThrows(IllegalArgumentException.class, () -> ReviewOptions.parse("--base main;rm"));
        assertThrows(IllegalArgumentException.class, () -> ReviewOptions.parse("-evil...HEAD"));
    }

    @Test
    void rejectsPatchPathEscapeAndSensitiveFiles(@TempDir Path tempDir) {
        assertThrows(IllegalArgumentException.class, () -> ReviewOptions.parse("--patch ../secret.diff", tempDir));
        assertThrows(IllegalArgumentException.class, () -> ReviewOptions.parse("--patch /etc/passwd", tempDir));
        assertThrows(IllegalArgumentException.class, () -> ReviewOptions.parse("--patch C:\\Windows\\win.ini", tempDir));
        assertThrows(IllegalArgumentException.class, () -> ReviewOptions.parse("--patch .env", tempDir));
        assertThrows(IllegalArgumentException.class, () -> ReviewOptions.parse("--patch .env.local", tempDir));
        assertThrows(IllegalArgumentException.class, () -> ReviewOptions.parse("--patch target/out.diff", tempDir));
    }

    @Test
    void patchValidationErrorsDoNotDiscloseRejectedPaths() {
        for (String path : List.of("nested/.env-private", "backups/private.diff", "../outside.diff",
                "/other/private.diff", "C:/other/private.diff", "invalid\0name.diff")) {
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> ReviewOptions.validatePatchPath(path, Path.of(".")));
            assertFalse(failure.getMessage().contains(path));
            assertNull(failure.getCause());
        }
    }
}
