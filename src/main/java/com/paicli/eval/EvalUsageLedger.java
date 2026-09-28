package com.paicli.eval;

import com.paicli.llm.LlmClient;

import java.util.ArrayList;
import java.util.List;

/** Evaluation-owned usage ledger, independent of production Run Trace coverage. */
public final class EvalUsageLedger {
    private final List<EvalResult.LlmCall> calls = new ArrayList<>();

    public synchronized void record(String source, LlmClient.ChatResponse response) {
        calls.add(new EvalResult.LlmCall(source, "eval-llm-" + (calls.size() + 1),
                response.inputTokens(), response.outputTokens()));
    }

    public synchronized List<EvalResult.LlmCall> calls() { return List.copyOf(calls); }
}
