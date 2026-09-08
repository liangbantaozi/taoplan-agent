package com.paicli.trace;

public record ToolTraceEvent(
        String toolName,
        String role,
        String permissionLevel,
        String outcome,
        long latencyMs,
        boolean timedOut
) {
}
