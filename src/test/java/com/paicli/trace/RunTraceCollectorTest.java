package com.paicli.trace;

import com.paicli.hitl.ApprovalRequest;
import com.paicli.hitl.ApprovalResult;
import com.paicli.hitl.HitlHandler;
import com.paicli.hitl.HitlToolRegistry;
import com.paicli.plan.ExecutionPlan;
import com.paicli.plan.Task;
import com.paicli.runtime.CancellationContext;
import com.paicli.runtime.CancellationToken;
import com.paicli.tool.ToolAccessContext;
import com.paicli.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunTraceCollectorTest {

    @Test
    void collectorRecordsCoreRunFieldsAndPlanMetrics() {
        ExecutionPlan plan = new ExecutionPlan("plan-trace", "demo");
        plan.addTask(new Task("task_1", "read pom", Task.TaskType.FILE_READ));
        plan.addTask(new Task("task_2", "list src", Task.TaskType.COMMAND));
        plan.addTask(new Task("task_3", "summarize", Task.TaskType.ANALYSIS, List.of("task_1", "task_2")));

        RunTraceCollector collector = new RunTraceCollector();
        collector.startRun("plan", "demo input");
        collector.recordStep("task_1");
        collector.recordLlmCall("plan task", 100, 20, 10);
        collector.recordPlan(plan, plan.validate());
        collector.finishRun(true, null);

        RunTraceSnapshot snapshot = collector.latestSnapshot();

        assertEquals("plan", snapshot.mode());
        assertTrue(snapshot.taskSuccess());
        assertEquals(1, snapshot.stepCount());
        assertEquals(1, snapshot.llmCallCount());
        assertEquals(100, snapshot.inputTokens());
        assertEquals(20, snapshot.outputTokens());
        assertEquals(10, snapshot.cachedTokens());
        assertEquals(1, snapshot.llmEvents().size());
        assertEquals("llm-1", snapshot.llmEvents().get(0).callId());
        assertEquals(Boolean.TRUE, snapshot.planValid());
        assertEquals(3, snapshot.taskCount());
        assertEquals(2, snapshot.dependencyCount());
        assertEquals(1, snapshot.parallelBatchCount());
    }

    @Test
    void markdownReporterRendersRequiredSections() {
        RunTraceCollector collector = new RunTraceCollector();
        collector.startRun("react", "读取 README");
        collector.recordStep("iteration 1");
        collector.recordLlmCall("react", 50, 12, 5);
        collector.recordToolEvent("read_file", null, "read-only", "allow", 7, false);
        collector.recordPolicyEvent("policy", "write_file", "REVIEWER", "write", "deny", "REVIEWER 不允许写入", 1);
        collector.finishRun(false, "reviewer denied");

        String markdown = new TraceMarkdownReporter().render(collector.latestSnapshot());

        assertTrue(markdown.contains("## 运行概要"));
        assertTrue(markdown.contains("task_success"));
        assertTrue(markdown.contains("input_tokens"));
        assertTrue(markdown.contains("## 工具调用摘要"));
        assertTrue(markdown.contains("## HITL / Policy 拦截摘要"));
        assertTrue(markdown.contains("## 建议复盘问题"));
        assertTrue(markdown.contains("不是完整评测平台"));
    }

    @Test
    void toolRegistryRecordsToolAndPolicyEvents(@TempDir Path tempDir) {
        RunTraceCollector collector = new RunTraceCollector();
        ToolRegistry registry = new ToolRegistry();
        registry.setProjectPath(tempDir.toString());
        registry.setTraceCollector(collector);

        collector.startRun("react", "trace tools");
        String readResult = registry.executeTool("list_dir", "{\"path\":\".\"}");
        String denied = registry.executeToolOutput(
                "write_file",
                "{\"path\":\"reviewer.txt\",\"content\":\"x\"}",
                ToolAccessContext.role("REVIEWER")).text();
        collector.finishRun(false, "policy denied");

        RunTraceSnapshot snapshot = collector.latestSnapshot();

        assertTrue(readResult.contains("目录内容") || readResult.contains("目录为空"));
        assertTrue(denied.contains("角色权限拒绝"));
        assertEquals(2, snapshot.toolCallCount());
        assertEquals("list_dir", snapshot.toolEvents().get(0).toolName());
        assertEquals("read-only", snapshot.toolEvents().get(0).permissionLevel());
        assertEquals("allow", snapshot.toolEvents().get(0).outcome());
        assertEquals("policy", snapshot.policyEvents().get(0).type());
        assertEquals("deny", snapshot.policyEvents().get(0).outcome());
        assertEquals("REVIEWER", snapshot.policyEvents().get(0).role());
        assertFalse(Files.exists(tempDir.resolve("reviewer.txt")));
    }

    @Test
    void hitlRegistryRecordsApprovalDecision(@TempDir Path tempDir) {
        RunTraceCollector collector = new RunTraceCollector();
        HitlToolRegistry registry = new HitlToolRegistry(new RejectingHitlHandler());
        registry.setProjectPath(tempDir.toString());
        registry.setTraceCollector(collector);

        collector.startRun("react", "hitl reject");
        String result = registry.executeTool("write_file", "{\"path\":\"blocked.txt\",\"content\":\"x\"}");
        collector.finishRun(false, "hitl denied");

        RunTraceSnapshot snapshot = collector.latestSnapshot();

        assertTrue(result.contains("[HITL]"));
        assertFalse(Files.exists(tempDir.resolve("blocked.txt")));
        assertEquals(1, snapshot.toolCallCount());
        assertEquals("hitl", snapshot.policyEvents().get(0).type());
        assertEquals("deny", snapshot.policyEvents().get(0).outcome());
    }

    @Test
    void batchToolCancellationStillRecordsTraceEvents(@TempDir Path tempDir) {
        RunTraceCollector collector = new RunTraceCollector();
        ToolRegistry registry = new ToolRegistry();
        registry.setProjectPath(tempDir.toString());
        registry.setTraceCollector(collector);

        CancellationToken token = CancellationContext.startRun();
        token.cancel();
        try {
            collector.startRun("react", "cancel batch");
            List<ToolRegistry.ToolExecutionResult> results = registry.executeTools(List.of(
                    new ToolRegistry.ToolInvocation("call_1", "list_dir", "{\"path\":\".\"}"),
                    new ToolRegistry.ToolInvocation("call_2", "read_file", "{\"path\":\"missing.txt\"}")
            ));
            collector.finishRun(false, "cancelled");

            RunTraceSnapshot snapshot = collector.latestSnapshot();

            assertEquals(2, results.size());
            assertEquals(2, snapshot.toolCallCount());
            assertEquals("cancelled", snapshot.toolEvents().get(0).outcome());
            assertEquals("cancelled", snapshot.toolEvents().get(1).outcome());
            assertTrue(snapshot.errors().stream().anyMatch(error -> error.contains("cancelled")));
        } finally {
            CancellationContext.clear(token);
        }
    }

    private static final class RejectingHitlHandler implements HitlHandler {
        @Override
        public ApprovalResult requestApproval(ApprovalRequest request) {
            return ApprovalResult.reject("too risky");
        }

        @Override
        public boolean isEnabled() {
            return true;
        }

        @Override
        public void setEnabled(boolean enabled) {
        }
    }
}
