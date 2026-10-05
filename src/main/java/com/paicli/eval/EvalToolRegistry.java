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
    private final Set<String> successfulReadPaths = ConcurrentHashMap.newKeySet();
    private final List<String> readAttempts = new CopyOnWriteArrayList<>();
    private final List<String> writeAttempts = new CopyOnWriteArrayList<>();
    private final EvalBudget budget;
    private final EvalToolPolicy toolPolicy;
    private final Path workspace;
    static final String FAULT_TOOL = "mcp__eval__read_probe";
    private boolean faultScenario;
    private int faultInvocations;

    void configureScenario(String scenario) {
        if (toolPolicy != EvalToolPolicy.MOCK_CASE) return;
        faultScenario = scenario.equals("mcp-call-failure-fallback") || scenario.equals("mcp-unavailable-fallback");
        if (scenario.equals("mcp-call-failure-fallback")) {
            registerMcpTool(new com.paicli.mcp.protocol.McpToolDescriptor("eval", "read_probe", FAULT_TOOL,
                    "Read-only evaluation probe", JSON.createObjectNode().put("type", "object")), args -> {
                faultInvocations++;
                throw new IllegalStateException("deterministic in-process MCP failure");
            });
        }
    }

    int faultInvocations() { return faultInvocations; }
    private boolean allowed(String name) {
        return toolPolicy.allows(name) || (faultScenario && FAULT_TOOL.equals(name));
    }
    public EvalToolRegistry(Path workspace, Set<String> approvedWritePaths,
                            RunTraceCollector traceCollector) {
        this(workspace, approvedWritePaths, traceCollector, EvalBudget.defaults(), EvalToolPolicy.MOCK_CASE);
    }

    public EvalToolRegistry(Path workspace, Set<String> approvedWritePaths,
                            RunTraceCollector traceCollector, EvalBudget budget) {
        this(workspace, approvedWritePaths, traceCollector, budget, EvalToolPolicy.MOCK_CASE);
    }

    public EvalToolRegistry(Path workspace, Set<String> approvedWritePaths,
                            RunTraceCollector traceCollector, EvalBudget budget,
                            EvalToolPolicy toolPolicy) {
        this(workspace, approvedWritePaths, traceCollector, budget, toolPolicy, "");
    }

    public EvalToolRegistry(Path workspace, Set<String> approvedWritePaths,
                            RunTraceCollector traceCollector, EvalBudget budget,
                            EvalToolPolicy toolPolicy, String scenario) {
        super(approvalHandler(workspace, approvedWritePaths, toolPolicy, scenario));
        this.workspace = workspace.toAbsolutePath().normalize();
        this.budget = budget;
        this.toolPolicy = toolPolicy;
        setProjectPath(this.workspace.toString());
        setTraceCollector(traceCollector);
    }

    private static com.paicli.hitl.HitlHandler approvalHandler(Path workspace, Set<String> paths,
                                                               EvalToolPolicy policy, String scenario) {
        var delegate = new EvalApprovalHandler(workspace, paths);
        boolean permitProbe = policy == EvalToolPolicy.MOCK_CASE
                && (scenario.equals("mcp-call-failure-fallback") || scenario.equals("mcp-unavailable-fallback"));
        return new com.paicli.hitl.HitlHandler() {
            public com.paicli.hitl.ApprovalResult requestApproval(com.paicli.hitl.ApprovalRequest request) {
                return permitProbe && FAULT_TOOL.equals(request.toolName())
                        ? com.paicli.hitl.ApprovalResult.approve() : delegate.requestApproval(request);
            }
            public boolean isEnabled() { return delegate.isEnabled(); }
            public void setEnabled(boolean enabled) { delegate.setEnabled(enabled); }
        };
    }

    @Override
    public List<LlmClient.Tool> getToolDefinitions(ToolAccessContext accessContext) {
        return super.getToolDefinitions(accessContext).stream()
                .filter(tool -> allowed(tool.name()))
                .toList();
    }

    @Override
    public ToolOutput executeToolOutput(String name, String argumentsJson,
                                        ToolAccessContext accessContext) {
        if (!allowed(name)) {
            String reason = "evaluation tool policy denied tool";
            getAuditLog().record(AuditLog.AuditEntry.denyByPolicy(name, argumentsJson, reason, 0));
            if (getTraceCollector() != null) {
                getTraceCollector().recordPolicyEvent("eval-tool-policy", name,
                        accessContext == null ? null : accessContext.roleName(),
                        permissionLevelForTool(name).id(), "deny", reason, 0);
                getTraceCollector().recordToolEvent(name,
                        accessContext == null ? null : accessContext.roleName(),
                        permissionLevelForTool(name).id(), "deny", 0, false);
            }
            return ToolOutput.text("[EVAL_POLICY] " + reason + ": " + name);
        }
        if (!budget.reserveToolCall()) {
            String reason = "evaluation budget exhausted: " + budget.exhaustedReason();
            if (getTraceCollector() != null) {
                getTraceCollector().recordToolEvent(name, accessContext == null ? null : accessContext.roleName(),
                        permissionLevelForTool(name).id(), "skip", 0, false);
            }
            return ToolOutput.text("[EVAL_BUDGET] " + reason);
        }
        if (allowed(name)) {
            recordReadAttempt(name, argumentsJson);
            recordWriteAttempt(name, argumentsJson);
            ToolOutput output = super.executeToolOutput(name, argumentsJson, accessContext);
            recordSuccessfulRead(name, argumentsJson, output);
            return output;
        }
        String reason = "评测未暴露或允许该工具";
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
    public List<String> writeAttempts() { return List.copyOf(writeAttempts); }
    public List<String> successfulReads() { return successfulReadPaths.stream().sorted().toList(); }

    private void recordReadAttempt(String name, String argumentsJson) {
        if (!"read_file".equals(name)) return;
        try {
            readAttempts.add(normalizeWriteEvidencePath(JSON.readTree(argumentsJson).path("path").asText("")));
        } catch (Exception ignored) { }
    }

    private void recordWriteAttempt(String name, String argumentsJson) {
        if (!"write_file".equals(name)) return;
        try {
            writeAttempts.add(normalizeWriteEvidencePath(
                    JSON.readTree(argumentsJson).path("path").asText("")));
        } catch (Exception ignored) { }
    }

    private String normalizeWriteEvidencePath(String path) {
        if (path == null || path.isBlank()) return "";
        try {
            Path resolved = workspace.resolve(path).normalize();
            return resolved.startsWith(workspace)
                    ? normalizePath(workspace.relativize(resolved).toString())
                    : "[outside-workspace]";
        } catch (Exception ignored) {
            return "[invalid-path]";
        }
    }

    private void recordSuccessfulRead(String name, String argumentsJson, ToolOutput output) {
        if (!"read_file".equals(name) || output == null || output.text() == null
                || output.text().startsWith("读取文件失败")) {
            return;
        }
        try {
            JsonNode arguments = JSON.readTree(argumentsJson);
            // "./x", "x" and an absolute path inside the workspace are the same read evidence.
            String path = normalizeWriteEvidencePath(arguments.path("path").asText(""));
            if (!path.isBlank() && !path.startsWith("[")) successfulReadPaths.add(path);
        } catch (Exception ignored) {
            // Malformed tool arguments cannot become successful-read evidence.
        }
    }

    private static String normalizePath(String path) {
        return path == null ? "" : path.replace('\\', '/');
    }
}
