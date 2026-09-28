package com.paicli.eval;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvalTrialRunnerTest {
    private static final Path ROOT = Path.of("").toAbsolutePath();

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
}
