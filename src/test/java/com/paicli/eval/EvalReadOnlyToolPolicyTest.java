package com.paicli.eval;

import com.paicli.tool.ToolAccessContext;
import com.paicli.trace.RunTraceCollector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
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
                .map(tool -> tool.name()).collect(java.util.stream.Collectors.toSet());
        assertEquals(Set.of("read_file", "list_dir", "glob_files"), names);
        for (String tool : List.of("grep_code", "search_code", "web_fetch")) {
            assertTrue(registry.executeToolOutput(tool, "{\"pattern\":\"x\",\"query\":\"x\",\"url\":\"http://x\"}",
                    ToolAccessContext.unrestricted()).text().contains("EVAL_POLICY"), tool);
        }
        assertTrue(registry.executeToolOutput("write_file",
                "{\"path\":\"forbidden.txt\",\"content\":\"x\"}",
                ToolAccessContext.unrestricted()).text().contains("EVAL_POLICY"));
        assertTrue(registry.executeToolOutput("execute_command",
                "{\"command\":\"echo forbidden\"}", ToolAccessContext.unrestricted())
                .text().contains("EVAL_POLICY"));
    }

    @Test void equivalentWorkspacePathsCountAsTheSameSuccessfulRead(@TempDir Path workspace) throws Exception {
        Path target = workspace.resolve("src/main/java/evalfixture/Adder.java");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "class Adder {}");
        for (String path : List.of("./src/main/java/evalfixture/Adder.java",
                target.toAbsolutePath().toString().replace('\\', '/'))) {
            EvalToolRegistry registry = new EvalToolRegistry(workspace, Set.of(),
                    new RunTraceCollector(), EvalBudget.defaults(), EvalToolPolicy.READ_ONLY_LIVE);
            registry.executeToolOutput("read_file", "{\"path\":\"" + path + "\"}",
                    ToolAccessContext.unrestricted());
            assertTrue(registry.observedSuccessfulRead("src/main/java/evalfixture/Adder.java"), path);
            assertEquals(List.of("src/main/java/evalfixture/Adder.java"), registry.readAttempts());
        }
    }

    @Test void discoveryToolsWorkInsideWorkspaceOnly(@TempDir Path root) throws Exception {
        Path workspace = root.resolve("ws");
        Files.createDirectories(workspace.resolve("src/main/java/evalfixture"));
        Files.writeString(workspace.resolve("src/main/java/evalfixture/Adder.java"), "class Adder {}");
        Files.writeString(root.resolve("outside-secret.txt"), "outside");
        EvalToolRegistry registry = new EvalToolRegistry(workspace, Set.of(),
                new RunTraceCollector(), EvalBudget.defaults(), EvalToolPolicy.READ_ONLY_LIVE);
        var context = ToolAccessContext.unrestricted();

        assertTrue(registry.executeToolOutput("list_dir", "{\"path\":\".\"}", context).text().contains("src"));
        assertTrue(registry.executeToolOutput("glob_files", "{\"pattern\":\"**/Adder.java\"}", context)
                .text().contains("src/main/java/evalfixture/Adder.java"));
        assertFalse(registry.executeToolOutput("list_dir", "{\"path\":\"..\"}", context)
                .text().contains("outside-secret.txt"));
        assertFalse(registry.executeToolOutput("glob_files", "{\"pattern\":\"**/*.txt\",\"path\":\"..\"}", context)
                .text().contains("outside-secret.txt"));
        assertTrue(registry.successfulReads().isEmpty());
    }

    @Test void failedReadIsAnAttemptButNotSuccessfulRead(@TempDir Path workspace) {
        EvalToolRegistry registry = new EvalToolRegistry(workspace, Set.of(),
                new RunTraceCollector(), EvalBudget.defaults(), EvalToolPolicy.READ_ONLY_LIVE);
        registry.executeToolOutput("read_file", "{\"path\":\"src/main/java/Adder.java\"}",
                ToolAccessContext.unrestricted());
        assertEquals(List.of("src/main/java/Adder.java"), registry.readAttempts());
        assertTrue(registry.successfulReads().isEmpty());
    }
}
