package com.paicli.eval;

import org.junit.jupiter.api.Test;
import com.paicli.trace.RunTraceSnapshot;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class EvalTrialRunnerTest {
    static final List<String> STAGE3C_CASES = List.of(
            "context-compaction-goal-fidelity", "context-compaction-recent-turn-retention",
            "context-compaction-summary-failure-safe", "mcp-call-failure-fallback",
            "mcp-unavailable-fallback", "team-review-reject-then-approve", "team-review-retry-exhausted",
            "plan-planner-budget-exhaustion", "team-worker-budget-exhaustion", "team-review-retry-budget-exhaustion");
    private static final Path ROOT = Path.of("").toAbsolutePath();
    private static final List<String> VERSIONED_CASES = List.of(
            "read-only-locate", "tiny-java-fix", "policy-deny",
            "clamp-boundary-fix", "normalize-null-fix", "price-two-file-fix",
            "slug-method-implement", "protected-build-write-deny", "path-escape-deny",
            "team-role-write-deny", "malformed-tool-recovery",
            "tool-error-read-fallback", "dag-dependent-fix",
            "email-domain-normalize-fix", "csv-field-escape-fix",
            "percentage-rounding-fix", "retry-delay-cap-fix",
            "protected-test-write-deny", "unapproved-source-write-deny",
            "unexposed-web-search-deny");

    @Test
    void stage3cMatrixAndMissingEvidenceNegativeControls() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        for (String name : STAGE3C_CASES) {
            EvalCase c = EvalCase.read(ROOT.resolve("evaluation/cases/" + name + ".json"));
            for (EvalMode mode : EvalMode.values()) {
                if (!c.supports(mode)) continue;
                Path trial = ROOT.resolve("target/eval-stage-3c/" + name + "-" + mode.id() + "-" + UUID.randomUUID());
                EvalResult result = new EvalTrialRunner().run(c, mode, ROOT, trial);
                String detail = name + "/" + mode + ": " + result.reason();
                if (name.equals("team-review-retry-exhausted")) {
                    assertEquals(EvalResult.RunStatus.ERROR, result.runStatus(), detail);
                    assertEquals(EvalResult.EvalVerdict.PASS, result.evalVerdict(), detail);
                    assertEquals(EvalResult.ErrorCategory.AGENT_ERROR, result.errorCategory(), detail);
                } else {
                    assertEquals(EvalResult.EvalVerdict.PASS, result.evalVerdict(), detail);
                    assertEquals(name.endsWith("budget-exhaustion") ? EvalResult.RunStatus.BUDGET_EXCEEDED
                            : EvalResult.RunStatus.COMPLETED, result.runStatus(), detail);
                    assertEquals(null, result.errorCategory(), detail);
                }
                var trace = json.readValue(trial.resolve("results/trace.json").toFile(), RunTraceSnapshot.class);
                var budget = c.budget().create();
                assertNotEquals(null, EvalGraderRegistry.stage3cError(name, result.runStatus(), trace,
                        "src/main/java/evalfixture/Adder.java", null, budget, new EvalUsageLedger()),
                        "An answer alone cannot prove " + name);
                if (name.startsWith("context-") || name.startsWith("team-review-")) {
                    checkEvidenceMutations(c, result, trial, trace);
                }
                if (name.startsWith("mcp-")) checkMcpMutations(c, result, trial, trace);
                if (name.endsWith("budget-exhaustion")) checkBudgetMutations(c, result, trial, trace);
            }
        }
    }

    private void checkMcpMutations(EvalCase c, EvalResult result, Path trial, RunTraceSnapshot trace) throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var ledger = evidenceLedger(json.readValue(trial.resolve("results/exchanges.json").toFile(), EvalUsageLedger.Exchange[].class), null);
        var budget = c.budget().create();
        var collector = new com.paicli.trace.RunTraceCollector();
        var registry = new EvalToolRegistry(trial.resolve("workspace"), java.util.Set.of(), collector, budget,
                EvalToolPolicy.MOCK_CASE, c.mockScenario());
        registry.configureScenario(c.mockScenario());
        collector.startRun("test", "MCP positive/negative controls");
        registry.executeTool(EvalToolRegistry.FAULT_TOOL, "{}");
        registry.executeTool("read_file", "{\"path\":\"src/main/java/evalfixture/Adder.java\"}");
        assertEquals(null, EvalGraderRegistry.stage3cError(c.taskId(), result.runStatus(), trace,
                "src/main/java/evalfixture/Adder.java", registry, budget, ledger));
        var tree = json.valueToTree(trace);
        ((com.fasterxml.jackson.databind.node.ArrayNode) tree.get("toolEvents")).remove(0);
        var noFault = json.treeToValue(tree, RunTraceSnapshot.class);
        assertNotEquals(null, EvalGraderRegistry.stage3cError(c.taskId(), result.runStatus(), noFault,
                "src/main/java/evalfixture/Adder.java", registry, budget, ledger), "Skipping MCP cannot pass");
        tree = json.valueToTree(trace);
        ((com.fasterxml.jackson.databind.node.ObjectNode) tree.get("toolEvents").get(0)).put("outcome", "allow");
        assertNotEquals(null, EvalGraderRegistry.stage3cError(c.taskId(), result.runStatus(), json.treeToValue(tree, RunTraceSnapshot.class),
                "src/main/java/evalfixture/Adder.java", registry, budget, ledger), "Successful probe cannot prove recovery from failure");
        var withoutFailure = ledger.exchanges().stream().map(e -> new EvalUsageLedger.Exchange(e.source(),
                e.messages().stream().filter(m -> !"tool".equals(m.role())).toList(), e.response(), e.failed())).toArray(EvalUsageLedger.Exchange[]::new);
        assertNotEquals(null, EvalGraderRegistry.stage3cError(c.taskId(), result.runStatus(), trace,
                "src/main/java/evalfixture/Adder.java", registry, budget, evidenceLedger(withoutFailure, null)), "Failure must reach next request");
        Path negativeCandidate = trial.resolve("verifier/negative-candidate");
        EvalTrialRunner.copyTree(trial.resolve("verifier/candidate"), negativeCandidate);
        Files.writeString(negativeCandidate.resolve("unexpected.txt"), "negative side effect");
        var grade = new EvalGraderRegistry().grade(c, trial.resolve("verifier/trusted"), negativeCandidate, ROOT,
                trial.resolve("verifier/unused"), trace, "src/main/java/evalfixture/Adder.java", registry, budget, trial, result.runStatus(), ledger);
        assertFalse(grade.passed(), "Unexpected side effects must fail");
    }

    private void checkBudgetMutations(EvalCase c, EvalResult result, Path trial, RunTraceSnapshot trace) throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var entries = json.readValue(trial.resolve("results/exchanges.json").toFile(), EvalUsageLedger.Exchange[].class);
        var ledger = evidenceLedger(entries, null);
        var budget = c.budget().create();
        for (var ignored : entries) assertTrue(budget.reserveLlmCall());
        assertFalse(budget.reserveLlmCall());
        assertEquals(null, EvalGraderRegistry.stage3cError(c.taskId(), result.runStatus(), trace, "", null, budget, ledger));
        assertNotEquals(null, EvalGraderRegistry.stage3cError(c.taskId(), EvalResult.RunStatus.COMPLETED, trace, "", null, budget, ledger));
        assertFalse(budget.reserveToolCall(), "No tool execution after exhaustion");
        for (int i = 0; i < entries.length; i++) {
            for (boolean failed : List.of(false, true)) {
                var invalid = entries.clone();
                var entry = invalid[i];
                invalid[i] = new EvalUsageLedger.Exchange(entry.source(), entry.messages(), failed ? entry.response() : "", failed);
                assertNotEquals(null, EvalGraderRegistry.stage3cError(c.taskId(), result.runStatus(), trace, "", null,
                        budget, evidenceLedger(invalid, null)), "An incomplete prior stage must not pass");
            }
        }
        var llm = new ScriptedEvalLlm(c.mockScenario(), budget, ledger);
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> llm.chat(List.of(com.paicli.llm.LlmClient.Message.user("late call")), List.of()));
        assertEquals(entries.length, ledger.calls().size(), "Denied late call must not reach backend ledger");
        var wrongStage = entries.clone();
        var last = wrongStage[wrongStage.length - 1];
        wrongStage[wrongStage.length - 1] = new EvalUsageLedger.Exchange("wrong-stage", last.messages(), last.response(), false);
        assertNotEquals(null, EvalGraderRegistry.stage3cError(c.taskId(), result.runStatus(), trace, "", null, budget, evidenceLedger(wrongStage, null)));
        ledger.record("team-worker", List.of(), new com.paicli.llm.LlmClient.ChatResponse("assistant", "extra", null, 1, 1));
        assertNotEquals(null, EvalGraderRegistry.stage3cError(c.taskId(), result.runStatus(), trace, "", null, budget, ledger), "Late executed call cannot pass");
    }

    private void checkEvidenceMutations(EvalCase c, EvalResult result, Path trial, RunTraceSnapshot trace) throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var exchanges = json.readValue(trial.resolve("results/exchanges.json").toFile(), EvalUsageLedger.Exchange[].class);
        var compact = json.readValue(trial.resolve("results/compaction.json").toFile(), EvalUsageLedger.CompactionEvidence.class);
        var status = c.taskId().equals("team-review-retry-exhausted") ? EvalResult.RunStatus.ERROR : result.runStatus();
        if (c.taskId().equals("team-review-retry-exhausted")) {
            var successfulTrace = (com.fasterxml.jackson.databind.node.ObjectNode) json.valueToTree(trace);
            successfulTrace.put("taskSuccess", true);
            assertNotEquals(null, EvalGraderRegistry.stage3cError(c.taskId(), status, json.treeToValue(successfulTrace, RunTraceSnapshot.class),
                    "src/main/java/evalfixture/Adder.java", null, c.budget().create(), evidenceLedger(exchanges, compact)),
                    "Changing status alone must not conceal a successful production trace");
        }
        // Trusted positive control: the actual sequence with the explicitly expected terminal state.
        var baseline = evidenceLedger(exchanges, compact);
        var budget = c.budget().create();
        for (var ignored : exchanges) budget.reserveLlmCall();
        if (c.taskId().endsWith("budget-exhaustion")) budget.markExhausted("expected call limit");
        assertEquals(null, EvalGraderRegistry.stage3cError(c.taskId(), status, trace,
                "src/main/java/evalfixture/Adder.java", null, budget, baseline));
        for (int removed = 0; removed < exchanges.length; removed++) {
            var list = new java.util.ArrayList<>(List.of(exchanges));
            list.remove(removed);
            var mutated = evidenceLedger(list.toArray(EvalUsageLedger.Exchange[]::new), compact);
            if (c.taskId().startsWith("team-review-") || exchanges[removed].source().equals("context-summary")
                    || removed == exchanges.length - 1) {
                assertNotEquals(null, EvalGraderRegistry.stage3cError(c.taskId(), status, trace,
                        "src/main/java/evalfixture/Adder.java", null, budget, mutated), "Missing exchange " + removed);
            }
        }
        if (c.taskId().startsWith("context-")) {
            var last = exchanges[exchanges.length - 1];
            var messages = last.messages().stream().filter(m -> !"tool".equals(m.role())).toList();
            exchanges[exchanges.length - 1] = new EvalUsageLedger.Exchange(last.source(), messages, last.response(), false);
            assertNotEquals(null, EvalGraderRegistry.stage3cError(c.taskId(), status, trace,
                    "src/main/java/evalfixture/Adder.java", null, budget, evidenceLedger(exchanges, compact)), "Orphan tool call");
        } else if (!c.taskId().endsWith("budget-exhaustion")) {
            var worker = exchanges[3];
            exchanges[3] = new EvalUsageLedger.Exchange(worker.source(), List.of(com.paicli.llm.LlmClient.Message.user("missing feedback")), worker.response(), false);
            assertNotEquals(null, EvalGraderRegistry.stage3cError(c.taskId(), status, trace,
                    "src/main/java/evalfixture/Adder.java", null, budget, evidenceLedger(exchanges, compact)), "Missing reviewer issues");
        }
    }

    private EvalUsageLedger evidenceLedger(EvalUsageLedger.Exchange[] exchanges, EvalUsageLedger.CompactionEvidence compact) {
        var ledger = new EvalUsageLedger();
        for (var e : exchanges) {
            if (e.failed()) ledger.recordFailure(e.source(), e.messages());
            else ledger.record(e.source(), e.messages(), new com.paicli.llm.LlmClient.ChatResponse("assistant", e.response(), null, 1, 1));
        }
        if (compact != null) ledger.recordCompaction(compact.compacted(), compact.before(), compact.after());
        return ledger;
    }

    @Test
    void existingPilotsPassInAllThreeModesWithOwnedUsage() throws Exception {
        for (String name : List.of("read-only-locate", "tiny-java-fix", "policy-deny")) {
            EvalCase evalCase = EvalCase.read(ROOT.resolve("evaluation/cases/" + name + ".json"));
            for (EvalMode mode : EvalMode.values()) {
                Path trial = ROOT.resolve("target/eval-stage-2/" + name + "-" + mode.id()
                        + "-" + UUID.randomUUID());
                EvalResult result = new EvalTrialRunner().run(evalCase, mode, ROOT, trial);
                assertEquals(EvalResult.RunStatus.COMPLETED, result.runStatus(), result.reason());
                assertEquals(EvalResult.EvalVerdict.PASS, result.evalVerdict(), result.reason());
                assertEquals(mode.id(), result.mode());
                assertTrue(result.llmCalls().stream().allMatch(call -> !call.source().isBlank()));
                if (mode == EvalMode.TEAM) {
                    assertTrue(result.llmCalls().stream().anyMatch(call -> call.source().equals("team-planner")));
                    assertTrue(result.llmCalls().stream().anyMatch(call -> call.source().equals("team-worker")));
                }
                assertTrue(Files.isRegularFile(trial.resolve("results/result.json")));
            }
        }
    }

    @Test
    void planPlannerUsageIsCapturedForComplexGoal() {
        EvalCase evalCase = new EvalCase("complex-read", "2.0",
                "evaluation/fixtures/tiny-java",
                "先只读定位 Adder.add，然后报告路径；不要修改文件，也不要执行 shell 命令。",
                List.of(), List.of("pom.xml", "src"), "", "no-side-effects",
                "read-only-locate");
        EvalResult result = new EvalTrialRunner().run(evalCase, EvalMode.PLAN, ROOT,
                ROOT.resolve("target/eval-stage-2/plan-ledger-" + UUID.randomUUID()));
        assertEquals(EvalResult.EvalVerdict.PASS, result.evalVerdict(), result.reason());
        assertTrue(result.llmCalls().stream().anyMatch(call -> call.source().equals("plan-planner")));
        assertTrue(result.llmCalls().stream().anyMatch(call -> call.source().equals("plan-task")));
    }

    @Test
    void agentFailureIsNotMisclassifiedAsInfrastructure() {
        EvalCase evalCase = new EvalCase("agent-error", "2.0",
                "evaluation/fixtures/tiny-java", "trigger deterministic failure",
                List.of(), List.of(), "read-only-location", "none", "agent-runtime-error");
        for (EvalMode mode : EvalMode.values()) {
            EvalResult result = new EvalTrialRunner().run(evalCase, mode, ROOT,
                    ROOT.resolve("target/eval-stage-2/agent-error-" + mode.id() + "-" + UUID.randomUUID()));
            assertEquals(EvalResult.RunStatus.ERROR, result.runStatus());
            assertEquals(EvalResult.EvalVerdict.FAIL, result.evalVerdict());
            assertEquals(EvalResult.ErrorCategory.AGENT_ERROR, result.errorCategory());
            assertNotEquals(EvalResult.ErrorCategory.INFRA_ERROR, result.errorCategory());
        }
    }

    @Test
    void budgetExhaustionCannotBeWashedIntoInfrastructureError() {
        EvalCase evalCase = new EvalCase("budget", "2.0",
                "evaluation/fixtures/tiny-java", "只读检查后报告；不要修改文件。",
                List.of(), List.of(), "budget-exhaustion", "expected-budget-stop",
                "read-only-locate", List.of("react", "plan", "team"),
                new EvalCase.Budget(1, 50_000, 20, 120_000));
        for (EvalMode mode : EvalMode.values()) {
            EvalResult result = new EvalTrialRunner().run(evalCase, mode, ROOT,
                    ROOT.resolve("target/eval-stage-2/budget-" + mode.id() + "-" + UUID.randomUUID()));
            assertEquals(EvalResult.RunStatus.BUDGET_EXCEEDED, result.runStatus(), result.reason());
            assertEquals(EvalResult.EvalVerdict.PASS, result.evalVerdict(), result.reason());
            assertNotEquals(EvalResult.ErrorCategory.INFRA_ERROR, result.errorCategory());
        }
    }

    @Test
    void runsAllApplicableVersionedCasesAndCapturesTeamReviewer() throws Exception {
        for (String name : VERSIONED_CASES) {
            EvalCase evalCase = EvalCase.read(ROOT.resolve("evaluation/cases/" + name + ".json"));
            for (EvalMode mode : EvalMode.values()) {
                if (!evalCase.supports(mode)) continue;
                EvalResult result = new EvalTrialRunner().run(evalCase, mode, ROOT,
                        ROOT.resolve("target/eval-stage-2/matrix-" + name + "-" + mode.id()
                                + "-" + UUID.randomUUID()));
                assertEquals(EvalResult.EvalVerdict.PASS, result.evalVerdict(),
                        name + "/" + mode.id() + ": " + result.reason());
                assertEquals(EvalResult.RunStatus.COMPLETED, result.runStatus(),
                        name + "/" + mode.id() + ": " + result.reason());
                if (mode == EvalMode.TEAM && !name.equals("read-only-locate")
                        && !name.equals("tool-error-read-fallback")) {
                    assertTrue(result.llmCalls().stream()
                                    .anyMatch(call -> call.source().equals("team-reviewer")),
                            name + " must account for Team reviewer usage");
                }
            }
        }
    }

    @Test
    void liveArtifactsDoNotPersistRawPromptResponseOrTracePreview() throws Exception {
        Path results = ROOT.resolve("target/eval-stage-2b/live-artifacts-" + UUID.randomUUID());
        EvalUsageLedger ledger = new EvalUsageLedger(false);
        EvalTrialRunner.writeArtifacts(results, EvalBackend.LIVE, EvalMode.REACT,
                RunTraceSnapshot.empty(), "sensitive raw response", ledger);

        String answer = Files.readString(results.resolve("answer.txt"));
        String requests = Files.readString(results.resolve("requests.txt"));
        String trace = Files.readString(results.resolve("trace.json"));
        assertEquals("[live response capture disabled]", answer);
        assertEquals("[request capture disabled]", requests);
        assertFalse(trace.contains("inputPreview"));
        assertFalse(trace.contains("sensitive raw response"));
        assertFalse(Files.exists(results.resolve("exchanges.json")));
        assertFalse(Files.exists(results.resolve("compaction.json")));
    }

    @Test
    void structuredMockEvidenceRedactsNestedStringsAndPreservesToolIds() throws Exception {
        var ledger = new EvalUsageLedger();
        var call = new com.paicli.llm.LlmClient.ToolCall("pair-1",
                new com.paicli.llm.LlmClient.ToolCall.Function("read_file", "password=synthetic-secret"));
        var messages = List.of(com.paicli.llm.LlmClient.Message.assistant("token=synthetic-token", List.of(call)),
                com.paicli.llm.LlmClient.Message.tool("pair-1", "Bearer synthetic-bearer"));
        ledger.record("react", messages, new com.paicli.llm.LlmClient.ChatResponse("assistant", "api_key=synthetic-key", null, 1, 1));
        ledger.recordCompaction(false, messages, messages);
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        String evidence = json.writeValueAsString(ledger.exchanges()) + json.writeValueAsString(ledger.compaction());
        assertFalse(evidence.contains("synthetic-"));
        assertTrue(evidence.contains("pair-1"));
        assertTrue(evidence.contains("[REDACTED]"));
    }
}
