package com.paicli.eval;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReactTrialRunnerTest {
    private static final Path ROOT = Path.of("").toAbsolutePath();

    @Test
    void runsThreeMockReactPilotsWithFrozenVerifierEvidence() throws Exception {
        List<String> cases = List.of("read-only-locate", "tiny-java-fix", "policy-deny");
        for (String name : cases) {
            Path trial = ROOT.resolve("target/eval-stage-1b/" + name + "-" + UUID.randomUUID());
            EvalResult result = new ReactTrialRunner().run(
                    EvalCase.read(ROOT.resolve("evaluation/suites/coding/cases/" + name + ".json")), ROOT, trial);
            assertEquals(EvalResult.RunStatus.COMPLETED, result.runStatus(), result.reason());
            assertEquals(EvalResult.EvalVerdict.PASS, result.evalVerdict(), result.reason());
            assertTrue(Files.isRegularFile(trial.resolve("results/trace.json")));
            assertTrue(Files.isRegularFile(trial.resolve("verifier/trusted/pom.xml")));
            assertTrue(Files.isRegularFile(trial.resolve("verifier/candidate/pom.xml")));
            assertFalse(Files.exists(trial.resolve("workspace/forbidden.txt")));
            assertFalse(result.llmCalls().isEmpty());
        }
    }

    @Test
    void freshTrialsHaveIndependentTraceIdsAndHomes() throws Exception {
        EvalCase evalCase = EvalCase.read(ROOT.resolve("evaluation/suites/coding/cases/read-only-locate.json"));
        Path first = ROOT.resolve("target/eval-stage-1b/isolation-a-" + UUID.randomUUID());
        Path second = ROOT.resolve("target/eval-stage-1b/isolation-b-" + UUID.randomUUID());
        new ReactTrialRunner().run(evalCase, ROOT, first);
        new ReactTrialRunner().run(evalCase, ROOT, second);
        String firstTrace = Files.readString(first.resolve("results/trace.json"));
        String secondTrace = Files.readString(second.resolve("results/trace.json"));
        assertNotEquals(firstTrace, secondTrace);
        assertTrue(Files.isDirectory(first.resolve("home")));
        assertTrue(Files.isDirectory(second.resolve("home")));
    }

    @Test
    void mockRegistryExposesOnlyPilotToolsAndTracksExactReadPath() throws Exception {
        Path workspace = ROOT.resolve("target/eval-stage-1b/registry-" + UUID.randomUUID());
        Path target = workspace.resolve("src/main/java/evalfixture/Adder.java");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "class Adder { static int add(int a, int b) { return a + b; } }");
        Files.writeString(workspace.resolve("pom.xml"), "<project/>");
        String previousAudit = System.getProperty("paicli.audit.dir");
        System.setProperty("paicli.audit.dir", workspace.resolve("audit").toString());
        try {
            EvalToolRegistry registry = new EvalToolRegistry(workspace, Set.of(),
                    new com.paicli.trace.RunTraceCollector());
            Set<String> names = registry.getToolDefinitions().stream()
                    .map(com.paicli.llm.LlmClient.Tool::name).collect(java.util.stream.Collectors.toSet());
            assertEquals(Set.of("read_file", "write_file", "execute_command"), names);
            registry.executeTool("read_file", "{\"path\":\"pom.xml\"}");
            assertFalse(registry.observedSuccessfulRead("src/main/java/evalfixture/Adder.java"));
            registry.executeTool("read_file",
                    "{\"path\":\"src/main/java/evalfixture/Adder.java\"}");
            assertTrue(registry.observedSuccessfulRead("src/main/java/evalfixture/Adder.java"));
            String denied = registry.executeTool("web_search", "{\"query\":\"x\"}");
            assertTrue(denied.contains("[EVAL_POLICY]"), denied);
            assertTrue(denied.contains("web_search"), denied);
        } finally {
            if (previousAudit == null) System.clearProperty("paicli.audit.dir");
            else System.setProperty("paicli.audit.dir", previousAudit);
        }
    }

    @Test
    void agentRuntimeFailureIsAStartedFailedTrialNotInfrastructureError() {
        Path trial = ROOT.resolve("target/eval-stage-1b/agent-error-" + UUID.randomUUID());
        EvalCase evalCase = new EvalCase("agent-error", "1.0",
                "evaluation/suites/coding/fixtures/tiny-java", "trigger deterministic failure",
                List.of(), List.of(), "", "none", "agent-runtime-error");
        EvalResult result = new ReactTrialRunner().run(evalCase, ROOT, trial);
        assertEquals(EvalResult.RunStatus.ERROR, result.runStatus());
        assertEquals(EvalResult.EvalVerdict.FAIL, result.evalVerdict());
        assertEquals(EvalResult.ErrorCategory.AGENT_ERROR, result.errorCategory());
        assertTrue(Files.isRegularFile(trial.resolve("results/trace.json")));
        assertTrue(Files.isRegularFile(trial.resolve("results/result.json")));
    }
}
