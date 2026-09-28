package com.paicli.eval;

import com.paicli.hitl.HitlToolRegistry;
import com.paicli.llm.LlmClient;
import com.paicli.policy.AuditLog;
import com.paicli.tool.ToolAccessContext;
import com.paicli.tool.ToolOutput;
import com.paicli.trace.RunTraceCollector;

import java.nio.file.Path;
import java.util.Set;
import java.util.List;

/** Production ToolRegistry/HITL chain bound to one isolated trial workspace. */
public final class EvalToolRegistry extends HitlToolRegistry {
    private static final Set<String> MOCK_TOOLS = Set.of("read_file", "write_file", "execute_command");
    public EvalToolRegistry(Path workspace, Set<String> approvedWritePaths,
                            RunTraceCollector traceCollector) {
        super(new EvalApprovalHandler(workspace, approvedWritePaths));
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
        if (MOCK_TOOLS.contains(name)) {
            return super.executeToolOutput(name, argumentsJson, accessContext);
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
}
