package com.paicli.agent;

import com.paicli.llm.LlmClient;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Multi-Agent 一次运行共享的成本与时长保险阀。
 *
 * <p>Planner、Worker 和 Reviewer 共用同一个实例，因此并行 Worker 也不能绕过限制。
 * LLM 调用和工具调用在执行前预留；token 在收到 provider usage 后累计，可能比阈值
 * 多出当前这一笔响应，但不会再发起后续调用。</p>
 */
public final class TeamRunBudget {
    static final int DEFAULT_MAX_LLM_CALLS = 80;
    static final long DEFAULT_MAX_TOTAL_TOKENS = 500_000L;
    static final int DEFAULT_MAX_TOOL_CALLS = 80;
    static final long DEFAULT_MAX_ELAPSED_MILLIS = 600_000L;

    private final int maxLlmCalls;
    private final long maxTotalTokens;
    private final int maxToolCalls;
    private final long maxElapsedMillis;
    private final long startedAtNanos = System.nanoTime();
    private final AtomicInteger llmCalls = new AtomicInteger();
    private final AtomicInteger toolCalls = new AtomicInteger();
    private final AtomicLong totalTokens = new AtomicLong();
    private volatile String exhaustedReason;
    private boolean requireUsage;

    public TeamRunBudget(int maxLlmCalls, long maxTotalTokens, int maxToolCalls, long maxElapsedMillis) {
        this.maxLlmCalls = requirePositive(maxLlmCalls, "maxLlmCalls");
        this.maxTotalTokens = requirePositive(maxTotalTokens, "maxTotalTokens");
        this.maxToolCalls = requirePositive(maxToolCalls, "maxToolCalls");
        this.maxElapsedMillis = requirePositive(maxElapsedMillis, "maxElapsedMillis");
    }

    public static TeamRunBudget fromSystemProperties() {
        return new TeamRunBudget(
                readIntProperty("paicli.team.max.llm.calls", DEFAULT_MAX_LLM_CALLS),
                readLongProperty("paicli.team.max.total.tokens", DEFAULT_MAX_TOTAL_TOKENS),
                readIntProperty("paicli.team.max.tool.calls", DEFAULT_MAX_TOOL_CALLS),
                readLongProperty("paicli.team.max.elapsed.ms", DEFAULT_MAX_ELAPSED_MILLIS)
        );
    }

    public synchronized boolean tryReserveLlmCall() {
        return tryReserve(llmCalls, 1, maxLlmCalls,
                "Team LLM 调用次数达到上限（%d / %d）".formatted(maxLlmCalls, maxLlmCalls));
    }

    public synchronized boolean tryReserveToolCalls(int count) {
        if (count <= 0) {
            return checkWithinBudget();
        }
        return tryReserve(toolCalls, count, maxToolCalls,
                "Team 工具调用次数达到上限（%d / %d）".formatted(maxToolCalls, maxToolCalls));
    }

    /** 记录本次 provider 返回的实际 usage；cached token 已包含在 input token 中，不重复累计。 */
    public synchronized boolean recordLlmResponse(LlmClient.ChatResponse response) {
        if (requireUsage && (response == null || response.inputTokens() <= 0 || response.outputTokens() <= 0)) {
            stopForUnknownUsage();
            return false;
        }
        if (response != null) {
            totalTokens.addAndGet((long) Math.max(0, response.inputTokens()) + Math.max(0, response.outputTokens()));
        }
        return checkWithinBudget();
    }

    public synchronized void requireMeteredResponses() {
        requireUsage = true;
    }

    synchronized boolean requiresMeteredResponses() {
        return requireUsage;
    }

    void recordFailedLlmCall() {
        if (requiresMeteredResponses()) stopForUnknownUsage();
    }

    public void stopForUnknownUsage() {
        exhaust("Team 模型用量未知，已停止后续调用");
    }

    public boolean checkWithinBudget() {
        if (exhaustedReason != null) {
            return false;
        }
        if (elapsedMillis() >= maxElapsedMillis) {
            exhaust("Team 运行时长达到上限（%d / %d ms）".formatted(elapsedMillis(), maxElapsedMillis));
            return false;
        }
        long usedTokens = totalTokens.get();
        if (usedTokens >= maxTotalTokens) {
            exhaust("Team 总 token 达到上限（%d / %d）".formatted(usedTokens, maxTotalTokens));
            return false;
        }
        return true;
    }

    public String exhaustedReason() {
        return exhaustedReason;
    }

    private boolean tryReserve(AtomicInteger counter, int count, int max, String reason) {
        if (!checkWithinBudget()) {
            return false;
        }
        while (true) {
            int current = counter.get();
            if ((long) current + count > max) {
                exhaust(reason);
                return false;
            }
            if (counter.compareAndSet(current, current + count)) {
                return true;
            }
        }
    }

    private void exhaust(String reason) {
        if (exhaustedReason == null) {
            synchronized (this) {
                if (exhaustedReason == null) {
                    exhaustedReason = reason;
                }
            }
        }
    }

    private long elapsedMillis() {
        return (System.nanoTime() - startedAtNanos) / 1_000_000L;
    }

    private static int requirePositive(int value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return value;
    }

    private static long requirePositive(long value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return value;
    }

    private static int readIntProperty(String key, int defaultValue) {
        String raw = System.getProperty(key);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            int value = Integer.parseInt(raw.trim());
            return value > 0 ? value : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private static long readLongProperty(String key, long defaultValue) {
        String raw = System.getProperty(key);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            long value = Long.parseLong(raw.trim());
            return value > 0 ? value : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }
}
