package com.paicli.trace;

import java.util.List;

public record RunTraceSnapshot(
        String runId,
        String mode,
        String inputPreview,
        String startedAt,
        String endedAt,
        boolean taskSuccess,
        int stepCount,
        int toolCallCount,
        int llmCallCount,
        int inputTokens,
        int outputTokens,
        int cachedTokens,
        long latencyMs,
        String error,
        Boolean planValid,
        int taskCount,
        int dependencyCount,
        int parallelBatchCount,
        List<LlmTraceEvent> llmEvents,
        List<ToolTraceEvent> toolEvents,
        List<PolicyTraceEvent> policyEvents,
        List<String> errors
) {
    public RunTraceSnapshot {
        llmEvents = List.copyOf(llmEvents == null ? List.of() : llmEvents);
        toolEvents = List.copyOf(toolEvents == null ? List.of() : toolEvents);
        policyEvents = List.copyOf(policyEvents == null ? List.of() : policyEvents);
        errors = List.copyOf(errors == null ? List.of() : errors);
    }

    public static RunTraceSnapshot empty() {
        return new RunTraceSnapshot(
                "none",
                "none",
                "",
                "",
                "",
                false,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                "暂无运行记录",
                null,
                0,
                0,
                0,
                List.of(),
                List.of(),
                List.of(),
                List.of("暂无运行记录"));
    }
}
