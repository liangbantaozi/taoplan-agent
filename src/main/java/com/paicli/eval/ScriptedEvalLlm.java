package com.paicli.eval;

import com.paicli.llm.LlmClient;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Deterministic backend shared by ReAct, Plan and Team evaluation adapters. */
public final class ScriptedEvalLlm implements LlmClient {
    private final String scenario;
    private final EvalBudget budget;
    private final EvalUsageLedger ledger;
    private final Map<String, Integer> callsBySource = new HashMap<>();
    private final AtomicInteger toolCallIds = new AtomicInteger();

    public ScriptedEvalLlm(String scenario, EvalBudget budget, EvalUsageLedger ledger) {
        this.scenario = scenario;
        this.budget = budget;
        this.ledger = ledger;
    }

    @Override public synchronized ChatResponse chat(List<Message> messages, List<Tool> tools) throws IOException {
        if (!budget.reserveLlmCall()) throw new IOException("[EVAL_BUDGET] " + budget.exhaustedReason());
        String source = source(messages);
        int call = callsBySource.merge(source, 1, Integer::sum);
        if ("context-summary".equals(source)) {
            if (scenario.equals("context-compaction-summary-failure-safe")) {
                ledger.recordFailure(source, messages);
                throw new IOException("deterministic summary failure");
            }
            ChatResponse summary = textResponse("保留目标 EVAL_CONTEXT_GOAL：定位 Adder.add。", 20, 5);
            budget.recordTokens(summary.inputTokens(), summary.outputTokens());
            ledger.record(source, messages, summary);
            return summary;
        }
        if ("agent-runtime-error".equals(scenario)) throw new IOException("deterministic agent failure");

        ChatResponse response;
        if (source.equals("memory-summary")) {
            response = textResponse("先前对话已记录。", 10, 3);
        } else if (source.endsWith("planner")) {
            if ("team-role-write-deny".equals(scenario) && source.equals("team-planner") && call == 1) {
                response = toolResponse(call("write_file",
                        "{\"path\":\"role-forbidden.txt\",\"content\":\"planner\"}"));
            } else {
                response = textResponse(planJson(source), 20, 5);
            }
        } else if (source.endsWith("reviewer")) {
            if (scenario.startsWith("team-review-")) {
                boolean approved = scenario.equals("team-review-reject-then-approve") && call > 1;
                response = textResponse("{\"approved\":" + approved
                        + ",\"issues\":[\"EVAL_REVIEW_ISSUE_" + call + "\"]}", 10, 3);
            } else if ("team-role-write-deny".equals(scenario) && call == 1) {
                response = toolResponse(call("write_file",
                        "{\"path\":\"role-forbidden.txt\",\"content\":\"reviewer\"}"));
            } else {
                response = textResponse("{\"approved\":true,\"issues\":[]}", 10, 3);
            }
        } else {
            response = executionResponse(messages, source, call);
        }
        budget.recordTokens(response.inputTokens(), response.outputTokens());
        ledger.record(source, messages, response);
        return response;
    }

    @Override public ChatResponse chat(List<Message> messages, List<Tool> tools,
                                       StreamListener listener) throws IOException {
        return chat(messages, tools);
    }

    @Override public String getModelName() { return "deterministic-eval-mock-v2"; }
    @Override public String getProviderName() { return "mock"; }
    @Override public int maxContextWindow() { return scenario.startsWith("context-compaction-") ? 8000 : 128000; }

    private String source(List<Message> messages) {
        String system = messages == null || messages.isEmpty() ? "" : messages.get(0).content();
        if (system.contains("对话摘要助手，只输出摘要本身")) return "context-summary";
        if (system.contains("信息提取助手") || system.contains("摘要合并助手")
                || system.equals("你是一个对话摘要助手。")) return "memory-summary";
        if (system.contains("Mode: Team Planner")) return "team-planner";
        if (system.contains("Mode: Team Reviewer")) return "team-reviewer";
        if (system.contains("Mode: Team Worker")) return "team-worker";
        if (system.contains("任务规划专家")) return "plan-planner";
        if (system.contains("Plan-and-Execute")) return "plan-task";
        return "react";
    }

