package com.paicli.trace;

public record PolicyTraceEvent(
        String type,
        String toolName,
        String role,
        String permissionLevel,
        String outcome,
        String reason,
        long latencyMs
) {
}
