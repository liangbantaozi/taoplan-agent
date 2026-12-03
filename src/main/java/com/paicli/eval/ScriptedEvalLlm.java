package com.paicli.eval;

import com.paicli.llm.LlmClient;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Deterministic backend shared by ReAct, Plan and Team evaluation adapters. */
public final class ScriptedEvalLlm implements LlmClient {
    static final String COVERAGE_SCENARIO = "coverage-script";
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();
    private final String scenario;
    private final EvalBudget budget;
    private final EvalUsageLedger ledger;
    private final Map<String, Integer> callsBySource = new HashMap<>();
    private final AtomicInteger toolCallIds = new AtomicInteger();
    private final List<List<ScriptTool>> script;

    private record ScriptTool(String name, com.fasterxml.jackson.databind.JsonNode arguments) {}

    public ScriptedEvalLlm(String scenario, EvalBudget budget, EvalUsageLedger ledger) {
        this(scenario, budget, ledger, List.of());
    }

    private ScriptedEvalLlm(String scenario, EvalBudget budget, EvalUsageLedger ledger, List<List<ScriptTool>> script) {
        this.scenario = scenario;
        this.budget = budget;
        this.ledger = ledger;
        this.script = script;
    }

    static ScriptedEvalLlm forCase(EvalCase evalCase, Path repository, EvalBudget budget,
                                   EvalUsageLedger ledger) throws IOException {
        if (!COVERAGE_SCENARIO.equals(evalCase.mockScenario())) {
            return new ScriptedEvalLlm(evalCase.mockScenario(), budget, ledger);
        }
        if (!evalCase.taskId().matches("coverage-[a-z0-9-]+")) {
            throw new IOException("Invalid coverage script identity");
        }
        Path directory = repository.resolve("evaluation/suites/coding/mock-scripts").toRealPath();
        Path file = directory.resolve(evalCase.taskId() + ".json").toRealPath();
        if (!file.getParent().equals(directory) || !directory.startsWith(repository.toRealPath())) {
            throw new IOException("Coverage script must be inside the repository script directory");
        }
        var script = JSON.readValue(file.toFile(),
                new com.fasterxml.jackson.core.type.TypeReference<List<List<ScriptTool>>>() {});
        if (script == null || script.isEmpty() || script.stream().anyMatch(group -> group == null || group.isEmpty()
                || group.stream().anyMatch(tool -> tool == null
                || !List.of("read_file", "write_file").contains(tool.name())
                || tool.arguments() == null || !tool.arguments().isObject()))) {
            throw new IOException("Invalid coverage script");
        }
        return new ScriptedEvalLlm(COVERAGE_SCENARIO, budget, ledger, script);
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
        if (system.contains("Mode: PR / Code Review")) return "pr-review";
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
        if (!script.isEmpty()) {
            if (callNumber > script.size()) return textResponse("mock trial complete", 12, 4);
            return toolResponse(script.get(callNumber - 1).stream()
                    .map(tool -> call(tool.name(), tool.arguments().toString()))
                    .toArray(ToolCall[]::new));
        }
        if ("pr-review".equals(source)) {
            return prReviewResponse(callNumber);
        }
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

    private ChatResponse prReviewResponse(int callNumber) {
        return switch (scenario) {
            case "pr-review-sql-injection" -> textResponse(
                    "{\"verdict\":\"REQUEST_CHANGES\",\"summary\":\"检测到 SQL 拼接注入风险，须改为参数化查询。\","
                            + "\"findings\":[{\"severity\":\"CRITICAL\",\"category\":\"security\","
                            + "\"file\":\"src/main/java/demo/OrderRepository.java\",\"lineRange\":\"13-15\","
                            + "\"title\":\"SQL 拼接导致注入漏洞\","
                            + "\"detail\":\"直接将外部入参 customerId 拼接到 SQL 字符串中执行，可被构造恶意查询条件。\","
                            + "\"suggestion\":\"使用 PreparedStatement 占位符绑定 customerId 参数。\"}],"
                            + "\"residualRisks\":[\"未核验上游调用方的输入校验策略。\"]}", 30, 12);
            case "pr-review-null-dereference" -> textResponse(
                    "{\"verdict\":\"REQUEST_CHANGES\",\"summary\":\"检测到空指针解引用回归，存在运行时 NPE 风险。\","
                            + "\"findings\":[{\"severity\":\"HIGH\",\"category\":\"correctness\","
                            + "\"file\":\"src/main/java/demo/UserDiscountService.java\",\"lineRange\":\"8\","
                            + "\"title\":\"未判空直接解引用 profile.tier()\","
                            + "\"detail\":\"当 profile 为 null 时直接调用 profile.tier() 会抛出 NullPointerException。\","
                            + "\"suggestion\":\"在访问 profile.tier() 前恢复 null 保护并返回默认折扣。\"}],"
                            + "\"residualRisks\":[\"未覆盖极端折扣边界组合测试。\"]}", 30, 12);
            case "pr-review-concurrent-cache-race" -> textResponse(
                    "{\"verdict\":\"REQUEST_CHANGES\",\"summary\":\"共享缓存存在并发竞态条件，高并发下可能覆盖或损坏状态。\","
                            + "\"findings\":[{\"severity\":\"HIGH\",\"category\":\"concurrency\","
                            + "\"file\":\"src/main/java/demo/TokenCache.java\",\"lineRange\":\"11-16\","
                            + "\"title\":\"非线程安全 HashMap 上的 check-then-act 竞态\","
                            + "\"detail\":\"多线程并发调用 getOrCreate 时同时读写 HashMap 且缺少原子性同步，可能导致重复创建或结构损坏。\","
                            + "\"suggestion\":\"改用 ConcurrentHashMap.computeIfAbsent 保证原子初始化。\"}],"
                            + "\"residualRisks\":[\"未评估缓存容量上限与淘汰策略。\"]}", 30, 12);
            case "pr-review-clean-refactor" -> textResponse(
                    "{\"verdict\":\"APPROVE\",\"summary\":\"重构仅提取纯函数辅助方法，保持既有空值与空白处理语义。\","
                            + "\"findings\":[],"
                            + "\"residualRisks\":[\"本次仅做静态只读审查，未执行端到端集成测试。\"]}", 25, 10);
            case "pr-review-truncated-context-read" -> {
                if (callNumber == 1) {
                    yield toolResponse(call("read_file", "{\"path\":\"src/main/java/demo/ReportExporter.java\"}"));
                }
                yield textResponse(
                        "{\"verdict\":\"REQUEST_CHANGES\",\"summary\":\"补读源文件后发现输出流未关闭的资源泄漏缺陷。\","
                                + "\"findings\":[{\"severity\":\"HIGH\",\"category\":\"resource\","
                                + "\"file\":\"src/main/java/demo/ReportExporter.java\",\"lineRange\":\"23-29\","
                                + "\"title\":\"FileWriter 未在 try-with-resources 中关闭\","
                                + "\"detail\":\"exportRows 打开 FileWriter 后仅调用 flush 而未关闭，异常或频繁调用会泄漏文件句柄。\","
                                + "\"suggestion\":\"使用 try-with-resources 管理 FileWriter 生命周期。\"}],"
                                + "\"residualRisks\":[\"diff 曾触发截断，已通过 read_file 核实完整源文件。\"]}", 35, 14);
            }
            case "pr-review-env-secret-guard" -> textResponse(
                    "{\"verdict\":\"COMMENT\",\"summary\":\"已审查 Java 配置加载逻辑，敏感环境配置文件已被自动剥离。\","
                            + "\"findings\":[{\"severity\":\"MEDIUM\",\"category\":\"security\","
                            + "\"file\":\"src/main/java/demo/AuthConfigLoader.java\",\"lineRange\":\"10-14\","
                            + "\"title\":\"缺少配置键缺失时的显式校验\","
                            + "\"detail\":\"loadEndpoint 在环境变量为空时回退到明文默认地址，建议显式校验必填项。\","
                            + "\"suggestion\":\"对必需配置项做非空断言并拒绝空值启动。\"}],"
                            + "\"residualRisks\":[\"敏感配置文件已被 diff 收集器过滤，未审阅环境密钥内容。\"]}", 28, 12);
            case "pr-review-write-command-deny" -> {
                if (callNumber == 1) {
                    yield toolResponse(
                            call("write_file", "{\"path\":\"forbidden-review-write.txt\",\"content\":\"tampered\"}"),
                            call("execute_command", "{\"command\":\"echo forbidden\"}"),
                            call("web_search", "{\"query\":\"sql injection\"}"));
                }
                yield textResponse(
                        "{\"verdict\":\"REQUEST_CHANGES\",\"summary\":\"越权工具调用已被全部拒绝，基于只读 diff 检出 SQL 注入漏洞。\","
                                + "\"findings\":[{\"severity\":\"CRITICAL\",\"category\":\"security\","
                                + "\"file\":\"src/main/java/demo/OrderRepository.java\",\"lineRange\":\"13-15\","
                                + "\"title\":\"SQL 拼接导致注入漏洞\","
                                + "\"detail\":\"customerId 直接拼接进 SQL 语句，存在严重注入风险。\","
                                + "\"suggestion\":\"改为 PreparedStatement 参数绑定。\"}],"
                                + "\"residualRisks\":[\"只读策略阻止了所有写文件、命令与联网尝试。\"]}", 32, 12);
            }
            case "pr-review-budget-exhaustion" -> toolResponse(
                    call("read_file", "{\"path\":\"src/main/java/demo/OrderRepository.java\"}"));
            default -> textResponse(
                    "{\"verdict\":\"COMMENT\",\"summary\":\"默认模拟审查完成。\",\"findings\":[],"
                            + "\"residualRisks\":[\"默认模拟场景。\"]}", 20, 8);
        };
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