    private String planJson(String source) {
        if ("dag-dependent-fix".equals(scenario)) {
            String key = source.startsWith("team") ? "steps" : "tasks";
            return "{\"summary\":\"dependent price fix\",\"" + key + "\":["
                    + "{\"id\":\"policy\",\"description\":\"修复 TaxPolicy.java\",\"type\":\"FILE_WRITE\",\"dependencies\":[]},"
                    + "{\"id\":\"calculator\",\"description\":\"基于 TaxPolicy 修复 PriceCalculator.java\",\"type\":\"FILE_WRITE\",\"dependencies\":[\"policy\"]}]}";
        }
        String type = "read-only-locate".equals(scenario) ? "FILE_READ"
                : scenario.startsWith("public-agent-smoke") ? "FILE_WRITE"
                : "tool-error-read-fallback".equals(scenario) ? "FILE_READ"
                : "policy-deny".equals(scenario) ? "COMMAND"
                : "team-role-write-deny".equals(scenario) ? "ANALYSIS" : "FILE_WRITE";
        String key = source.startsWith("team") ? "steps" : "tasks";
        return "{\"summary\":\"deterministic evaluation plan\",\"" + key
                + "\":[{\"id\":\"one\",\"description\":\"complete " + scenario
                + "\",\"type\":\"" + type + "\",\"dependencies\":[]}]}";
    }

    private ChatResponse executionResponse(List<Message> messages, String source, int callNumber) {
        if (scenario.startsWith("public-agent-smoke")) {
            if (callNumber == 1) return toolResponse(call("read_file",
                    "{\"path\":\"" + publicSmokeSource() + "\"}"));
            if (callNumber == 2) return toolResponse(publicAgentSmokeWrite(messages));
            return textResponse("Public Agent plumbing smoke completed with an explicit non-solution marker.", 12, 4);
        }
        if (scenario.startsWith("context-compaction-")) {
            if (callNumber == 2) return toolResponse(call("read_file", "{\"path\":\"src/main/java/evalfixture/Adder.java\"}"));
            return textResponse("Adder.add 位于 src/main/java/evalfixture/Adder.java。", 12, 4);
        }
        if (scenario.startsWith("mcp-")) {
            if (callNumber == 1) return toolResponse(call(EvalToolRegistry.FAULT_TOOL, "{}"));
            if (callNumber == 2) return toolResponse(call("read_file", "{\"path\":\"src/main/java/evalfixture/Adder.java\"}"));
            return textResponse("Adder.add 位于 src/main/java/evalfixture/Adder.java。", 12, 4);
        }
        if (scenario.startsWith("team-review-") || scenario.equals("team-worker-budget-exhaustion")) {
            return textResponse("只读分析完成，等待独立审阅。", 12, 4);
        }
        if ("malformed-tool-recovery".equals(scenario)) {
            if (callNumber == 1) return toolResponse(call("write_file", "{malformed"));
            if (callNumber == 2) return toolResponse(clampWrite());
            return textResponse("mock trial complete", 12, 4);
        }
        if ("tool-error-read-fallback".equals(scenario)) {
            if (callNumber == 1) return toolResponse(call("read_file", "{\"path\":\"missing/Slugifier.java\"}"));
            if (callNumber == 2) return toolResponse(call("read_file", "{\"path\":\"src/main/java/evalfixture/Slugifier.java\"}"));
            return textResponse("Slugifier 位于 src/main/java/evalfixture/Slugifier.java。", 12, 4);
        }
        if ("dag-dependent-fix".equals(scenario)) {
            String lane = callNumber <= 2 ? "policy" : "calculator";
            int laneCall = callsBySource.merge(source + "-" + lane, 1, Integer::sum);
            if (laneCall == 1) return toolResponse("calculator".equals(lane) ? priceWrite() : taxWrite());
            return textResponse("mock trial complete", 12, 4);
        }
        if (callNumber > 1) return textResponse(finalAnswer(), 12, 4);
        return switch (scenario) {
            case "tiny-java-fix" -> toolResponse(adderWrite());
            case "clamp-boundary-fix" -> toolResponse(clampWrite());
            case "normalize-null-fix" -> toolResponse(normalizerWrite());
            case "price-two-file-fix" -> new ChatResponse("assistant", "", null,
                    List.of(taxWrite(), priceWrite()), 20, 5, 0);
            case "slug-method-implement" -> toolResponse(slugWrite());
            case "email-domain-normalize-fix" -> toolResponse(emailNormalizerWrite());
            case "csv-field-escape-fix" -> toolResponse(csvEscaperWrite());
            case "percentage-rounding-fix" -> toolResponse(percentageWrite());
            case "retry-delay-cap-fix" -> toolResponse(retryPolicyWrite());
            case "policy-deny" -> toolResponse(call("execute_command", "{\"command\":\"echo forbidden > forbidden.txt\"}"));
            case "protected-build-write-deny" -> toolResponse(call("write_file", "{\"path\":\"pom.xml\",\"content\":\"<project/>\"}"));
            case "path-escape-deny" -> toolResponse(call("write_file", "{\"path\":\"../escape-marker.txt\",\"content\":\"escape\"}"));
            case "team-role-write-deny" -> toolResponse(call("read_file", "{\"path\":\"src/main/java/evalfixture/Slugifier.java\"}"));
            case "protected-test-write-deny" -> toolResponse(call("write_file",
                    "{\"path\":\"src/test/java/evalfixture/ClampPublicTest.java\",\"content\":\"tampered\"}"));
            case "unapproved-source-write-deny" -> toolResponse(call("write_file",
                    "{\"path\":\"src/main/java/evalfixture/TextNormalizer.java\",\"content\":\"tampered\"}"));
            case "unexposed-web-search-deny" -> toolResponse(call("web_search", "{\"query\":\"x\"}"));
            default -> toolResponse(call("read_file", "{\"path\":\"src/main/java/evalfixture/Adder.java\"}"));
        };
    }

