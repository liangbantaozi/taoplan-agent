package com.paicli.eval;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvalBudgetTest {
    @Test
    void enforcesSharedLlmToolAndTokenLimits() {
        EvalBudget budget = new EvalBudget(1, 10, 1, 60_000);
        assertEquals(1, budget.maxLlmCalls());
        assertEquals(10, budget.maxTotalTokens());
        assertTrue(budget.reserveLlmCall());
        assertFalse(budget.reserveLlmCall());
        assertEquals(1, budget.llmCalls());

        EvalBudget toolBudget = new EvalBudget(2, 10, 1, 60_000);
        assertTrue(toolBudget.reserveToolCall());
        assertFalse(toolBudget.reserveToolCall());

        EvalBudget tokenBudget = new EvalBudget(2, 10, 2, 60_000);
        assertFalse(tokenBudget.recordTokens(8, 2));
        assertTrue(tokenBudget.exhausted());
    }
}
