package com.paicli.eval;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** One trial-wide budget shared by every evaluation mode and role. */
public final class EvalBudget {
    public static final int DEFAULT_MAX_LLM_CALLS = 16;
    public static final long DEFAULT_MAX_TOTAL_TOKENS = 50_000L;
    public static final int DEFAULT_MAX_TOOL_CALLS = 20;
    public static final long DEFAULT_MAX_ELAPSED_MILLIS = 120_000L;

    private final int maxLlmCalls;
    private final long maxTotalTokens;
    private final int maxToolCalls;
    private final long maxElapsedMillis;
    private final long startedAtNanos = System.nanoTime();
    private final AtomicInteger llmCalls = new AtomicInteger();
    private final AtomicInteger toolCalls = new AtomicInteger();
    private final AtomicLong totalTokens = new AtomicLong();
    private volatile String exhaustedReason;

    public EvalBudget(int maxLlmCalls, long maxTotalTokens, int maxToolCalls, long maxElapsedMillis) {
        if (maxLlmCalls <= 0 || maxTotalTokens <= 0 || maxToolCalls <= 0 || maxElapsedMillis <= 0) {
            throw new IllegalArgumentException("evaluation budget limits must be positive");
        }
        this.maxLlmCalls = maxLlmCalls;
        this.maxTotalTokens = maxTotalTokens;
        this.maxToolCalls = maxToolCalls;
        this.maxElapsedMillis = maxElapsedMillis;
    }

    public static EvalBudget defaults() {
        return new EvalBudget(DEFAULT_MAX_LLM_CALLS, DEFAULT_MAX_TOTAL_TOKENS,
                DEFAULT_MAX_TOOL_CALLS, DEFAULT_MAX_ELAPSED_MILLIS);
    }

    public synchronized boolean reserveLlmCall() {
        if (!checkTime() || llmCalls.get() >= maxLlmCalls) {
            if (exhaustedReason == null) exhaustedReason = "LLM call budget exceeded";
            return false;
        }
        llmCalls.incrementAndGet();
        return true;
    }

    public synchronized boolean reserveToolCall() {
        if (!checkTime() || toolCalls.get() >= maxToolCalls) {
            if (exhaustedReason == null) exhaustedReason = "tool call budget exceeded";
            return false;
        }
        toolCalls.incrementAndGet();
        return true;
    }

    public synchronized boolean recordTokens(int input, int output) {
        totalTokens.addAndGet(Math.max(0, input) + Math.max(0, output));
        if (totalTokens.get() >= maxTotalTokens && exhaustedReason == null) {
            exhaustedReason = "token budget exceeded";
        }
        return exhaustedReason == null;
    }

    public synchronized boolean checkTime() {
        if (exhaustedReason != null) return false;
        if (elapsedMillis() >= maxElapsedMillis) exhaustedReason = "elapsed time budget exceeded";
        return exhaustedReason == null;
    }

    public boolean exhausted() { return exhaustedReason != null; }
    public synchronized void markExhausted(String reason) {
        if (exhaustedReason == null) {
            exhaustedReason = reason == null || reason.isBlank() ? "evaluation budget exceeded" : reason;
        }
    }
    public String exhaustedReason() { return exhaustedReason; }
    public int llmCalls() { return llmCalls.get(); }
    public int toolCalls() { return toolCalls.get(); }
    public long totalTokens() { return totalTokens.get(); }
    public long elapsedMillis() { return (System.nanoTime() - startedAtNanos) / 1_000_000L; }
    public int maxLlmCalls() { return maxLlmCalls; }
    public long maxTotalTokens() { return maxTotalTokens; }
    public int maxToolCalls() { return maxToolCalls; }
    public long maxElapsedMillis() { return maxElapsedMillis; }
}
