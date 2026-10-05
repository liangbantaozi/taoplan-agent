package com.paicli.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublicBenchmarkAgentPipelineRunnerTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path temp;

    @Test
    void baselineExportUsesRestrictedFreshContainerAndVerifiesTrustedCommit() throws Exception {
        Path baseline = Files.createDirectories(temp.resolve("baseline-export"));
        List<String> command = PublicBenchmarkCandidateCollector.baselineExportCommand(
                baseline, "trusted-verifier:image", "taoplan-public-collector-trial789");
        String joined = String.join(" ", command);

        assertFalse(command.contains("--rm"));
        assertTrue(command.contains("--pull=never"));
        assertTrue(joined.contains("--name taoplan-public-collector-trial789"));
        assertTrue(joined.contains("--network none"));
        assertTrue(joined.contains("--read-only"));
        assertTrue(joined.contains("--entrypoint bash"));
        assertTrue(joined.contains("set -euo pipefail"));
        assertTrue(joined.contains("find /testbed -mindepth 1 -maxdepth 1 ! -name .git"));
        assertFalse(joined.contains("-cf - ."));
        assertTrue(joined.contains("--touch --no-same-owner --no-same-permissions"));
        assertTrue(joined.contains("--no-overwrite-dir"));
        assertTrue(joined.contains(PublicBenchmarkCandidateCollector.BASE_COMMIT));
        assertTrue(joined.contains("src=" + baseline.toAbsolutePath().normalize()));
        assertFalse(joined.contains("trial/workspace"));
    }

    @Test
    void collectorExportsNonemptyAtomicPatchOnlyAfterMockToolEvidence() throws Exception {
        Fixture fixture = fixture("gson/src/main/java/com/google/gson/GsonBuilder.java");
        Path source = fixture.repository().resolve("gson/src/main/java/com/google/gson/GsonBuilder.java");
        Files.writeString(source, Files.readString(source) + "// plumbing marker\n", StandardCharsets.UTF_8);
        Path patch = temp.resolve("candidate.patch");
        Path evidence = temp.resolve("collector-evidence.json");

        PublicBenchmarkAgentPipelineRunner.CollectorEvidence collected =
                PublicBenchmarkAgentPipelineRunner.collectCandidate(
                        fixture.baseline(), fixture.workspaceMount(), fixture.agentOutput(), patch, evidence,
                        "trusted-verifier:image");

        assertEquals(1, collected.changedPaths().size());
        assertEquals("gson/src/main/java/com/google/gson/GsonBuilder.java", collected.changedPaths().get(0));
        assertTrue(Files.size(patch) > 0);
        assertTrue(Files.readString(patch).startsWith("diff --git "));
        assertFalse(Files.readString(patch).contains("warning:"));
        assertFalse(Files.exists(patch.resolveSibling(patch.getFileName() + ".tmp")));
        PublicBenchmarkRunner.validateCandidatePatch(patch);
        JsonNode json = JSON.readTree(evidence.toFile());
        assertTrue(json.path("allowedWriteToolEvent").asBoolean());
        assertEquals(0, json.path("realProviderCalls").asInt(-1));
        assertFalse(json.path("scoreEligible").asBoolean(true));
        assertEquals("trusted-image-baseline-file-comparison", json.path("source").asText());
        assertEquals(PublicBenchmarkCandidateCollector.BASE_COMMIT, json.path("baselineCommit").asText());
        assertFalse(json.path("candidateGitMetadataConsulted").asBoolean(true));
    }

    @Test
    void collectorRejectsTestAndBuildTamperingBeforePatchCreation() throws Exception {
        Fixture testFixture = fixture("gson/src/test/java/com/google/gson/GsonBuilderTest.java");
        Path test = testFixture.repository().resolve("gson/src/test/java/com/google/gson/GsonBuilderTest.java");
        Files.writeString(test, Files.readString(test) + "// tamper\n");
        Path testPatch = temp.resolve("test-tamper.patch");
        assertThrows(IllegalArgumentException.class, () ->
                PublicBenchmarkAgentPipelineRunner.collectCandidate(testFixture.baseline(),
                        testFixture.workspaceMount(), testFixture.agentOutput(), testPatch,
                        temp.resolve("test-evidence.json"), "trusted-verifier:image"));
        assertFalse(Files.exists(testPatch));

        Fixture buildFixture = fixture("pom.xml");
        Files.writeString(buildFixture.repository().resolve("pom.xml"), "<project>tampered</project>\n");
        Path buildPatch = temp.resolve("build-tamper.patch");
        assertThrows(IllegalArgumentException.class, () ->
                PublicBenchmarkAgentPipelineRunner.collectCandidate(buildFixture.baseline(),
                        buildFixture.workspaceMount(), buildFixture.agentOutput(), buildPatch,
                        temp.resolve("build-evidence.json"), "trusted-verifier:image"));
        assertFalse(Files.exists(buildPatch));
    }

    @Test
    void collectorDoesNotExecuteOrConsultCandidateGitConfiguration() throws Exception {
        Fixture fixture = fixture("gson/src/main/java/com/google/gson/GsonBuilder.java");
        Path marker = temp.resolve("host-git-config-executed.marker");
        Files.writeString(fixture.repository().resolve(".git/config"), """
                [core]
                    fsmonitor = powershell -NoProfile -Command \"Set-Content '%s' executed\"
                [diff]
                    external = powershell -NoProfile -Command \"Set-Content '%s' executed\"
                """.formatted(marker, marker));
        Path source = fixture.repository().resolve("gson/src/main/java/com/google/gson/GsonBuilder.java");
        Files.writeString(source, Files.readString(source) + "// safe comparison\n");

        PublicBenchmarkAgentPipelineRunner.collectCandidate(fixture.baseline(), fixture.workspaceMount(),
                fixture.agentOutput(), temp.resolve("malicious-config.patch"),
                temp.resolve("malicious-config-evidence.json"), "trusted-verifier:image");

        assertFalse(Files.exists(marker));
    }

    @Test
    void collectorRejectsEmptyChangeBeforePatchCreation() throws Exception {
        Fixture fixture = fixture("gson/src/main/java/com/google/gson/GsonBuilder.java");
        Path patch = temp.resolve("empty.patch");
        assertThrows(IllegalArgumentException.class, () ->
                PublicBenchmarkAgentPipelineRunner.collectCandidate(fixture.baseline(),
                        fixture.workspaceMount(), fixture.agentOutput(), patch,
                        temp.resolve("empty-evidence.json"), "trusted-verifier:image"));
        assertFalse(Files.exists(patch));
    }

    @Test
    void collectorToleratesUnchangedSpacedPathButRejectsChangedSpacedPath() throws Exception {
        Fixture fixture = fixture("gson/src/main/java/com/google/gson/GsonBuilder.java");
        String spaced = "gson/src/main/java/com/google/gson/Spaced Name.java";
        Files.writeString(fixture.repository().resolve(spaced), "class Spaced {}\n");
        Files.writeString(fixture.baseline().resolve(spaced), "class Spaced {}\n");
        Path source = fixture.repository().resolve("gson/src/main/java/com/google/gson/GsonBuilder.java");
        Files.writeString(source, Files.readString(source) + "// marker\n");

        var collected = PublicBenchmarkCandidateCollector.collect(fixture.baseline(), fixture.workspaceMount());
        assertEquals(List.of("gson/src/main/java/com/google/gson/GsonBuilder.java"), collected.changedPaths());
        assertFalse(new String(collected.patch(), StandardCharsets.UTF_8).contains("Spaced Name"));

        Files.writeString(fixture.repository().resolve(spaced), "class Spaced { int x; }\n");
        Path patch = temp.resolve("spaced.patch");
        assertThrows(IllegalArgumentException.class, () ->
                PublicBenchmarkAgentPipelineRunner.collectCandidate(fixture.baseline(),
                        fixture.workspaceMount(), fixture.agentOutput(), patch,
                        temp.resolve("spaced-evidence.json"), "trusted-verifier:image"));
        assertFalse(Files.exists(patch));
    }

    @Test
    void collectorRejectsOversizedChangedSourceBeforePatchCreation() throws Exception {
        Fixture fixture = fixture("gson/src/main/java/com/google/gson/GsonBuilder.java");
        Path source = fixture.repository().resolve("gson/src/main/java/com/google/gson/GsonBuilder.java");
        Files.write(source, new byte[(int) PublicBenchmarkRunner.MAX_CANDIDATE_PATCH_BYTES + 1]);
        Path patch = temp.resolve("oversized.patch");

        assertThrows(IllegalArgumentException.class, () ->
                PublicBenchmarkAgentPipelineRunner.collectCandidate(fixture.baseline(),
                        fixture.workspaceMount(), fixture.agentOutput(), patch,
                        temp.resolve("oversized-evidence.json"), "trusted-verifier:image"));
        assertFalse(Files.exists(patch));
    }

    @Test
    void failedAgentBlocksCollectorAndVerifier() throws Exception {
        Path task = Files.createDirectories(temp.resolve("public-task"));
        Files.writeString(task.resolve("task.yaml"), """
                instance_id: google__gson-2479
                base_commit: 4dfae77af3d543bea2782f85a154cc070290f086
                repo: google/gson
                """);
        Files.writeString(task.resolve("problem_statement.md"), "safe plumbing test");
        PublicBenchmarkRunner verifier = new PublicBenchmarkRunner((command, timeout, name) -> {
            throw new AssertionError("verifier must not run after Agent failure");
        });
        PublicBenchmarkAgentPipelineRunner runner = new PublicBenchmarkAgentPipelineRunner(
                (command, timeout, name) ->
                        new PublicBenchmarkAgentPipelineRunner.AgentCommandResult(7, false, "agent failed"),
                verifier, (command, timeout) -> new PublicBenchmarkRunner.DockerControlResult(0, IMAGE_ID),
                PublicBenchmarkCandidateCollector.Limits.defaults());

        PublicBenchmarkAgentPipelineRunner.PipelineResult result = runner.run(task,
                temp.resolve("pipeline-work"), "agent:image", "verifier:image", EvalMode.REACT,
                Duration.ofSeconds(5), Duration.ofSeconds(5), 1024);

        assertEquals(7, result.agentExitCode());
        assertEquals("not_started", result.collectorStatus());
        assertEquals(null, result.verifierResult());
        JsonNode input = JSON.readTree(result.runDirectory().resolve("agent-input/task-input.json").toFile());
        assertEquals(7, input.size(), "Retained Gson images reject extra v2 fields");
        assertFalse(input.has("productionRoots"));
        assertFalse(input.has("smokeSource"));
    }

    private static final String IMAGE_ID = "sha256:" + "a".repeat(64);
    private static final String SOURCE = "gson/src/main/java/com/google/gson/GsonBuilder.java";

    @Test
    void collectionCombinedBudgetsAcceptExactBoundaryAndRejectOneLess() throws Exception {
        Fixture f = fixture(SOURCE);
        Files.writeString(f.repository().resolve(SOURCE), "class Changed {}\n");
        // A skipped .git subtree contributes just its directory, regardless of its contents.
        Files.writeString(f.repository().resolve(".git/ignored"), "x".repeat(1000));
        var generous = new PublicBenchmarkCandidateCollector.Limits(100, 100, 10000, 1);
        var result = PublicBenchmarkCandidateCollector.collect(f.baseline(), f.workspaceMount(), generous, () -> 0L);
        var u = result.usage();
        assertEquals(2, u.files());
        assertEquals(Files.size(f.baseline().resolve(SOURCE)) + Files.size(f.repository().resolve(SOURCE)), u.bytes());
        var exact = new PublicBenchmarkCandidateCollector.Limits(u.entries(), u.files(), u.bytes(), 1);
        assertEquals(u, PublicBenchmarkCandidateCollector.collect(f.baseline(), f.workspaceMount(), exact, () -> 0L).usage());
        for (var limit : List.of(
                new PublicBenchmarkCandidateCollector.Limits(u.entries() - 1, u.files(), u.bytes(), 1),
                new PublicBenchmarkCandidateCollector.Limits(u.entries(), u.files() - 1, u.bytes(), 1),
                new PublicBenchmarkCandidateCollector.Limits(u.entries(), u.files(), u.bytes() - 1, 1))) {
            assertTrue(assertThrows(IllegalArgumentException.class, () ->
                    PublicBenchmarkCandidateCollector.collect(f.baseline(), f.workspaceMount(), limit, () -> 0L))
                    .getMessage().contains("budget exceeded"));
        }
    }

    @Test
    void directoryEntriesAndBaselineBytesAreBoundedBeforeCandidateComparison() throws Exception {
        Fixture f = fixture(SOURCE);
        Files.createDirectories(f.baseline().resolve("empty/a/b"));
        var entries = new PublicBenchmarkCandidateCollector.Limits(1, 100, 10000, 1000);
        assertTrue(assertThrows(IllegalArgumentException.class, () ->
                PublicBenchmarkCandidateCollector.collect(f.baseline(), f.workspaceMount(), entries, () -> 0L))
                .getMessage().contains("entry budget"));
        var bytes = new PublicBenchmarkCandidateCollector.Limits(100, 100, 1, 1000);
        assertTrue(assertThrows(IllegalArgumentException.class, () ->
                PublicBenchmarkCandidateCollector.collect(f.baseline(), f.workspaceMount(), bytes, () -> 0L))
                .getMessage().contains("byte budget"));
    }

    @Test
    void injectedClockChecksElapsedBoundaryAndFinalHashWithoutSleeping() throws Exception {
        Fixture f = fixture(SOURCE);
        Files.writeString(f.repository().resolve(SOURCE), "class Changed {}\n");
        var limits = new PublicBenchmarkCandidateCollector.Limits(100, 100, 10000, 1);
        int[] ticks = {0};
        PublicBenchmarkCandidateCollector.collect(f.baseline(), f.workspaceMount(), limits,
                () -> ticks[0]++ == 0 ? 0L : 1_000_000L);
        int totalCalls = ticks[0];
        ticks[0] = 0;
        assertTrue(assertThrows(IllegalArgumentException.class, () ->
                PublicBenchmarkCandidateCollector.collect(f.baseline(), f.workspaceMount(), limits,
                        () -> ++ticks[0] == totalCalls ? 1_000_001L : 0L))
                .getMessage().contains("elapsed time"));
        ticks[0] = 0;
        assertThrows(IllegalArgumentException.class, () ->
                PublicBenchmarkCandidateCollector.collect(f.baseline(), f.workspaceMount(), limits,
                        () -> ticks[0]++ == 0 ? 0L : 1_000_001L));
    }

    @Test
    void missingImageBlocksAllContainers() throws Exception {
        Path task = pipelineTask();
        var runner = new PublicBenchmarkAgentPipelineRunner((command, timeout, name) -> {
            throw new AssertionError("no container may start");
        }, new PublicBenchmarkRunner(), (command, timeout) ->
                new PublicBenchmarkRunner.DockerControlResult(1, "missing"),
                PublicBenchmarkCandidateCollector.Limits.defaults());
        var result = runner.run(task, temp.resolve("missing-image"), "agent:tag", "verifier:tag",
                EvalMode.REACT, Duration.ofSeconds(5), Duration.ofSeconds(5), 1024);
        assertTrue(result.agentStatus().startsWith("image resolution failed"));
        assertEquals(null, result.verifierResult());
    }

    @Test
    void tagChangesCannotChangeCollectorOrVerifierImage() throws Exception {
        var result = syntheticPipeline(PublicBenchmarkCandidateCollector.Limits.defaults(), true);
        assertEquals("completed", result.agentStatus());
        assertEquals("collected", result.collectorStatus());
        JsonNode summary = JSON.readTree(result.runDirectory().resolve("pipeline-summary.json").toFile());
        assertEquals("verifier:tag", summary.path("verifierImage").path("requestedReference").asText());
        assertEquals(IMAGE_ID, summary.path("verifierImage").path("imageId").asText());
        JsonNode evidence = JSON.readTree(result.runDirectory().resolve("collector-evidence.json").toFile());
        assertEquals(IMAGE_ID, evidence.path("baselineImageId").asText());
    }

    @Test
    void collectionBudgetFailureBlocksVerifierAndPatch() throws Exception {
        var result = syntheticPipeline(new PublicBenchmarkCandidateCollector.Limits(1, 1, 1, 1000), false);
        assertTrue(result.collectorStatus().contains("budget exceeded"));
        assertEquals(null, result.verifierResult());
        assertFalse(Files.exists(result.runDirectory().resolve("candidate.patch")));
        assertFalse(Files.exists(result.runDirectory().resolve("verifier-work")));
    }

    private PublicBenchmarkAgentPipelineRunner.PipelineResult syntheticPipeline(
            PublicBenchmarkCandidateCollector.Limits limits, boolean expectVerifier) throws Exception {
        int[] inspections = {0};
        int[] executions = {0};
        var verifier = new PublicBenchmarkRunner((command, timeout, name) -> {
            assertTrue(expectVerifier, "budget failure must block verifier");
            assertTrue(command.contains(IMAGE_ID));
            assertFalse(command.contains("verifier:tag"));
            return new PublicBenchmarkRunner.CommandResult(0, false, "");
        }, (command, timeout) -> { throw new AssertionError("verifier must reuse pinned identity"); });
        var runner = new PublicBenchmarkAgentPipelineRunner((command, timeout, name) -> {
            assertTrue(command.contains(IMAGE_ID));
            assertTrue(command.contains("--pull=never"));
            assertFalse(command.contains("agent:tag"));
            assertFalse(command.contains("verifier:tag"));
            assertEquals(2, inspections[0], "resolve both images before any execution");
            if (executions[0]++ == 0) {
                Path workspace = mountSource(command, "/workspace");
                Path source = workspace.resolve("trial/workspace/" + SOURCE);
                Files.createDirectories(source.getParent());
                Files.writeString(source, "class Changed {}\n");
                Path output = mountSource(command, "/output");
                Files.writeString(output.resolve("agent-result.json"),
                        "{\"runStatus\":\"completed\",\"backend\":\"mock\",\"scoreEligible\":false,\"realProviderCalls\":0}");
                Files.writeString(output.resolve("usage.json"), "{\"backend\":\"mock\",\"realProviderCalls\":0}");
                Files.writeString(output.resolve("trace.json"),
                        "{\"toolEvents\":[{\"toolName\":\"write_file\",\"outcome\":\"allow\"}]}");
            } else {
                Path source = mountSource(command, "/baseline").resolve(SOURCE);
                Files.createDirectories(source.getParent());
                Files.writeString(source, "class Before {}\n");
            }
            return new PublicBenchmarkAgentPipelineRunner.AgentCommandResult(0, false, "");
        }, verifier, (command, timeout) -> new PublicBenchmarkRunner.DockerControlResult(0,
                inspections[0]++ < 2 ? IMAGE_ID : "sha256:" + "b".repeat(64)), limits);
        var result = runner.run(pipelineTask(), temp.resolve("pipeline-" + System.nanoTime()),
                "agent:tag", "verifier:tag", EvalMode.REACT, Duration.ofSeconds(5), Duration.ofSeconds(5), 1024);
        assertEquals(2, inspections[0]);
        assertEquals(2, executions[0]);
        return result;
    }

    private static Path mountSource(List<String> command, String destination) {
        String mount = command.stream().filter(v -> v.endsWith(",dst=" + destination)).findFirst().orElseThrow();
        return Path.of(mount.substring("type=bind,src=".length(), mount.indexOf(",dst=")));
    }

    private Path pipelineTask() throws Exception {
        Path task = Files.createDirectories(temp.resolve("task-" + System.nanoTime()));
        Files.writeString(task.resolve("task.yaml"), "instance_id: google__gson-2479\nbase_commit: "
                + PublicBenchmarkCandidateCollector.BASE_COMMIT + "\nrepo: google/gson\n");
        Files.writeString(task.resolve("problem_statement.md"), "safe plumbing");
        Files.writeString(task.resolve("test.patch"), "test");
        return task;
    }

    private Fixture fixture(String trackedPath) throws Exception {
        Path root = Files.createDirectory(temp.resolve("fixture-" + System.nanoTime()));
        Path workspaceMount = Files.createDirectories(root.resolve("agent-workspace"));
        Path repository = Files.createDirectories(workspaceMount.resolve("trial/workspace"));
        Path tracked = repository.resolve(trackedPath);
        Files.createDirectories(tracked.getParent());
        Files.writeString(tracked, trackedPath.endsWith(".java")
                ? "package com.google.gson;\nclass Fixture {}\n" : "<project/>\n");
        run(repository, "git", "init");
        run(repository, "git", "config", "user.email", "eval@example.invalid");
        run(repository, "git", "config", "user.name", "Eval Fixture");
        run(repository, "git", "add", ".");
        run(repository, "git", "commit", "-m", "base");
        Path baseline = Files.createDirectories(root.resolve("trusted-image-baseline"));
        EvalTrialRunner.copyTree(repository, baseline);

        Path output = Files.createDirectories(root.resolve("agent-output"));
        Files.writeString(output.resolve("agent-result.json"),
                "{\"runStatus\":\"completed\",\"backend\":\"mock\",\"scoreEligible\":false,\"realProviderCalls\":0}");
        Files.writeString(output.resolve("usage.json"),
                "{\"backend\":\"mock\",\"realProviderCalls\":0}");
        Files.writeString(output.resolve("trace.json"),
                "{\"toolEvents\":[{\"toolName\":\"write_file\",\"outcome\":\"allow\"}]}");
        return new Fixture(baseline, workspaceMount, repository, output);
    }

    private static void run(Path directory, String... command) throws Exception {
        Process process = new ProcessBuilder(command).directory(directory.toFile())
                .redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
    }

    private record Fixture(Path baseline, Path workspaceMount, Path repository, Path agentOutput) {}
}
