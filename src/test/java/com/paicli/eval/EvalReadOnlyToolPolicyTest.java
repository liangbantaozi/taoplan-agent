package com.paicli.eval;

import com.paicli.tool.ToolAccessContext;
import com.paicli.trace.RunTraceCollector;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Set;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class EvalReadOnlyToolPolicyTest {
    @Test void hidesAndDeniesWriteAndCommandAtExecutionLayer() {
        Path workspace = Path.of("target/eval-stage-2b/readonly-" + UUID.randomUUID()).toAbsolutePath();
        EvalToolRegistry registry = new EvalToolRegistry(workspace, Set.of(),
                new RunTraceCollector(), EvalBudget.defaults(), EvalToolPolicy.READ_ONLY_LIVE);

        var names = registry.getToolDefinitions(ToolAccessContext.unrestricted()).stream()
                .map(tool -> tool.name()).toList();
        assertEquals(List.of("read_file"), names);
        assertTrue(registry.executeToolOutput("write_file",
                "{\"path\":\"forbidden.txt\",\"content\":\"x\"}",
                ToolAccessContext.unrestricted()).text().contains("EVAL_POLICY"));
        assertTrue(registry.executeToolOutput("execute_command",
                "{\"command\":\"echo forbidden\"}", ToolAccessContext.unrestricted())
                .text().contains("EVAL_POLICY"));
    }
}
