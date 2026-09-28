package com.paicli.eval;

import com.paicli.hitl.HitlToolRegistry;
import com.paicli.trace.RunTraceCollector;

import java.nio.file.Path;
import java.util.Set;

/** Production ToolRegistry/HITL chain bound to one isolated trial workspace. */
public final class EvalToolRegistry extends HitlToolRegistry {
    public EvalToolRegistry(Path workspace, Set<String> approvedWritePaths,
                            RunTraceCollector traceCollector) {
        super(new EvalApprovalHandler(workspace, approvedWritePaths));
        setProjectPath(workspace.toAbsolutePath().normalize().toString());
        setTraceCollector(traceCollector);
    }
}
