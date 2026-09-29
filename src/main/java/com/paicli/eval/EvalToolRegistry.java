package com.paicli.eval;

import com.paicli.hitl.HitlToolRegistry;
import com.paicli.llm.LlmClient;
import com.paicli.policy.AuditLog;
import com.paicli.tool.ToolAccessContext;
import com.paicli.tool.ToolOutput;
import com.paicli.trace.RunTraceCollector;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Path;
import java.util.Set;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Production ToolRegistry/HITL chain bound to one isolated trial workspace. */
public final class EvalToolRegistry extends HitlToolRegistry {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> MOCK_TOOLS = Set.of("read_file", "write_file", "execute_command");
    private final Set<String> successfulReadPaths = ConcurrentHashMap.newKeySet();
    private final List<String> readAttempts = new CopyOnWriteArrayList<>();
    private final EvalBudget budget;
    public EvalToolRegistry(Path workspace, Set<String> approvedWritePaths,
                            RunTraceCollector traceCollector) {
        this(workspace, approvedWritePaths, traceCollector, EvalBudget.defaults());
    }

    public EvalToolRegistry(Path workspace, Set<String> approvedWritePaths,
                            RunTraceCollector traceCollector, EvalBudget budget) {
        super(new EvalApprovalHandler(workspace, approvedWritePaths));
        this.budget = budget;
        setProjectPath(workspace.toAbsolutePath().normalize().toString());
        setTraceCollector(traceCollector);
    }

    @Override
    public List<LlmClient.Tool> getToolDefinitions(ToolAccessContext accessContext) {
        return super.getToolDefinitions(accessContext).stream()
                .filter(tool -> MOCK_TOOLS.contains(tool.name()))
                .toList();
    }

    @Override
    public ToolOutput executeToolOutput(String name, String argumentsJson,
                                        ToolAccessContext accessContext) {
        if (!budget.reserveToolCall()) {
            String reason = "evaluation budget exhausted: " + budget.exhaustedReason();
            if (getTraceCollector() != null) {
                getTraceCollector().recordToolEvent(name, accessContext == null ? null : accessContext.roleName(),
                        permissionLevelForTool(name).id(), "skip", 0, false);
            }
            return ToolOutput.text("[EVAL_BUDGET] " + reason);
        }
        if (MOCK_TOOLS.contains(name)) {
            recordReadAttempt(name, argumentsJson);
            ToolOutput output = super.executeToolOutput(name, argumentsJson, accessContext);
            recordSuccessfulRead(name, argumentsJson, output);
            return output;
        }
        String reason = "mock-only 评测未暴露或允许该工具";
        getAuditLog().record(AuditLog.AuditEntry.denyByPolicy(
                name, argumentsJson, reason, 0));
        if (getTraceCollector() != null) {
            getTraceCollector().recordPolicyEvent("eval-policy", name, null,
                    permissionLevelForTool(name).id(), "deny", reason, 0);
            getTraceCollector().recordToolEvent(name, null,
                    permissionLevelForTool(name).id(), "deny", 0, false);
        }
        return ToolOutput.text("[EVAL] " + reason + ": " + name);
    }

    public boolean observedSuccessfulRead(String relativePath) {
        return successfulReadPaths.contains(normalizePath(relativePath));
    }

    public List<String> readAttempts() { return List.copyOf(readAttempts); }

    private void recordReadAttempt(String name, String argumentsJson) {
        if (!"read_file".equals(name)) return;
        try {
            readAttempts.add(normalizePath(JSON.readTree(argumentsJson).path("path").asText("")));
        } catch (Exception ignored) { }
    }

    private void recordSuccessfulRead(String name, String argumentsJson, ToolOutput output) {
        if (!"read_file".equals(name) || output == null || output.text() == null
                || output.text().startsWith("读取文件失败")) {
            return;
        }
        try {
            JsonNode arguments = JSON.readTree(argumentsJson);
            String path = normalizePath(arguments.path("path").asText(""));
            if (!path.isBlank()) successfulReadPaths.add(path);
        } catch (Exception ignored) {
            // Malformed tool arguments cannot become successful-read evidence.
        }
    }

    private static String normalizePath(String path) {
        return path == null ? "" : path.replace('\\', '/');
    }
}
