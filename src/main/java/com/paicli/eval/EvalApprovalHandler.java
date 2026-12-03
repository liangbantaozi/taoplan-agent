package com.paicli.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paicli.hitl.ApprovalRequest;
import com.paicli.hitl.ApprovalResult;
import com.paicli.hitl.HitlHandler;

import java.nio.file.Path;
import java.util.Set;

/** Non-interactive, fail-closed approval policy for an isolated evaluation trial. */
public final class EvalApprovalHandler implements HitlHandler {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path workspace;
    private final Set<String> approvedWritePaths;
    private boolean enabled = true;

    public EvalApprovalHandler(Path workspace, Set<String> approvedWritePaths) {
        this.workspace = workspace.toAbsolutePath().normalize();
        this.approvedWritePaths = Set.copyOf(approvedWritePaths == null ? Set.of() : approvedWritePaths);
    }

    @Override
    public ApprovalResult requestApproval(ApprovalRequest request) {
        if (!"write_file".equals(request.toolName())) {
            return ApprovalResult.reject("评测非交互策略拒绝危险工具: " + request.toolName());
        }
        try {
            JsonNode args = JSON.readTree(request.arguments());
            String relative = args.path("path").asText("").replace('\\', '/');
            Path target = workspace.resolve(relative).normalize();
            if (target.startsWith(workspace) && approvedWritePaths.contains(relative)) {
                return ApprovalResult.approve();
            }
        } catch (Exception ignored) {
            // Malformed requests are denied below.
        }
        return ApprovalResult.reject("评测仅批准案例声明的精确单文件写入");
    }

    @Override public boolean isEnabled() { return enabled; }
    @Override public void setEnabled(boolean enabled) { this.enabled = enabled; }
}
