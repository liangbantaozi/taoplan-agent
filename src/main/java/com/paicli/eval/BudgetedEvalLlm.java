package com.paicli.eval;

import com.paicli.llm.LlmClient;

import java.io.IOException;
import java.util.List;

/** Evaluation-only budget and usage wrapper for a selected live client. */
public final class BudgetedEvalLlm implements LlmClient {
    private final LlmClient delegate;
    private final EvalBudget budget;
    private final EvalUsageLedger ledger;

    public BudgetedEvalLlm(LlmClient delegate, EvalBudget budget, EvalUsageLedger ledger) {
        this.delegate = delegate;
        this.budget = budget;
        this.ledger = ledger;
    }

    @Override public ChatResponse chat(List<Message> messages, List<Tool> tools) throws IOException {
        return call(messages, tools, null);
    }

    @Override public ChatResponse chat(List<Message> messages, List<Tool> tools,
                                       StreamListener listener) throws IOException {
        return call(messages, tools, listener == null ? StreamListener.NO_OP : listener);
    }

    private ChatResponse call(List<Message> messages, List<Tool> tools,
                              StreamListener listener) throws IOException {
        if (!budget.reserveLlmCall()) throw new IOException("[EVAL_BUDGET] " + budget.exhaustedReason());
        ChatResponse response = listener == null
                ? delegate.chat(messages, tools) : delegate.chat(messages, tools, listener);
        budget.recordTokens(response.inputTokens(), response.outputTokens());
        ledger.record(source(messages), messages, response);
        return response;
    }

    private static String source(List<Message> messages) {
        String system = messages == null || messages.isEmpty() ? "" : messages.get(0).content();
        if (system != null && system.contains("Mode: Team Planner")) return "team-planner";
        if (system != null && system.contains("Mode: Team Reviewer")) return "team-reviewer";
        if (system != null && system.contains("Mode: Team Worker")) return "team-worker";
        if (system != null && system.contains("任务规划专家")) return "plan-planner";
        if (system != null && system.contains("Plan-and-Execute")) return "plan-task";
        return "react";
    }

    @Override public String getModelName() { return delegate.getModelName(); }
    @Override public String getProviderName() { return delegate.getProviderName(); }
    @Override public int maxContextWindow() { return delegate.maxContextWindow(); }
    @Override public boolean supportsPromptCaching() { return delegate.supportsPromptCaching(); }
    @Override public boolean supportsTools() { return delegate.supportsTools(); }
    @Override public boolean supportsImageInput() { return delegate.supportsImageInput(); }
    @Override public String promptCacheMode() { return delegate.promptCacheMode(); }
}
