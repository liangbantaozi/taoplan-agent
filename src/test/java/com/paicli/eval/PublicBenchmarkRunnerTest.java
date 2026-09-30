package com.paicli.eval;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublicBenchmarkRunnerTest {
    @TempDir Path temp;

    @Test
    void goldControlRequiresThreeActuallyExecutedTests() throws Exception {
        Path task = taskDir();
        String passLine = "Running com.google.gson.GsonBuilderTest\n"
                + "Tests run: 1, Failures: 0, Errors: 0, Skipped: 0\n";
        PublicBenchmarkRunner runner = new PublicBenchmarkRunner((command, timeout) ->
                new PublicBenchmarkRunner.CommandResult(0, false, passLine.repeat(3)));

        EvalResult result = runner.run(task, temp.resolve("work"), "pilot-image",
                Duration.ofSeconds(5), 1024 * 1024);

        assertEquals(EvalResult.EvalVerdict.PASS, result.evalVerdict());
        assertTrue(result.reason().contains("3/3"));
        assertTrue(result.llmCalls().isEmpty());
        assertTrue(Files.isRegularFile(Path.of(result.evidence().get(0).summary())));
    }

    @Test
    void zeroTestsCannotPassEvenWhenCommandReturnsZero() throws Exception {
        PublicBenchmarkRunner runner = new PublicBenchmarkRunner((command, timeout) ->
                new PublicBenchmarkRunner.CommandResult(0, false,
                        "Tests run: 0, Failures: 0, Errors: 0, Skipped: 0\nBUILD SUCCESS"));

        EvalResult result = runner.run(taskDir(), temp.resolve("work-zero"), "pilot-image",
                Duration.ofSeconds(5), 1024 * 1024);

        assertEquals(EvalResult.EvalVerdict.FAIL, result.evalVerdict());
        assertTrue(result.reason().contains("executed selected tests=0/3"));
    }

    @Test
    void timeoutIsNotEvaluated() throws Exception {
        PublicBenchmarkRunner runner = new PublicBenchmarkRunner((command, timeout) ->
                new PublicBenchmarkRunner.CommandResult(-1, true, "partial"));
        EvalResult result = runner.run(taskDir(), temp.resolve("work-timeout"), "pilot-image",
                Duration.ofSeconds(5), 1024 * 1024);
        assertEquals(EvalResult.RunStatus.TIMEOUT, result.runStatus());
        assertEquals(EvalResult.EvalVerdict.NOT_EVALUATED, result.evalVerdict());
    }

    @Test
    void commandUsesEphemeralOfflineContainerAndReadOnlyPatches() throws Exception {
        var command = PublicBenchmarkRunner.dockerCommand(taskDir(), "pilot-image");
        assertEquals("docker", command.get(0));
        assertTrue(command.contains("--rm"));
        assertTrue(command.contains("none"));
        assertTrue(command.stream().anyMatch(value -> value.endsWith("gold.patch:/solution.patch:ro")));
        assertTrue(command.stream().anyMatch(value -> value.endsWith("test.patch:/test.patch:ro")));
        assertFalse(String.join(" ", command).contains("eval.sh"));
    }

    @Test
    void rejectsUnknownTask() throws Exception {
        Path task = taskDir();
        Files.writeString(task.resolve("task.yaml"), "instance_id: another-task\n", StandardCharsets.UTF_8);
        PublicBenchmarkRunner runner = new PublicBenchmarkRunner((command, timeout) -> {
            throw new AssertionError("must not execute");
        });
        assertThrows(IllegalArgumentException.class, () -> runner.run(task, temp.resolve("work-reject"),
                "pilot-image", Duration.ofSeconds(5), 1024));
    }

    @Test
    void mockCandidateUsesSeparateReadOnlySolutionPatch() throws Exception {
        Path task = taskDir();
        Path candidate = temp.resolve("captured-candidate.patch");
        Files.writeString(candidate, "candidate", StandardCharsets.UTF_8);
        String passBlock = "Running com.google.gson.GsonBuilderTest\n"
                + "Tests run: 1, Failures: 0, Errors: 0, Skipped: 0\n";
        PublicBenchmarkRunner runner = new PublicBenchmarkRunner((command, timeout) -> {
            assertTrue(command.stream().anyMatch(value ->
                    value.endsWith("captured-candidate.patch:/solution.patch:ro")));
            assertFalse(command.stream().anyMatch(value -> value.contains("gold.patch")));
            return new PublicBenchmarkRunner.CommandResult(0, false, passBlock.repeat(3));
        });

        EvalResult result = runner.run(task, temp.resolve("work-candidate"), "pilot-image",
                Duration.ofSeconds(5), 1024 * 1024,
                PublicBenchmarkRunner.Mode.MOCK_CANDIDATE, candidate);

        assertEquals("public-mock-candidate", result.mode());
        assertEquals(EvalResult.EvalVerdict.PASS, result.evalVerdict());
        assertTrue(result.reason().startsWith("mock candidate passed"));
    }

    private Path taskDir() throws Exception {
        Path task = Files.createDirectories(temp.resolve("task-" + System.nanoTime()));
        Files.writeString(task.resolve("task.yaml"), "instance_id: google__gson-2479\n", StandardCharsets.UTF_8);
        Files.writeString(task.resolve("gold.patch"), "gold", StandardCharsets.UTF_8);
        Files.writeString(task.resolve("test.patch"), "test", StandardCharsets.UTF_8);
        return task;
    }
}
