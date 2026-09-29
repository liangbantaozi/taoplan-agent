package com.paicli.eval;

import com.paicli.llm.LlmClient;

import java.util.ArrayList;
import java.util.List;

/** Evaluation-owned usage ledger, independent of production Run Trace coverage. */
public final class EvalUsageLedger {
    private final List<EvalResult.LlmCall> calls = new ArrayList<>();
    private final List<String> requestTexts = new ArrayList<>();
    private final boolean captureRequests;

    public EvalUsageLedger() { this(true); }
    public EvalUsageLedger(boolean captureRequests) { this.captureRequests = captureRequests; }

    public synchronized void record(String source, List<LlmClient.Message> messages,
                                    LlmClient.ChatResponse response) {
        calls.add(new EvalResult.LlmCall(source, "eval-llm-" + (calls.size() + 1),
                response.inputTokens(), response.outputTokens(), response.cachedInputTokens()));
        if (!captureRequests) return;
        String request = messages == null ? "" : messages.stream()
                .map(message -> message.content() == null ? "" : message.content())
                .reduce("", (left, right) -> left + "\n" + right);
        requestTexts.add("[" + source + "]\n" + EvalResult.redact(request));
    }

    public synchronized List<EvalResult.LlmCall> calls() { return List.copyOf(calls); }
    public synchronized String requestsText() {
        return captureRequests ? String.join("\n---\n", requestTexts) : "[request capture disabled]";
    }
}
