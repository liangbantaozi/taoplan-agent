package com.paicli.eval;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublicBenchmarkAgentRunnerTest {
    @TempDir Path temp;

    @Test
    void preparesOfflineNonRootResourceLimitedCommandWithoutExecutingDocker() throws Exception {
        PublicBenchmarkAgentRunner.PreparedRun prepared = PublicBenchmarkAgentRunner.prepare(request());
        List<String> command = prepared.command();

        assertEquals("docker", command.get(0));
        assertTrue(command.contains("--pull=never"));
        assertFalse(command.contains("--rm"));
        assertOption(command, "--name", prepared.containerName());
        assertTrue(prepared.containerName().startsWith("taoplan-public-agent-"));
        assertOption(command, "--network", "none");
        assertOption(command, "--user", "65532:65532");
        assertOption(command, "--cap-drop", "ALL");
        assertOption(command, "--security-opt", "no-new-privileges:true");
        assertOption(command, "--cpus", "2.0");
        assertOption(command, "--memory", Long.toString(4L * 1024 * 1024 * 1024));
        assertOption(command, "--pids-limit", "256");
        assertOption(command, "--workdir", PublicBenchmarkAgentRunner.CONTAINER_REPOSITORY);
        assertTrue(command.contains("--read-only"));
        assertTrue(command.contains("--tmpfs"));
        assertTrue(command.contains("agent-java17:locked"));
        assertTrue(command.contains("com.paicli.eval.PublicBenchmarkAgentMain"));
        assertFalse(command.contains("com.paicli.eval.EvalMain"));
        assertFalse(command.contains("--backend"));
        assertEquals(Duration.ofMinutes(10), prepared.timeout());
    }

    @Test
    void exposesOnlySanitizedTaskInputReadOnlyAndDedicatedWritableDirectories() throws Exception {
        PublicBenchmarkAgentRunner.Request request = request();
        String joined = String.join(" ", PublicBenchmarkAgentRunner.prepare(request).command());

        assertTrue(joined.contains(request.sanitizedTaskInput().toRealPath()
                + ",dst=" + PublicBenchmarkAgentRunner.CONTAINER_TASK_INPUT + ",readonly"));
        assertTrue(joined.contains(request.workspace().toRealPath()
                + ",dst=" + PublicBenchmarkAgentRunner.CONTAINER_WORKSPACE));
        assertFalse(joined.contains("/workspace:rw,exec"));
        assertTrue(joined.contains(request.output().toRealPath()
                + ",dst=" + PublicBenchmarkAgentRunner.CONTAINER_OUTPUT));
        assertFalse(joined.contains("gold.patch"));
        assertFalse(joined.contains("test.patch"));
        assertFalse(joined.contains("task-dir"));
        assertFalse(joined.contains("docker.sock"));
        assertFalse(joined.contains(".env"));
    }

    @Test
    void doesNotInheritHostEnvironmentAndRejectsCredentialVariables() throws Exception {
        List<String> command = PublicBenchmarkAgentRunner.prepare(request()).command();
        assertTrue(command.contains("--env=LANG=C.UTF-8"));
        assertTrue(command.stream().filter(value -> value.startsWith("--env=")).allMatch(value -> value.contains("=")));
        assertFalse(command.stream().anyMatch(value -> value.contains("PATH=")));
        assertFalse(command.stream().anyMatch(value -> value.contains("API_KEY")));

        PublicBenchmarkAgentRunner.Request dangerous = withEnvironment(Map.of("GLM_API_KEY", "secret"));
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentRunner.prepare(dangerous));
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentRunner.prepare(
                withEnvironment(Map.of("PATH", System.getenv().getOrDefault("PATH", "host-path")))));
    }

    @Test
    void rejectsGoldHiddenTestsPatchesAndWritableInputOverlap() throws Exception {
        Path gold = Files.writeString(temp.resolve("gold.patch"), "hidden", StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentRunner.prepare(withInput(gold)));

        Path testPatch = Files.writeString(temp.resolve("test.patch"), "hidden", StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentRunner.prepare(withInput(testPatch)));

        PublicBenchmarkAgentRunner.Request original = request();
        Path nestedInput = original.output().resolve("task-input.json");
        writeInput(nestedInput, "react");
        PublicBenchmarkAgentRunner.Request overlapping = new PublicBenchmarkAgentRunner.Request(
                nestedInput, original.workspace(), original.output(), original.image(),
                original.timeout(), original.limits(), original.environment());
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentRunner.prepare(overlapping));
    }

    @Test
    void rejectsBroadSensitiveAndOverlappingMounts() throws Exception {
        PublicBenchmarkAgentRunner.Request original = request();
        Path repository = Path.of(System.getProperty("user.dir"));
        PublicBenchmarkAgentRunner.Request hostRepositoryOutput = new PublicBenchmarkAgentRunner.Request(
                original.sanitizedTaskInput(), original.workspace(), repository, original.image(), original.timeout(),
                original.limits(), original.environment());
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentRunner.prepare(hostRepositoryOutput));
    }

    @Test
    void rejectsWritableMountThatExposesBenchmarkTaskDirectory() throws Exception {
        PublicBenchmarkAgentRunner.Request original = request();
        Files.writeString(original.output().resolve("gold.patch"), "hidden", StandardCharsets.UTF_8);
        Files.writeString(original.output().resolve("test.patch"), "hidden", StandardCharsets.UTF_8);

        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentRunner.prepare(original));
    }

    @Test
    void rejectsInvalidImageTimeoutPathsAndResourceLimits() throws Exception {
        PublicBenchmarkAgentRunner.Request original = request();
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentRunner.prepare(copy(original,
                "--privileged", original.timeout(), original.limits())));
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentRunner.prepare(copy(original,
                original.image(), Duration.ZERO, original.limits())));
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentRunner.prepare(copy(original,
                original.image(), original.timeout(), new PublicBenchmarkAgentRunner.ResourceLimits(0, 1024, 0))));

        PublicBenchmarkAgentRunner.Request missingInput = withInput(temp.resolve("missing.json"));
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentRunner.prepare(missingInput));

        Path commaWorkspace = Files.createDirectories(temp.resolve("workspace,extra-option"));
        PublicBenchmarkAgentRunner.Request unsafeMount = new PublicBenchmarkAgentRunner.Request(
                original.sanitizedTaskInput(), commaWorkspace, original.output(), original.image(),
                original.timeout(), original.limits(), original.environment());
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentRunner.prepare(unsafeMount));
    }

    private PublicBenchmarkAgentRunner.Request request() throws Exception {
        Path input = temp.resolve("task-input.json");
        if (!Files.exists(input)) writeInput(input, "react");
        Path output = Files.createDirectories(temp.resolve("agent-output"));
        Path workspace = Files.createDirectories(temp.resolve("agent-workspace"));
        return new PublicBenchmarkAgentRunner.Request(input, workspace, output, "agent-java17:locked",
                Duration.ofMinutes(10),
                PublicBenchmarkAgentRunner.ResourceLimits.defaults(), Map.of("LANG", "C.UTF-8"));
    }

    private PublicBenchmarkAgentRunner.Request withEnvironment(Map<String, String> environment) throws Exception {
        PublicBenchmarkAgentRunner.Request original = request();
        return new PublicBenchmarkAgentRunner.Request(original.sanitizedTaskInput(),
                original.workspace(), original.output(), original.image(), original.timeout(), original.limits(), environment);
    }

    private PublicBenchmarkAgentRunner.Request withInput(Path input) throws Exception {
        PublicBenchmarkAgentRunner.Request original = request();
        return new PublicBenchmarkAgentRunner.Request(input, original.workspace(), original.output(),
                original.image(), original.timeout(), original.limits(), original.environment());
    }

    private static PublicBenchmarkAgentRunner.Request copy(PublicBenchmarkAgentRunner.Request original,
                                                            String image, Duration timeout,
                                                            PublicBenchmarkAgentRunner.ResourceLimits limits) {
        return new PublicBenchmarkAgentRunner.Request(original.sanitizedTaskInput(),
                original.workspace(), original.output(), image, timeout, limits, original.environment());
    }

    private static void writeInput(Path path, String mode) throws Exception {
        Files.writeString(path, """
                {"instanceId":"google__gson-2479","problemStatement":"Inspect pom.xml for the plumbing smoke.",
                 "baseCommit":"0123456789abcdef0123456789abcdef01234567","repoSlug":"google/gson",
                 "scenario":"public-agent-smoke","mode":"%s",
                 "budget":{"maxLlmCalls":16,"maxTotalTokens":50000,"maxToolCalls":20,"maxElapsedMillis":120000}}
                """.formatted(mode), StandardCharsets.UTF_8);
    }

    private static void assertOption(List<String> command, String option, String value) {
        int index = command.indexOf(option);
        assertTrue(index >= 0, "missing option " + option);
        assertEquals(value, command.get(index + 1));
    }
    @Test void solveCreateIsNonTtyPinnedNoLogAndHasNoCredentialEnvironment()throws Exception {
        var f=PublicBenchmarkMainTest.fixture(temp.resolve("solve-create"));var workspace=Files.createDirectory(temp.resolve("solve-workspace"));
        var request=PublicBenchmarkModelBrokerTest.solveRequest(f,workspace);var prepared=PublicBenchmarkAgentRunner.prepareSolveCreate(request);
        var command=prepared.command();assertEquals("create",command.get(1));assertTrue(command.contains("--interactive"));
        assertFalse(command.contains("--tty"));assertFalse(command.contains("--rm"));assertTrue(command.contains("--pull=never"));
        assertOption(command,"--log-driver","none");assertOption(command,"--network","none");assertTrue(command.contains(PublicBenchmarkMainTest.AGENT));
        assertTrue(command.contains("com.paicli.eval.PublicBenchmarkAgentRunner$SolveBootstrap"));assertFalse(String.join(" ",command).contains("API_KEY"));
        assertFalse(Files.exists(workspace.resolve("trial")));
    }
    @Test void solvePrepareRejectsTagCredentialAndWrongDigest()throws Exception {
        var f=PublicBenchmarkMainTest.fixture(temp.resolve("solve-reject"));var workspace=Files.createDirectory(temp.resolve("reject-workspace"));
        var original=PublicBenchmarkModelBrokerTest.solveRequest(f,workspace);
        for(var invalid:List.of(new PublicBenchmarkAgentRunner.SolveRequest(f.inputFile(),workspace,"mutable:tag",original.timeout(),original.limits(),Map.of(),original.session(),original.identity(),original.inputDigest()),
                new PublicBenchmarkAgentRunner.SolveRequest(f.inputFile(),workspace,original.imageId(),original.timeout(),original.limits(),Map.of("GLM_API_KEY","synthetic"),original.session(),original.identity(),original.inputDigest()),
                new PublicBenchmarkAgentRunner.SolveRequest(f.inputFile(),workspace,original.imageId(),original.timeout(),original.limits(),Map.of(),original.session(),original.identity(),"0".repeat(64))))
            assertEquals("public_solve_prepare_rejected",assertThrows(IllegalArgumentException.class,()->PublicBenchmarkAgentRunner.prepareSolveCreate(invalid)).getMessage());
    }}
