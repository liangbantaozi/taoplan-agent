package com.paicli.agent;

import com.paicli.llm.LlmClient;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TeamRunBudgetTest {

    @Test
    void shouldRejectCallsBeyondSharedLimit() {
        TeamRunBudget budget = new TeamRunBudget(2, 1_000, 3, 10_000);

        assertTrue(budget.tryReserveLlmCall());
        assertTrue(budget.tryReserveLlmCall());
        assertFalse(budget.tryReserveLlmCall());
        assertTrue(budget.exhaustedReason().contains("LLM 调用次数"));
    }

    @Test
    void shouldStopAfterProviderUsageExceedsTokenLimit() {
        TeamRunBudget budget = new TeamRunBudget(10, 100, 10, 10_000);
        LlmClient.ChatResponse response = new LlmClient.ChatResponse(
                "assistant", "", null, List.of(), 90, 20, 80);

        assertFalse(budget.recordLlmResponse(response));
        assertTrue(budget.exhaustedReason().contains("总 token"));
    }

    @Test
    void shouldReserveToolCallsAtomically() {
        TeamRunBudget budget = new TeamRunBudget(10, 1_000, 3, 10_000);

        assertTrue(budget.tryReserveToolCalls(2));
        assertFalse(budget.tryReserveToolCalls(2));
        assertTrue(budget.exhaustedReason().contains("工具调用次数"));
    }
}
