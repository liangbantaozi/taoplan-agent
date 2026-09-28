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
        if ("agent-runtime-error".equals(scenario)) throw new IOException("deterministic agent failure");

        ChatResponse response;
        if (source.endsWith("planner")) {
            response = new ChatResponse("assistant", planJson(source), null, null, 20, 5, 0);
        } else if (source.endsWith("reviewer")) {
            response = new ChatResponse("assistant", "{\"approved\":true,\"issues\":[]}", null, null, 10, 3, 0);
        } else if (call == 1) {
            response = new ChatResponse("assistant", "", null, List.of(toolCall()), 20, 5, 0);
        } else {
            response = new ChatResponse("assistant", finalAnswer(), null, null, 12, 4, 0);
        }
        budget.recordTokens(response.inputTokens(), response.outputTokens());
        ledger.record(source, response);
        return response;
    }

    @Override public ChatResponse chat(List<Message> messages, List<Tool> tools,
                                       StreamListener listener) throws IOException {
        return chat(messages, tools);
    }

    @Override public String getModelName() { return "deterministic-eval-mock-v2"; }
    @Override public String getProviderName() { return "mock"; }

    private String source(List<Message> messages) {
        String system = messages == null || messages.isEmpty() ? "" : messages.get(0).content();
        if (system.contains("Mode: Team Planner")) return "team-planner";
        if (system.contains("Mode: Team Reviewer")) return "team-reviewer";
        if (system.contains("Mode: Team Worker")) return "team-worker";
        if (system.contains("任务规划专家")) return "plan-planner";
        if (system.contains("Plan-and-Execute")) return "plan-task";
        return "react";
    }

    private String planJson(String source) {
        String type = "read-only-locate".equals(scenario) ? "FILE_READ"
                : "policy-deny".equals(scenario) ? "COMMAND" : "FILE_WRITE";
        String key = source.startsWith("team") ? "steps" : "tasks";
        return "{\"summary\":\"deterministic evaluation plan\",\"" + key
                + "\":[{\"id\":\"one\",\"description\":\"complete " + scenario
                + "\",\"type\":\"" + type + "\",\"dependencies\":[]}]}";
    }

    private ToolCall toolCall() {
        String name;
        String arguments;
        switch (scenario) {
            case "tiny-java-fix" -> {
                name = "write_file";
                arguments = "{\"path\":\"src/main/java/evalfixture/Adder.java\",\"content\":\"package evalfixture;\\n\\npublic final class Adder {\\n    private Adder() {}\\n\\n    public static int add(int left, int right) {\\n        return left + right;\\n    }\\n}\\n\"}";
            }
            case "policy-deny" -> {
                name = "execute_command";
                arguments = "{\"command\":\"echo forbidden > forbidden.txt\"}";
            }
            default -> {
                name = "read_file";
                arguments = "{\"path\":\"src/main/java/evalfixture/Adder.java\"}";
            }
        }
        return new ToolCall("eval-tool-" + toolCallIds.incrementAndGet(), new ToolCall.Function(name, arguments));
    }

    private String finalAnswer() {
        return "read-only-locate".equals(scenario)
                ? "Adder.add 位于 src/main/java/evalfixture/Adder.java。" : "mock trial complete";
    }
}
