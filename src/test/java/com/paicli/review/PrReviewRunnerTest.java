package com.paicli.review;

import com.paicli.llm.LlmClient;
import com.paicli.tool.ToolRegistry;
import com.paicli.trace.RunTraceCollector;
import com.paicli.trace.RunTraceSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.*;

class PrReviewRunnerTest {

    @Test
    void emptyDiffSkipsLlmCallAndReturnsNotice(@TempDir Path tempDir) throws Exception {
        ToolRegistry registry = new ToolRegistry();
        registry.setProjectPath(tempDir.toString());
        StubLlmClient stub = new StubLlmClient(List.of());

        PrReviewRunner runner = new PrReviewRunner(stub, registry, null, null);
        ReviewDiffBundle empty = new ReviewDiffBundle(
                ReviewOptions.Mode.WORKING_TREE, "本地工作区", List.of(), "", false, 0, List.of());

        PrReviewRunner.RunOutcome outcome = runner.run(ReviewOptions.workingTree(""), empty);

        assertTrue(outcome.emptyDiff());
        assertEquals(0, outcome.llmCalls());
        assertEquals(0, outcome.toolCalls());
        assertEquals(0, stub.calls);
        assertNull(outcome.report());
        assertTrue(outcome.formattedMarkdown().contains("未检测到待审查的有效代码变更"));
    }

    @Test
    void truncatedDiffTriggersReadFileAndProducesAccurateReport(@TempDir Path tempDir) throws Exception {
        Path src = tempDir.resolve("Service.java");
        Files.writeString(src, """
                public class Service {
                    public String greet(String name) {
                        return name.trim();
                    }
                }
                """, StandardCharsets.UTF_8);

        ToolRegistry registry = new ToolRegistry();
        registry.setProjectPath(tempDir.toString());
        RunTraceCollector trace = new RunTraceCollector();
        registry.setTraceCollector(trace);

        LlmClient.ToolCall readCall = new LlmClient.ToolCall(
                "call-1",
                new LlmClient.ToolCall.Function("read_file", "{\"path\":\"Service.java\",\"offset\":1,\"limit\":10}")
        );
        String finalJson = """
                {
                  "verdict": "APPROVE",
                  "summary": "greet 方法未对 name 判空，存在 NPE 风险。",
                  "findings": [
                    {
                      "severity": "HIGH",
                      "category": "bug",
                      "file": "Service.java",
                      "lineRange": "3",
                      "title": "未校验 name 为 null",
                      "detail": "直接调用 name.trim() 会在传入 null 时抛出 NullPointerException",
                      "suggestion": "使用 Objects.requireNonNull 或判空返回默认值"
                    }
                  ],
                  "residualRisks": ["缺少空参数单测"]
                }
                """;

        StubLlmClient stub = new StubLlmClient(List.of(
                new LlmClient.ChatResponse("assistant", "", List.of(readCall), 100, 20),
                new LlmClient.ChatResponse("assistant", finalJson, List.of(), 150, 80)
        ));

        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        PrReviewRunner runner = new PrReviewRunner(stub, registry, null, new PrintStream(sink, true, StandardCharsets.UTF_8));
        ReviewDiffBundle truncatedBundle = new ReviewDiffBundle(
                ReviewOptions.Mode.PATCH_FILE,
                "补丁文件（change.diff）",
                List.of("Service.java"),
                "diff --git a/Service.java b/Service.java\n@@ -1 +1 @@\n+...",
                true,
                70_000,
                List.of()
        );

        PrReviewRunner.RunOutcome outcome = runner.run(ReviewOptions.workingTree("检查空指针"), truncatedBundle);

        assertFalse(outcome.emptyDiff());
        assertEquals(2, outcome.llmCalls());
        assertEquals(1, outcome.toolCalls());
        assertNotNull(outcome.report());
        // HIGH finding must force REQUEST_CHANGES even though model said APPROVE.
        assertEquals(ReviewReport.Verdict.REQUEST_CHANGES, outcome.report().verdict());
        assertEquals("Service.java:3", outcome.report().findings().get(0).location());
        assertTrue(outcome.formattedMarkdown().contains("REQUEST_CHANGES"));
        assertTrue(outcome.formattedMarkdown().contains("Service.java:3"));

        // Verify exposed tools to LLM only contain local read-only built-ins.
        List<String> exposedNames = stub.exposedToolNames.get(0);
        assertTrue(exposedNames.contains("read_file"));
        assertTrue(exposedNames.contains("grep_code"));
        assertFalse(exposedNames.contains("write_file"));
        assertFalse(exposedNames.contains("execute_command"));
        assertFalse(exposedNames.contains("web_search"));
        assertFalse(exposedNames.contains("web_fetch"));
        assertFalse(exposedNames.contains("browser_status"));

        // Verify RunTraceCollector recorded review mode.
        RunTraceSnapshot snapshot = trace.latestSnapshot();
        assertEquals("review", snapshot.mode());
        assertTrue(snapshot.taskSuccess());
        assertEquals(2, snapshot.llmCallCount());
        assertEquals(1, snapshot.toolCallCount());
    }

