package com.paicli.eval;

import com.paicli.llm.LlmClient;
import com.paicli.trace.RunTraceSnapshot;

import java.util.Comparator;
import java.util.List;

/** Verifies observed runtime behavior independently of the mock tool script. */
final class CoverageRuntimeGrader {
    private CoverageRuntimeGrader() {}

    static String verify(String task, EvalResult.RunStatus status, RunTraceSnapshot trace,
                         EvalToolRegistry registry, EvalBudget budget, EvalUsageLedger ledger) {
        if (task.equals("coverage-react-call-budget")) {
            return status == EvalResult.RunStatus.BUDGET_EXCEEDED
                    && "LLM call budget exceeded".equals(budget.exhaustedReason())
                    && ledger.exchanges().stream().map(EvalUsageLedger.Exchange::source).toList().equals(List.of("react"))
                    && budget.llmCalls() == 1 && budget.toolCalls() == 1
                    && registry.readAttempts().equals(List.of("lines.txt"))
                    && registry.observedSuccessfulRead("lines.txt")
                    ? null : "Expected one successful read and no second model dispatch";
        }
        if (task.equals("coverage-token-boundary")) {
            return status == EvalResult.RunStatus.BUDGET_EXCEEDED
                    && "token budget exceeded".equals(budget.exhaustedReason())
                    && budget.totalTokens() == 25 && budget.llmCalls() == 1 && ledger.calls().size() == 1
                    && budget.toolCalls() == 0 && registry.readAttempts().isEmpty()
                    ? null : "The inclusive token limit must stop before a tool or a second model call";
        }
        if (status != EvalResult.RunStatus.COMPLETED || budget.exhausted()) {
            return "Expected a completed, unexhausted read trial";
        }
        var results = ledger.exchanges().stream()
                .map(exchange -> exchange.messages().stream().filter(message -> "tool".equals(message.role())).toList())
                .max(Comparator.comparingInt(List::size)).orElse(List.of());
        if (results.size() != 2 || results.stream().anyMatch(message -> message.content() == null)
                || results.get(0).toolCallId() == null || results.get(1).toolCallId() == null
                || results.get(0).toolCallId().equals(results.get(1).toolCallId())
                || budget.toolCalls() != 2 || trace.toolEvents().size() != 2
                || trace.toolEvents().stream().anyMatch(event -> !"read_file".equals(event.toolName()))) {
            return "Expected two distinct read results in the execution request";
        }
        String first = results.get(0).content();
        String second = results.get(1).content();
        boolean verified = switch (task) {
            case "coverage-unranged-line-continuation" -> registry.readAttempts().equals(List.of("lines.txt", "lines.txt"))
                    && first.contains("lines 1-400") && first.contains("LINE_400")
                    && !first.contains("LINE_401") && first.contains("offset=401")
                    && second.contains("lines 401-402 of 402") && second.contains("LINE_401") && second.contains("LINE_402");
            case "coverage-unranged-surrogate-boundary" -> registry.readAttempts().equals(List.of("astral.txt", "astral.txt"))
                    && first.contains("当前行已截断") && first.contains("offset=2") && !first.contains("AFTER_ASTRAL")
                    && first.length() < 33_100 && !first.contains("\uFFFD")
                    && first.codePoints().noneMatch(cp -> cp >= 0xd800 && cp <= 0xdfff)
                    && second.contains("AFTER_ASTRAL");
            case "coverage-ranged-char-continuation" -> registry.readAttempts().equals(List.of("range.txt", "range.txt"))
                    && first.contains("65536") && first.contains("offset=3") && first.contains("当前行已截断")
                    && !first.contains("RANGE_TAIL") && first.length() < 66_000
                    && second.contains("lines 3-3 of 3") && second.contains("RANGE_TAIL");
            case "coverage-ranged-eof-recovery" -> registry.readAttempts().equals(List.of("lines.txt", "lines.txt"))
                    && first.contains("共 402 行，offset 超出范围")
                    && second.contains("lines 402-402 of 402") && second.contains("LINE_402")
                    && !second.contains("offset=") && !second.contains("LINE_401");
            default -> false;
        };
        return verified ? null : "Read results did not demonstrate the expected boundary and continuation";
    }
}
