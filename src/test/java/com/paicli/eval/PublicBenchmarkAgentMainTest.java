package com.paicli.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ch.qos.logback.classic.LoggerContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.LoggerFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PublicBenchmarkAgentMainTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path temp;

    @Test void solveCliIsFailClosedAndInjectedEntryIsSeparate() throws Exception {
        var bytes = new ByteArrayOutputStream();
        assertEquals(2, PublicBenchmarkAgentMain.run(new String[]{"--solve-input", "PRIVATE_PATH_SENTINEL"},
                new PrintStream(bytes), new PrintStream(bytes)));
        assertEquals("public_solve_host_bootstrap_required", bytes.toString(StandardCharsets.UTF_8).trim());
        Path source = temp.resolve("source"); var input = PublicBenchmarkSolveToolPolicyTest.input(source);
        Path file = temp.resolve("solve.json"); Files.writeString(file, input.toJson());
        var fake = new EvalTrialRunnerTest.SolveFake(i -> EvalTrialRunnerTest.solveReply("done", null, null, 1, 1));
        var result = PublicBenchmarkAgentMain.runSolve(file, source, temp.resolve("trial"),
                PublicBenchmarkSolveToolPolicyTest.ID, input.digest(), fake);
        assertEquals("completed", result.runStatus()); assertEquals("not_evaluated", result.evalVerdict());
        assertEquals(1, fake.calls);
    }

    @AfterEach
    void releaseWindowsLogFile() {
        ((LoggerContext) LoggerFactory.getILoggerFactory()).stop();
    }

    @Test
    void hostPipelineTimeoutDefaultsAndExplicitOverride() throws Exception {
        for (PublicBenchmarkTaskSpec.Identity identity : PublicBenchmarkTaskSpec.catalog()) {
            Path task = Files.createDirectories(temp.resolve(identity.id()));
            Files.writeString(task.resolve("task.yaml"), "instance_id: " + identity.id() + "\n");
            String[] args = {"--task-dir", task.toString(), "--work-dir", temp.resolve("output").toString(),
                    "--image", "local-verifier", "--agent-image", "local-agent", "--mode", "agent-pipeline-mock"};
            assertEquals(identity.id().equals("apache__druid-13704") ? 2400 : 600,
                    PublicBenchmarkMain.Arguments.parse(args).agentTimeoutSeconds());
            String[] override = java.util.Arrays.copyOf(args, args.length + 2);
            override[args.length] = "--agent-timeout-seconds";
            override[args.length + 1] = "777";
            assertEquals(777, PublicBenchmarkMain.Arguments.parse(override).agentTimeoutSeconds());
            for (String invalid : new String[]{"0", "-1", "1.5", "abc", "9223372036854775808"}) {
                override[args.length + 1] = invalid;
                assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkMain.Arguments.parse(override));
            }
        }
    }

    @Test
    void runsRealReactPlanAndTeamAssemblyWithDeterministicMock() throws Exception {
        Path repository = Files.createDirectories(temp.resolve("testbed"));
        Files.writeString(repository.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        Path source = repository.resolve(PublicBenchmarkAgentMain.SMOKE_SOURCE);
        Files.createDirectories(source.getParent());
        Files.writeString(source, "package com.google.gson;\npublic final class GsonBuilder {}\n",
                StandardCharsets.UTF_8);

        for (String mode : new String[]{"react", "plan", "team"}) {
            Path input = Files.writeString(temp.resolve("input-" + mode + ".json"),
                    PublicBenchmarkAgentInputTest.valid(mode), StandardCharsets.UTF_8);
            Path work = Files.createDirectories(temp.resolve("work-" + mode));
            Path output = Files.createDirectories(temp.resolve("output-" + mode));
            ByteArrayOutputStream stdout = new ByteArrayOutputStream();
            ByteArrayOutputStream stderr = new ByteArrayOutputStream();

            int exit = PublicBenchmarkAgentMain.run(arguments(input, repository, work, output),
                    new PrintStream(stdout, true, StandardCharsets.UTF_8),
                    new PrintStream(stderr, true, StandardCharsets.UTF_8));

            assertEquals(0, exit, stderr.toString(StandardCharsets.UTF_8));
            JsonNode result = JSON.readTree(output.resolve("agent-result.json").toFile());
            assertEquals(mode, result.path("mode").asText());
            assertEquals("mock", result.path("backend").asText());
            assertEquals("deterministic-eval-mock-v2", result.path("model").asText());
            assertEquals(0, result.path("realProviderCalls").asInt(-1));
            assertEquals("plumbing-smoke", result.path("purpose").asText());
            assertFalse(result.path("scoreEligible").asBoolean(true));
            assertEquals("completed", result.path("runStatus").asText());
            assertTrue(Files.isRegularFile(output.resolve("usage.json")));
            assertTrue(Files.isRegularFile(output.resolve("trace.json")));
            JsonNode usage = JSON.readTree(output.resolve("usage.json").toFile());
            assertEquals("mock", usage.path("backend").asText());
            assertEquals("deterministic-eval-mock-v2", usage.path("model").asText());
            assertEquals(0, usage.path("realProviderCalls").asInt(-1));
            assertTrue(usage.path("llmCalls").asInt() > 0);
            String exported = Files.readString(output.resolve("agent-result.json"))
                    + Files.readString(output.resolve("usage.json"))
                    + Files.readString(output.resolve("trace.json"));
            assertFalse(exported.contains("gold.patch"));
            assertFalse(exported.contains("test.patch"));
            Path changed = work.resolve("trial/workspace").resolve(PublicBenchmarkAgentMain.SMOKE_SOURCE);
            assertTrue(Files.readString(changed).contains("TAOPLAN_PUBLIC_AGENT_PLUMBING_SMOKE"));
            assertEquals("<project/>", Files.readString(repository.resolve("pom.xml")));
        }
    }

    @Test
    void rejectsLiveStyleArgumentsAndReturnsExplicitInputError() throws Exception {
        Path repository = Files.createDirectories(temp.resolve("testbed"));
        Path work = Files.createDirectories(temp.resolve("work"));
        Path output = Files.createDirectories(temp.resolve("output"));
        Path input = Files.writeString(temp.resolve("input.json"),
                PublicBenchmarkAgentInputTest.valid("react"), StandardCharsets.UTF_8);
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        String[] args = {"--input", input.toString(), "--repo", repository.toString(),
                "--work-dir", work.toString(), "--output-dir", output.toString(),
                "--backend", "live"};
        int exit = PublicBenchmarkAgentMain.run(args, System.out,
                new PrintStream(stderr, true, StandardCharsets.UTF_8));

        assertEquals(2, exit);
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("unknown argument"));
        assertFalse(Files.exists(output.resolve("agent-result.json")));
    }

    @Test
    void agentFailureUsesNonzeroExitAndStillWritesStructuredArtifacts() throws Exception {
        Path repository = Files.createDirectories(temp.resolve("testbed"));
        Path input = Files.writeString(temp.resolve("input.json"),
                PublicBenchmarkAgentInputTest.valid("react").replace("\"maxLlmCalls\":16", "\"maxLlmCalls\":1"),
                StandardCharsets.UTF_8);
        Path work = Files.createDirectories(temp.resolve("work"));
        Path output = Files.createDirectories(temp.resolve("output"));

        int exit = PublicBenchmarkAgentMain.run(arguments(input, repository, work, output),
                System.out, System.err);

        assertEquals(3, exit);
        assertTrue(Files.isRegularFile(output.resolve("agent-result.json")));
        assertTrue(Files.isRegularFile(output.resolve("usage.json")));
        assertTrue(Files.isRegularFile(output.resolve("trace.json")));
    }

    private static String[] arguments(Path input, Path repository, Path work, Path output) {
        return new String[]{"--input", input.toString(), "--repo", repository.toString(),
                "--work-dir", work.toString(), "--output-dir", output.toString()};
    }
}
