package com.paicli.policy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.paicli.browser.BrowserAuditMetadata;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class AuditLogTest {

    @Test
    void evalSafeAuditWriteFailureIsExplicitAndPayloadFree(@TempDir Path tempDir) throws Exception {
        Path notDirectory = tempDir.resolve("blocked");
        Files.writeString(notDirectory, "synthetic");
        String previous = System.getProperty(AuditLog.EVAL_SAFE_PROPERTY);
        try {
            System.setProperty(AuditLog.EVAL_SAFE_PROPERTY, "true");
            var failure = assertThrows(IllegalStateException.class,
                    () -> new AuditLog(notDirectory).record(AuditLog.AuditEntry.allow("read_file", "private-body", 0)));
            assertEquals("eval audit write failed", failure.getMessage());
            assertNull(failure.getCause());
        } finally {
            if (previous == null) System.clearProperty(AuditLog.EVAL_SAFE_PROPERTY);
            else System.setProperty(AuditLog.EVAL_SAFE_PROPERTY, previous);
        }
    }

    @Test
    void evalSafeModeSuppressesEveryPayloadFieldAndRestoresDefault(@TempDir Path tempDir) throws Exception {
        String previous = System.getProperty(AuditLog.EVAL_SAFE_PROPERTY);
        String sentinel = "arbitrary-provider-body";
        AuditLog log = new AuditLog(tempDir);
        try {
            System.setProperty(AuditLog.EVAL_SAFE_PROPERTY, "true");
            log.record(new AuditLog.AuditEntry(sentinel, sentinel, sentinel, "deny", sentinel,
                    "policy", 3, new BrowserAuditMetadata(sentinel, true, sentinel), sentinel, sentinel));
            // Default and direct AuditLog.record callers share the same safe write boundary.
            log.record(AuditLog.AuditEntry.denyByPolicy("execute_command", sentinel, sentinel, 2));
            String json;
            try (var files = Files.list(tempDir)) {
                json = Files.readString(files.findFirst().orElseThrow());
            }
            assertFalse(json.contains(sentinel));
            assertEquals("unrecognized", log.readRecent(2).get(0).tool());
            assertNull(log.readRecent(2).get(0).metadata());
            assertEquals("execute_command", log.readRecent(2).get(1).tool());
            System.clearProperty(AuditLog.EVAL_SAFE_PROPERTY);
            log.record(AuditLog.AuditEntry.allow("write_file", sentinel, 1));
            assertEquals(sentinel, log.readRecent(1).get(0).args());
        } finally {
            if (previous == null) System.clearProperty(AuditLog.EVAL_SAFE_PROPERTY);
            else System.setProperty(AuditLog.EVAL_SAFE_PROPERTY, previous);
        }
    }

    @Test
    void writesEntryAsJsonLineToTodayFile(@TempDir Path tempDir) throws Exception {
        AuditLog log = new AuditLog(tempDir);
        log.record(AuditLog.AuditEntry.allow("write_file", "{\"path\":\"a.txt\"}", 12));

        String today = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
        Path file = tempDir.resolve("audit-" + today + ".jsonl");
        assertTrue(Files.exists(file));

        List<String> lines = Files.readAllLines(file);
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).contains("\"tool\":\"write_file\""));
        assertTrue(lines.get(0).contains("\"outcome\":\"allow\""));
    }

    @Test
    void recordsAllOutcomeKinds(@TempDir Path tempDir) {
        AuditLog log = new AuditLog(tempDir);
        log.record(AuditLog.AuditEntry.allow("write_file", "{}", 1));
        log.record(AuditLog.AuditEntry.denyByHitl("execute_command", "{}", "user reject", 2));
        log.record(AuditLog.AuditEntry.denyByPolicy("execute_command", "{}", "rm -rf /", 3));
        log.record(AuditLog.AuditEntry.error("write_file", "{}", "io fail", 4));

        List<AuditLog.AuditEntry> recent = log.readRecent(10);
        assertEquals(4, recent.size());
        assertEquals("allow", recent.get(0).outcome());
        assertEquals("hitl", recent.get(1).approver());
        assertEquals("policy", recent.get(2).approver());
        assertEquals("error", recent.get(3).outcome());
    }

    @Test
    void writesAndReadsBrowserMetadata(@TempDir Path tempDir) {
        AuditLog log = new AuditLog(tempDir);
        log.record(AuditLog.AuditEntry.allow(
                "mcp__chrome-devtools__click",
                "{}",
                1,
                new BrowserAuditMetadata("shared", true, "https://github.com/settings/profile")));

        AuditLog.AuditEntry entry = log.readRecent(1).get(0);

        assertNotNull(entry.metadata());
        assertEquals("shared", entry.metadata().browserMode());
        assertTrue(entry.metadata().sensitive());
        assertEquals("https://github.com/settings/profile", entry.metadata().targetUrl());
    }

    @Test
    void writesAndReadsRolePermissionFields(@TempDir Path tempDir) {
        AuditLog log = new AuditLog(tempDir);
        log.record(AuditLog.AuditEntry.allow(
                "write_file",
                "{\"path\":\"a.txt\"}",
                1,
                null,
                "WORKER",
                "write"));

        AuditLog.AuditEntry entry = log.readRecent(1).get(0);

        assertEquals("WORKER", entry.role());
        assertEquals("write", entry.permissionLevel());
    }

    @Test
    void evalSafeModePreservesPrReviewerRole(@TempDir Path tempDir) {
        String previous = System.getProperty(AuditLog.EVAL_SAFE_PROPERTY);
        AuditLog log = new AuditLog(tempDir);
        try {
            System.setProperty(AuditLog.EVAL_SAFE_PROPERTY, "true");
            log.record(AuditLog.AuditEntry.denyByPolicy(
                    "write_file", "{}", "denied", 1, null, "PR_REVIEWER", "write"));
            AuditLog.AuditEntry entry = log.readRecent(1).get(0);
            assertEquals("PR_REVIEWER", entry.role());
            assertEquals("deny", entry.outcome());
        } finally {
            if (previous == null) System.clearProperty(AuditLog.EVAL_SAFE_PROPERTY);
            else System.setProperty(AuditLog.EVAL_SAFE_PROPERTY, previous);
        }
    }

    @Test
    void readsOldSevenFieldAuditJson(@TempDir Path tempDir) throws Exception {
        String today = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
        Path file = tempDir.resolve("audit-" + today + ".jsonl");
        Files.writeString(file, """
                {"timestamp":"2026-01-01T00:00:00Z","tool":"write_file","args":"{}","outcome":"allow","reason":null,"approver":"none","durationMs":1}
                """);
        AuditLog log = new AuditLog(tempDir);

        AuditLog.AuditEntry entry = log.readRecent(1).get(0);

        assertEquals("write_file", entry.tool());
        assertNull(entry.metadata());
    }

    @Test
    void readRecentReturnsLastN(@TempDir Path tempDir) {
        AuditLog log = new AuditLog(tempDir);
        for (int i = 0; i < 10; i++) {
            log.record(AuditLog.AuditEntry.allow("write_file", "{\"i\":" + i + "}", i));
        }

        List<AuditLog.AuditEntry> recent = log.readRecent(3);
        assertEquals(3, recent.size());
        assertTrue(recent.get(0).args().contains("\"i\":7"));
        assertTrue(recent.get(2).args().contains("\"i\":9"));
    }

    @Test
    void readRecentReturnsEmptyWhenFileMissing(@TempDir Path tempDir) {
        AuditLog log = new AuditLog(tempDir);
        assertTrue(log.readRecent(5).isEmpty());
    }

    @Test
    void truncatesOversizedArgs(@TempDir Path tempDir) {
        AuditLog log = new AuditLog(tempDir);
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 5000; i++) big.append('x');

        log.record(AuditLog.AuditEntry.allow("write_file", big.toString(), 0));

        AuditLog.AuditEntry entry = log.readRecent(1).get(0);
        assertTrue(entry.args().endsWith("...(truncated)"));
        assertTrue(entry.args().length() < big.length());
    }

    @Test
    void sanitizesSecretsBeforeWriting(@TempDir Path tempDir) {
        AuditLog log = new AuditLog(tempDir);
        log.record(AuditLog.AuditEntry.allow(
                "mcp__remote__tool",
                "{\"Authorization\":\"Bearer real-token\",\"api_key\":\"abc123\",\"password\":\"pw\"}",
                1));

        AuditLog.AuditEntry entry = log.readRecent(1).get(0);
        assertFalse(entry.args().contains("real-token"));
        assertFalse(entry.args().contains("abc123"));
        assertFalse(entry.args().contains("\"pw\""));
        assertTrue(entry.args().contains("***"));
    }

    @Test
    void concurrentWritesDoNotInterleave(@TempDir Path tempDir) throws Exception {
        AuditLog log = new AuditLog(tempDir);
        int threads = 10;
        int perThread = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);

        for (int t = 0; t < threads; t++) {
            int tid = t;
            pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        log.record(AuditLog.AuditEntry.allow(
                                "write_file", "{\"t\":" + tid + ",\"i\":" + i + "}", 0));
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertTrue(done.await(5, TimeUnit.SECONDS));
        pool.shutdown();

        List<AuditLog.AuditEntry> all = log.readRecent(threads * perThread + 10);
        assertEquals(threads * perThread, all.size(), "并发写入不应丢条或损坏 JSON");
        for (AuditLog.AuditEntry entry : all) {
            assertEquals("write_file", entry.tool());
            assertNotNull(entry.args());
        }
    }

    @Test
    void ignoresNullEntry(@TempDir Path tempDir) {
        AuditLog log = new AuditLog(tempDir);
        log.record(null);
        assertTrue(log.readRecent(5).isEmpty());
    }
}