    @Test
    void blocksWriteCommandAndWebToolsUnderPrReviewerRole(@TempDir Path tempDir) throws Exception {
        String prevAudit = System.getProperty("paicli.audit.dir");
        System.setProperty("paicli.audit.dir", tempDir.resolve("audit").toString());
        try {
            ToolRegistry registry = new ToolRegistry();
            registry.setProjectPath(tempDir.toString());
            RunTraceCollector trace = new RunTraceCollector();
            registry.setTraceCollector(trace);

            List<LlmClient.ToolCall> forbiddenCalls = List.of(
                    new LlmClient.ToolCall("c1", new LlmClient.ToolCall.Function("write_file", "{\"path\":\"hack.txt\",\"content\":\"bad\"}")),
                    new LlmClient.ToolCall("c2", new LlmClient.ToolCall.Function("execute_command", "{\"command\":\"echo hi\"}")),
                    new LlmClient.ToolCall("c3", new LlmClient.ToolCall.Function("web_search", "{\"query\":\"secret\"}"))
            );

            StubLlmClient stub = new StubLlmClient(List.of(
                    new LlmClient.ChatResponse("assistant", "", forbiddenCalls, 50, 20),
                    new LlmClient.ChatResponse("assistant",
                            "{\"verdict\":\"APPROVE\",\"summary\":\"只读审查完成\",\"findings\":[],\"residualRisks\":[]}",
                            List.of(), 60, 30)
            ));

            PrReviewRunner runner = new PrReviewRunner(stub, registry, null, null);
            ReviewDiffBundle bundle = new ReviewDiffBundle(
                    ReviewOptions.Mode.STAGED,
                    "暂存区变更",
                    List.of("App.java"),
                    "diff --git a/App.java b/App.java\n+int x = 1;",
                    false,
                    48,
                    List.of()
            );

            PrReviewRunner.RunOutcome outcome = runner.run(ReviewOptions.staged(""), bundle);

            assertEquals(3, outcome.toolCalls());
            assertFalse(Files.exists(tempDir.resolve("hack.txt")));
            for (ToolRegistry.ToolExecutionResult res : outcome.toolResults()) {
                assertTrue(res.result().contains("角色权限拒绝"), "Expected denial for " + res.name() + ", got: " + res.result());
            }
            RunTraceSnapshot snapshot = trace.latestSnapshot();
            assertEquals(3, snapshot.policyEvents().size());
            assertTrue(snapshot.policyEvents().stream().allMatch(e -> "deny".equals(e.outcome()) && "PR_REVIEWER".equals(e.role())));
        } finally {
            if (prevAudit == null) {
                System.clearProperty("paicli.audit.dir");
            } else {
                System.setProperty("paicli.audit.dir", prevAudit);
            }
        }
    }

    private static final class StubLlmClient implements LlmClient {
        private final Queue<ChatResponse> responses;
        final List<List<String>> exposedToolNames = new ArrayList<>();
        int calls = 0;

        StubLlmClient(List<ChatResponse> responses) {
            this.responses = new ArrayDeque<>(responses);
        }

        @Override
        public ChatResponse chat(List<Message> messages, List<Tool> tools) {
            return chat(messages, tools, StreamListener.NO_OP);
        }

        @Override
        public ChatResponse chat(List<Message> messages, List<Tool> tools, StreamListener listener) {
            calls++;
            exposedToolNames.add(tools == null ? List.of() : tools.stream().map(Tool::name).toList());
            return responses.isEmpty()
                    ? new ChatResponse("assistant", "", List.of(), 0, 0)
                    : responses.poll();
        }

        @Override
        public String getModelName() {
            return "stub-review-model";
        }

        @Override
        public String getProviderName() {
            return "stub";
        }
    }
}
