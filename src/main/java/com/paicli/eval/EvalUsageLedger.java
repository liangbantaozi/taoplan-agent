package com.paicli.eval;

import com.paicli.llm.LlmClient;

import java.util.ArrayList;
import java.util.List;

/** Evaluation-owned usage ledger, independent of production Run Trace coverage. */
public final class EvalUsageLedger {
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();
    private final List<EvalResult.LlmCall> calls = new ArrayList<>();
    private final List<String> requestTexts = new ArrayList<>();
    private final boolean captureRequests;
    private final List<Exchange> exchanges = new ArrayList<>();
    private CompactionEvidence compaction;

    public record Exchange(String source, List<LlmClient.Message> messages, String response, boolean failed) {}
    public record CompactionEvidence(boolean compacted, List<LlmClient.Message> before,
                                     List<LlmClient.Message> after) {}

    public synchronized void recordFailure(String source, List<LlmClient.Message> messages) {
        calls.add(new EvalResult.LlmCall(source, "eval-llm-" + (calls.size() + 1), 0, 0, 0));
        capture(source, messages, "", true);
    }

    private void capture(String source, List<LlmClient.Message> messages, String response, boolean failed) {
        if (!captureRequests) return;
        var safe = snapshot(messages);
        exchanges.add(new Exchange(source, safe, EvalResult.redact(response), failed));
        requestTexts.add("[" + source + (failed ? ":failed" : "") + "]\n" + safe.stream()
                .map(m -> m.content() == null ? "" : m.content()).collect(java.util.stream.Collectors.joining("\n")));
    }

    public synchronized List<Exchange> exchanges() { return List.copyOf(exchanges); }
    public synchronized CompactionEvidence compaction() { return compaction; }
    public synchronized void recordCompaction(boolean compacted, List<LlmClient.Message> before,
                                               List<LlmClient.Message> after) {
        if (captureRequests) compaction = new CompactionEvidence(compacted, snapshot(before), snapshot(after));
    }

    private static List<LlmClient.Message> snapshot(List<LlmClient.Message> messages) {
        if (messages == null) return List.of();
        return messages.stream().map(message -> {
            com.fasterxml.jackson.databind.JsonNode tree = JSON.valueToTree(message);
            redactStrings(tree);
            return JSON.convertValue(tree, LlmClient.Message.class);
        }).toList();
    }

    private static void redactStrings(com.fasterxml.jackson.databind.JsonNode node) {
        if (node.isObject()) {
            var object = (com.fasterxml.jackson.databind.node.ObjectNode) node;
            var fields = object.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                if (field.getValue().isTextual()) object.put(field.getKey(), EvalResult.redact(field.getValue().asText()));
                else redactStrings(field.getValue());
            }
        } else if (node.isArray()) {
            var array = (com.fasterxml.jackson.databind.node.ArrayNode) node;
            for (int i = 0; i < array.size(); i++) {
                if (array.get(i).isTextual()) array.set(i, com.fasterxml.jackson.databind.node.TextNode.valueOf(EvalResult.redact(array.get(i).asText())));
                else redactStrings(array.get(i));
            }
        }
    }

    public EvalUsageLedger() { this(true); }
    public EvalUsageLedger(boolean captureRequests) { this.captureRequests = captureRequests; }

    public synchronized void record(String source, List<LlmClient.Message> messages,
                                    LlmClient.ChatResponse response) {
        calls.add(new EvalResult.LlmCall(source, "eval-llm-" + (calls.size() + 1),
                response.inputTokens(), response.outputTokens(), response.cachedInputTokens()));
        if (!captureRequests) return;
        capture(source, messages, response.content(), false);
    }

    public synchronized List<EvalResult.LlmCall> calls() { return List.copyOf(calls); }
    public synchronized String requestsText() {
        return captureRequests ? String.join("\n---\n", requestTexts) : "[request capture disabled]";
    }
}
