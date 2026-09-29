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
    }
}
