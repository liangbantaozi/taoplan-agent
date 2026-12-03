package com.paicli.eval;

import com.paicli.llm.LlmClient;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BudgetedEvalLlmTest {
    @Test void recordsUsageWithoutCapturingRequestsAndStopsFurtherCalls() throws Exception {
        EvalBudget budget = new EvalBudget(1, 100, 2, 60_000);
        EvalUsageLedger ledger = new EvalUsageLedger(false);
        BudgetedEvalLlm llm = new BudgetedEvalLlm(new FakeLlm(), budget, ledger);

        llm.chat(List.of(LlmClient.Message.system("secret prompt")), List.of());

        assertEquals(1, ledger.calls().size());
        assertEquals(2, ledger.calls().get(0).cachedInputTokens());
        assertEquals("[request capture disabled]", ledger.requestsText());
        assertThrows(IOException.class,
                () -> llm.chat(List.of(LlmClient.Message.user("again")), List.of()));
    }

    private static final class FakeLlm implements LlmClient {
        @Override public ChatResponse chat(List<Message> messages, List<Tool> tools) {
            return new ChatResponse("assistant", "ok", null, null, 7, 3, 2);
        }
        @Override public ChatResponse chat(List<Message> messages, List<Tool> tools,
                                           StreamListener listener) { return chat(messages, tools); }
        @Override public String getModelName() { return "fake-model"; }
        @Override public String getProviderName() { return "fake"; }
    }
}