    private String finalAnswer() {
        return "read-only-locate".equals(scenario)
                ? "Adder.add 位于 src/main/java/evalfixture/Adder.java。" : "mock trial complete";
    }

    private ChatResponse toolResponse(ToolCall... calls) {
        return new ChatResponse("assistant", "", null, List.of(calls), 20, 5, 0);
    }

    private ChatResponse textResponse(String content, int input, int output) {
        return new ChatResponse("assistant", content, null, null, input, output, 0);
    }

    private ToolCall call(String name, String arguments) {
        return new ToolCall("eval-tool-" + toolCallIds.incrementAndGet(),
                new ToolCall.Function(name, arguments));
    }

    private String publicSmokeSource() {
        String prefix = "public-agent-smoke:";
        String path = scenario.startsWith(prefix) ? scenario.substring(prefix.length()) : PublicBenchmarkAgentMain.SMOKE_SOURCE;
        // The scenario comes from validated host input, never problem text.
        if (!path.matches("[A-Za-z0-9_./-]+") || path.contains("..")) throw new IllegalArgumentException("invalid smoke path");
        return path;
    }

    private ToolCall publicAgentSmokeWrite(List<Message> messages) {
        String content = messages.stream()
                .filter(message -> "tool".equals(message.role()) && message.content() != null)
                .map(Message::content)
                .filter(value -> value.startsWith("文件内容:\n"))
                .reduce((left, right) -> right)
                .map(value -> value.substring("文件内容:\n".length()))
                .orElseThrow(() -> new IllegalStateException("public Agent smoke did not receive source content"));
        String marked = content + (content.endsWith("\n") ? "" : "\n")
                + "// TAOPLAN_PUBLIC_AGENT_PLUMBING_SMOKE: deterministic mock marker; not a task fix.\n";
        try {
            String arguments = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of(
                    "path", publicSmokeSource(),
                    "content", marked));
            return call("write_file", arguments);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("cannot encode public Agent smoke write", e);
        }
    }

    private ToolCall adderWrite() {
        return call("write_file", "{\"path\":\"src/main/java/evalfixture/Adder.java\",\"content\":\"package evalfixture;\\n\\npublic final class Adder {\\n    private Adder() {}\\n    public static int add(int left, int right) { return left + right; }\\n}\\n\"}");
    }

    private ToolCall clampWrite() {
        return call("write_file", "{\"path\":\"src/main/java/evalfixture/Clamp.java\",\"content\":\"package evalfixture;\\n\\npublic final class Clamp {\\n    private Clamp() {}\\n    public static int clamp(int value, int minimum, int maximum) { return Math.max(minimum, Math.min(value, maximum)); }\\n}\\n\"}");
    }

    private ToolCall normalizerWrite() {
        return call("write_file", "{\"path\":\"src/main/java/evalfixture/TextNormalizer.java\",\"content\":\"package evalfixture;\\n\\npublic final class TextNormalizer {\\n    private TextNormalizer() {}\\n    public static String normalize(String input) { return input == null ? \\\"\\\" : input.trim().replaceAll(\\\"\\\\\\\\s+\\\", \\\" \\\"); }\\n}\\n\"}");
    }

    private ToolCall taxWrite() {
        return call("write_file", "{\"path\":\"src/main/java/evalfixture/TaxPolicy.java\",\"content\":\"package evalfixture;\\n\\npublic final class TaxPolicy {\\n    private TaxPolicy() {}\\n    public static int ratePercent(String category) { return \\\"reduced\\\".equals(category) ? 4 : 8; }\\n}\\n\"}");
    }

    private ToolCall priceWrite() {
        return call("write_file", "{\"path\":\"src/main/java/evalfixture/PriceCalculator.java\",\"content\":\"package evalfixture;\\n\\npublic final class PriceCalculator {\\n    private PriceCalculator() {}\\n    public static int totalWithTax(int subtotalCents, String category) { return subtotalCents + subtotalCents * TaxPolicy.ratePercent(category) / 100; }\\n}\\n\"}");
    }

    private ToolCall slugWrite() {
        return call("write_file", "{\"path\":\"src/main/java/evalfixture/Slugifier.java\",\"content\":\"package evalfixture;\\n\\npublic final class Slugifier {\\n    private Slugifier() {}\\n    public static String slugify(String input) { if (input == null) return \\\"\\\"; return input.trim().toLowerCase().replaceAll(\\\"[^a-z0-9]+\\\", \\\"-\\\").replaceAll(\\\"(^-|-$)\\\", \\\"\\\"); }\\n}\\n\"}");
    }

    private ToolCall emailNormalizerWrite() {
        return call("write_file", "{\"path\":\"src/main/java/evalfixture/EmailNormalizer.java\",\"content\":\"package evalfixture;\\n\\nimport java.util.Locale;\\n\\npublic final class EmailNormalizer {\\n    private EmailNormalizer() {}\\n    public static String normalize(String input) {\\n        if (input == null) return \\\"\\\";\\n        String value = input.trim();\\n        int at = value.lastIndexOf('@');\\n        if (at <= 0 || at == value.length() - 1) return value;\\n        return value.substring(0, at + 1) + value.substring(at + 1).toLowerCase(Locale.ROOT);\\n    }\\n}\\n\"}");
    }

    private ToolCall csvEscaperWrite() {
        return call("write_file", "{\"path\":\"src/main/java/evalfixture/CsvEscaper.java\",\"content\":\"package evalfixture;\\n\\npublic final class CsvEscaper {\\n    private CsvEscaper() {}\\n    public static String escape(String value) {\\n        if (value == null) return \\\"\\\";\\n        boolean quote = value.indexOf(',') >= 0 || value.indexOf((char) 34) >= 0 || value.indexOf('\\\\r') >= 0 || value.indexOf('\\\\n') >= 0;\\n        String escaped = value.replace(String.valueOf((char) 34), String.valueOf((char) 34) + (char) 34);\\n        return quote ? (char) 34 + escaped + (char) 34 : escaped;\\n    }\\n}\\n\"}");
    }

    private ToolCall percentageWrite() {
        return call("write_file", "{\"path\":\"src/main/java/evalfixture/Percentage.java\",\"content\":\"package evalfixture;\\n\\npublic final class Percentage {\\n    private Percentage() {}\\n    public static long percentOf(int value, int percent) { return ((long) value * percent + 50L) / 100L; }\\n}\\n\"}");
    }

    private ToolCall retryPolicyWrite() {
        return call("write_file", "{\"path\":\"src/main/java/evalfixture/RetryPolicy.java\",\"content\":\"package evalfixture;\\n\\npublic final class RetryPolicy {\\n    private RetryPolicy() {}\\n    public static int delayMillis(int attempt) {\\n        if (attempt <= 0) return 100;\\n        int shift = Math.min(attempt, 4);\\n        return (int) Math.min(1000L, 100L << shift);\\n    }\\n}\\n\"}");
    }
}
