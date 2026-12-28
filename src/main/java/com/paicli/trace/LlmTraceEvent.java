package com.paicli.trace;

public record LlmTraceEvent(
        String source,
        String callId,
        int inputTokens,
        int outputTokens,
        int cachedTokens
) {
}
