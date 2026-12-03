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
        Path baselineFile = baseline.resolve(trackedPath);
        Files.createDirectories(baselineFile.getParent());
        Files.copy(tracked, baselineFile);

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
    @Test void injectedSolvePipelineUsesHostLedgerScopedPatchAndIndependentVerdict()throws Exception {
        var f=PublicBenchmarkMainTest.fixture(temp.resolve("solve-pipeline"));var plan=f.plan();
        var created=new java.util.concurrent.atomic.AtomicReference<List<String>>();var verifierCalls=new java.util.concurrent.atomic.AtomicInteger();
        var verifier=new PublicBenchmarkRunner((command,timeout,name)->{
            verifierCalls.incrementAndGet();assertTrue(command.contains(PublicBenchmarkMainTest.VERIFIER));
            String first="<testsuite><testcase classname='com.github.javaparser.ast.NodeTest' name='findNodeByRange'><failure/></testcase></testsuite>";
            String second="<testsuite><testcase classname='com.github.javaparser.ast.NodePositionTest' name='packageProtectedClassShouldHavePositionSet'/></testsuite>";
            String log="TAOPLAN_JUNIT "+java.util.Base64.getEncoder().encodeToString(first.getBytes(StandardCharsets.UTF_8))+"\nTAOPLAN_JUNIT "
                    +java.util.Base64.getEncoder().encodeToString(second.getBytes(StandardCharsets.UTF_8))+"\n";
            return new PublicBenchmarkRunner.CommandResult(1,false,log);
        },(command,timeout)->{throw new AssertionError("verifier uses already pinned identity");});
        PublicBenchmarkRunner.DockerControl control=(command,timeout)->{
            if(command.size()>2 && command.get(1).equals("image"))return new PublicBenchmarkRunner.DockerControlResult(0,command.get(command.size()-1));
            if(command.get(1).equals("create")){created.set(command);return new PublicBenchmarkRunner.DockerControlResult(0,"owned");}
            if(command.contains("--format={{json .}}")) {
                var request=PublicBenchmarkModelBrokerTest.solveRequest(f,plan.work().resolve("agent-workspace"));
                return new PublicBenchmarkRunner.DockerControlResult(0,PublicBenchmarkModelBrokerTest.inspection(request));
            }
            if(command.get(1).equals("run")) {
                String mount=command.get(command.indexOf("--mount")+1);String path=mount.substring("type=bind,src=".length(),mount.indexOf(",dst="));
                Path baseline=Path.of(path);Files.createDirectories(baseline.resolve(PublicBenchmarkMainTest.SOURCE).getParent());
                Files.copy(f.source().resolve(PublicBenchmarkMainTest.SOURCE),baseline.resolve(PublicBenchmarkMainTest.SOURCE));
            }
            return new PublicBenchmarkRunner.DockerControlResult(0,"false");
        };
        var transport=new PublicBenchmarkModelBrokerTest.Fake(request->new PublicBenchmarkModelBroker.Reply(
                new com.paicli.llm.LlmClient.ChatResponse("assistant","PRIVATE_RAW_MODEL_CANARY",null,7,3),new PublicBenchmarkModelProtocol.Usage(7L,3L,null)));
        var runner=new PublicBenchmarkAgentPipelineRunner((command,timeout,name)->{throw new AssertionError("old mock agent executor must not be used");},
                verifier,control,PublicBenchmarkCandidateCollector.Limits.defaults());
        var result=runner.runSolve(plan,transport,journalCommand->{
            var command=created.get();String session=command.get(command.indexOf("--session")+1);
            Path workspace=plan.work().resolve("agent-workspace");
            return new PublicBenchmarkModelBrokerTest.FakeAttach((in,out)->{
                try(var connection=new PublicBenchmarkModelProtocol.Connection(in,out,()->{try{in.close();out.close();}catch(Exception ignored){}});
                    var proxy=new PublicBenchmarkProxyLlm(connection,session,PublicBenchmarkMainTest.ID,5000)) {
                    proxy.chat(List.of(com.paicli.llm.LlmClient.Message.user(f.input().problemStatement())),f.tools());
                    Path candidate=workspace.resolve("trial/workspace/"+PublicBenchmarkMainTest.SOURCE);Files.createDirectories(candidate.getParent());
                    Files.writeString(candidate,"class Example { int answer=2; }\n");
                    Path local=workspace.resolve("trial/results/agent-result.json");Files.createDirectories(local.getParent());
                    var localJson=JSON.createObjectNode().put("schemaVersion","public-solve-result-v1").put("runStatus","completed")
                            .put("scoreEligible",false).put("evalVerdict","not_evaluated").putNull("realProviderCalls");
                    Files.write(local,JSON.writeValueAsBytes(localJson));proxy.finish();
                }
            },"PRIVATE_STDERR_CANARY".getBytes(StandardCharsets.UTF_8));
        },control);
        assertEquals("completed",result.flowStatus());assertEquals("public_solve_independently_verified",result.reason());
        assertFalse(result.scoreEligible());assertEquals(1,verifierCalls.get());assertEquals(1,result.usage().knownCalls());
        assertEquals(7,result.usage().knownInputTokens());assertEquals(0,result.usage().unknownCalls());
        assertEquals(List.of(PublicBenchmarkMainTest.SOURCE),result.changedPaths());assertTrue(Files.exists(result.candidatePatch()));
        assertEquals(EvalResult.EvalVerdict.FAIL,result.verifierResult().evalVerdict());
        var summary=JSON.readTree(result.runDirectory().resolve("pipeline-summary.json").toFile());assertEquals(0,summary.path("providerCalls").intValue());
        assertEquals("fail",summary.path("candidateVerdict").asText());assertTrue(summary.path("infrastructureAcceptance").asBoolean());
        for(String name:List.of("host-usage.jsonl","host-usage-summary.json","agent-status.json","pipeline-summary.json","execution-manifest.json"))
            assertFalse(Files.readString(result.runDirectory().resolve(name)).contains("CANARY"));
        assertFalse(Files.exists(result.runDirectory().resolve("agent-container.log")));
    }
    @Test void solvePipelinePassesTwoMinuteCallCapToBroker()throws Exception {
        var f=PublicBenchmarkMainTest.fixture(temp.resolve("call-cap"));
        var captured=new java.util.concurrent.atomic.AtomicReference<PublicBenchmarkModelBroker.Limits>();
        var runner=new PublicBenchmarkAgentPipelineRunner();
        try(var ignored=org.mockito.Mockito.mockStatic(PublicBenchmarkModelBroker.class,invocation->{
            assertEquals("runDocker",invocation.getMethod().getName());
            captured.set(invocation.getArgument(2));
            throw new java.io.IOException("synthetic broker stop");
        })){
            var result=runner.runSolve(f.plan(),new PublicBenchmarkModelBrokerTest.Fake(request->{
                throw new AssertionError("no model dispatch");
            }),command->{throw new AssertionError("no attach");},
                (command,timeout)->new PublicBenchmarkRunner.DockerControlResult(0,command.get(command.size()-1)));
            assertEquals("error",result.flowStatus());
            org.junit.jupiter.api.Assertions.assertNotNull(captured.get());
            assertEquals(120_000,captured.get().callMillis());
            assertEquals(f.contract().budget().maxElapsedMillis(),captured.get().elapsedMillis());
            var manifest=JSON.readTree(result.runDirectory().resolve("execution-manifest.json").toFile());
            var config=manifest.path("timeoutConfiguration");
            assertEquals(captured.get().callMillis(),config.path("callLimitMillis").longValue());
            assertEquals(captured.get().elapsedMillis(),config.path("agentElapsedLimitMillis").longValue());
            assertEquals(f.contract().outerTimeoutMillis(),config.path("outerLimitMillis").longValue());
            assertEquals(60_000,config.path("cleanupReserveMillis").longValue());
            assertEquals("min(callLimit,totalRemaining)",config.path("callDeadlineRule").asText());
            assertEquals("broker-serve-relative-monotonic",config.path("timingBasis").asText());
            org.junit.jupiter.api.Assertions.assertNull(result.candidatePatch());org.junit.jupiter.api.Assertions.assertNull(result.verifierResult());
        }
    }
    @Test void unknownHostUsageBlocksCollectorAndVerifierAndRemainsNull()throws Exception {
        var f=PublicBenchmarkMainTest.fixture(temp.resolve("unknown-usage"));var plan=f.plan();
        var created=new java.util.concurrent.atomic.AtomicReference<List<String>>();
        var collections=new java.util.concurrent.atomic.AtomicInteger();var verifications=new java.util.concurrent.atomic.AtomicInteger();
        PublicBenchmarkRunner.DockerControl control=(command,timeout)->{
            if(command.size()>2 && command.get(1).equals("image"))return new PublicBenchmarkRunner.DockerControlResult(0,command.get(command.size()-1));
            if(command.get(1).equals("create")){created.set(command);return new PublicBenchmarkRunner.DockerControlResult(0,"owned");}
            if(command.contains("--format={{json .}}"))return new PublicBenchmarkRunner.DockerControlResult(0,
                    PublicBenchmarkModelBrokerTest.inspection(PublicBenchmarkModelBrokerTest.solveRequest(f,plan.work().resolve("agent-workspace"))));
            if(command.get(1).equals("run"))collections.incrementAndGet();
            return new PublicBenchmarkRunner.DockerControlResult(0,"false");
        };
        var verifier=new PublicBenchmarkRunner((command,timeout,name)->{
            verifications.incrementAndGet();throw new AssertionError("unknown usage must block verifier");
        },control);
        var transport=new PublicBenchmarkModelBrokerTest.Fake(request->new PublicBenchmarkModelBroker.Reply(
                new com.paicli.llm.LlmClient.ChatResponse("assistant","PRIVATE_UNKNOWN_CANARY",null,0,0),
                new PublicBenchmarkModelProtocol.Usage(null,null,null))) {
            @Override public PublicBenchmarkModelBroker.HttpTrace newDiagnostic(){return new PublicBenchmarkModelBroker.HttpTrace();}
            @Override public PublicBenchmarkModelBroker.Reply call(PublicBenchmarkModelProtocol.Request request,PublicBenchmarkModelBroker.HttpTrace trace)throws Exception {
                trace.event(PublicBenchmarkModelBroker.HttpEvent.READ_BODY_ENTER);
                try{return call(request);}finally{trace.finished();}
            }
        };
        var runner=new PublicBenchmarkAgentPipelineRunner((command,timeout,name)->{
            throw new AssertionError("old mock executor must not run");
        },verifier,control,PublicBenchmarkCandidateCollector.Limits.defaults());
        var result=runner.runSolve(plan,transport,command->{
            var argv=created.get();String session=argv.get(argv.indexOf("--session")+1);
            return new PublicBenchmarkModelBrokerTest.FakeAttach((in,out)->{
                try(var connection=new PublicBenchmarkModelProtocol.Connection(in,out,()->{try{in.close();out.close();}catch(Exception ignored){}});
                    var proxy=new PublicBenchmarkProxyLlm(connection,session,PublicBenchmarkMainTest.ID,5000)) {
                    try {proxy.chat(List.of(com.paicli.llm.LlmClient.Message.user("authorized problem")),f.tools());}
                    catch(Exception expected) { }
                }
            },new byte[0]);
        },control);
        assertEquals("error",result.flowStatus());assertEquals(0,collections.get());assertEquals(0,verifications.get());
        assertTrue(result.agent().stopConfirmed());assertTrue(result.agent().processQuiescent());
        assertEquals(Boolean.TRUE,result.agent().finalBrokerQuiescent());
        assertEquals(1,result.agent().broker().callDiagnostics().size());
        assertEquals(PublicBenchmarkModelProtocol.Reason.USAGE,result.agent().broker().callDiagnostics().get(0).stopReason());
        var persistedAgent=JSON.readTree(result.runDirectory().resolve("agent-status.json").toFile());
        assertTrue(persistedAgent.path("finalBrokerQuiescent").asBoolean());
        assertEquals(1,persistedAgent.path("broker").path("callDiagnostics").size());
        assertEquals(1,persistedAgent.path("finalHttpDiagnostics").size());
        var terminalHttp=persistedAgent.path("broker").path("callDiagnostics").get(0).path("terminalHttpSnapshot");
        var finalHttp=persistedAgent.path("finalHttpDiagnostics").get(0);
        assertEquals(1,finalHttp.path("callId").asLong());assertTrue(finalHttp.path("snapshot").path("transportFinished").asBoolean());
        assertTrue(terminalHttp.path("transportFinished").asBoolean());assertEquals("READ_BODY_ENTER",terminalHttp.path("events").get(0).path("event").asText());
        assertFalse(persistedAgent.toString().contains("CANARY"));
        assertEquals(1,result.usage().unknownCalls());assertFalse(result.usage().complete());
        org.junit.jupiter.api.Assertions.assertNull(result.candidatePatch());org.junit.jupiter.api.Assertions.assertNull(result.verifierResult());
        var summary=JSON.readTree(result.runDirectory().resolve("pipeline-summary.json").toFile());
        assertTrue(summary.path("providerCalls").isNull());assertFalse(summary.path("infrastructureAcceptance").asBoolean());
        assertEquals("not_evaluated",summary.path("candidateVerdict").asText());
        assertFalse(Files.readString(result.runDirectory().resolve("host-usage.jsonl")).contains("CANARY"));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    @org.junit.jupiter.api.Timeout(15)
    void compositeWaitPersistsFrozenAndFinalAndBlocksScoring(boolean bodyWait)throws Exception {
        var f=PublicBenchmarkMainTest.fixture(temp.resolve("composite-"+bodyWait));
        var collections=new java.util.concurrent.atomic.AtomicInteger();var verifications=new java.util.concurrent.atomic.AtomicInteger();
        PublicBenchmarkRunner.DockerControl control=(command,timeout)->{
            if(command.get(1).equals("run"))collections.incrementAndGet();
            return new PublicBenchmarkRunner.DockerControlResult(0,command.get(command.size()-1));
        };
        var verifier=new PublicBenchmarkRunner((command,timeout,name)->{
            verifications.incrementAndGet();throw new AssertionError("unknown blocks verifier");
        },control);
        var runner=new PublicBenchmarkAgentPipelineRunner((command,timeout,name)->{throw new AssertionError("no old executor");},
            verifier,control,PublicBenchmarkCandidateCollector.Limits.defaults());
        try(var fake=new PublicBenchmarkModelBrokerTest.CompositeWait(bodyWait);
            // Only the Docker lifecycle seam is replaced; protocol, broker, adapter and journal are real.
            var mocked=org.mockito.Mockito.mockStatic(PublicBenchmarkModelBroker.class,org.mockito.Mockito.CALLS_REAL_METHODS)) {
            var frozen=new java.util.concurrent.atomic.AtomicReference<String>();
            mocked.when(()->PublicBenchmarkModelBroker.runDocker(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyList(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any())).thenAnswer(invocation->{
                PublicBenchmarkAgentRunner.SolveRequest request=invocation.getArgument(1);
                PublicBenchmarkModelBroker.Journal journal=invocation.getArgument(5);
                try(var attach=new AutoCloseableAttach(new PublicBenchmarkModelBrokerTest.FakeAttach((in,out)->{
                    try(var connection=new PublicBenchmarkModelProtocol.Connection(in,out,()->{});
                        var proxy=new PublicBenchmarkProxyLlm(connection,request.session(),request.identity(),5000)) {
                        var messages=List.of(com.paicli.llm.LlmClient.Message.user("synthetic authorized problem"));
                        proxy.chat(messages,f.tools());fake.secondDispatch();
                        assertThrows(PublicBenchmarkModelProtocol.BridgeException.class,()->proxy.chat(messages,f.tools()));
                    }
                },new byte[0]))) {
                    var process=attach.process;
                    try(var connection=new PublicBenchmarkModelProtocol.Connection(process.getInputStream(),process.getOutputStream(),()->{});
                        var broker=new PublicBenchmarkModelBroker(connection,request.session(),request.identity(),
                            new PublicBenchmarkModelBroker.Limits(5,10000,240000,120000,1000),f.tools(),fake,journal,fake.now::get)) {
                        var terminal=broker.serve();fake.assertFrozen(terminal);frozen.set(PublicBenchmarkModelProtocol.JSON.writeValueAsString(terminal));
                        fake.finishWait();PublicBenchmarkModelProtocolTest.awaitStopped(broker::quiescent);
                        fake.assertFinal(broker.finalHttpDiagnostics());assertEquals(frozen.get(),PublicBenchmarkModelProtocol.JSON.writeValueAsString(terminal));
                        assertTrue(process.waitFor(1,java.util.concurrent.TimeUnit.SECONDS));assertEquals(0,process.exitValue());
                        process.agent.join(1000);assertFalse(process.agent.isAlive());
                        return new PublicBenchmarkModelBroker.DockerSession(terminal,true,0,0,false,true,broker.quiescent(),broker.finalHttpDiagnostics());
                    }
                }
            });
            var result=runner.runSolve(f.plan(),fake,command->{throw new AssertionError("static lifecycle seam owns synthetic attach");},control);
            assertEquals("error",result.flowStatus());assertEquals(0,collections.get());assertEquals(0,verifications.get());assertFalse(result.scoreEligible());
            assertEquals(1,result.usage().knownCalls());assertEquals(1,result.usage().unknownCalls());assertFalse(result.usage().complete());
            assertEquals(3196,result.usage().knownInputTokens()+result.usage().knownOutputTokens());
            var status=JSON.readTree(result.runDirectory().resolve("agent-status.json").toFile());
            assertEquals(JSON.readTree(frozen.get()),status.path("broker"));
            var terminal=status.path("broker").path("callDiagnostics");var finals=status.path("finalHttpDiagnostics");
            assertEquals(2,terminal.size());assertEquals(2,finals.size());
            for(int i=0;i<2;i++){assertEquals(i+1,terminal.get(i).path("callId").asLong());assertEquals(i+1,finals.get(i).path("callId").asLong());}
            assertFalse(terminal.get(1).path("terminalHttpSnapshot").path("transportFinished").asBoolean());
            assertTrue(finals.get(1).path("snapshot").path("transportFinished").asBoolean());
            assertFalse(finals.get(0).path("snapshot").path("brokerCancelRequested").asBoolean());
            var summary=JSON.readTree(result.runDirectory().resolve("pipeline-summary.json").toFile());
            assertTrue(summary.path("providerCalls").isNull());assertTrue(summary.path("cost").isNull());assertFalse(summary.path("scoreEligible").asBoolean());
            assertEquals("not_evaluated",summary.path("candidateVerdict").asText());
            org.junit.jupiter.api.Assertions.assertNull(result.candidatePatch());org.junit.jupiter.api.Assertions.assertNull(result.verifierResult());
            var ledger=Files.readAllLines(result.runDirectory().resolve("host-usage.jsonl"));
            assertEquals(43,ledger.stream().map(line->{try{return JSON.readTree(line);}catch(Exception e){throw new AssertionError(e);}})
                .filter(node->node.path("state").asText().equals("COMPLETED_KNOWN")).findFirst().orElseThrow().path("cachedInputTokens").asLong());
            var unknown=JSON.readTree(ledger.get(ledger.size()-1));assertEquals("TERMINAL_UNKNOWN",unknown.path("state").asText());
            assertTrue(unknown.path("inputTokens").isNull());assertTrue(unknown.path("outputTokens").isNull());assertTrue(unknown.path("cachedInputTokens").isNull());
            for(String file:List.of("agent-status.json","host-usage.jsonl","pipeline-summary.json"))
                assertFalse(Files.readString(result.runDirectory().resolve(file)).contains("CANARY"));
        }
    }
    private static final class AutoCloseableAttach implements AutoCloseable {
        final PublicBenchmarkModelBrokerTest.FakeAttach process;
        AutoCloseableAttach(PublicBenchmarkModelBrokerTest.FakeAttach process){this.process=process;}
        public void close()throws InterruptedException{process.destroy();process.agent.join(1000);assertFalse(process.agent.isAlive());}
    }
    @Test void solvePreflightRevocationBlocksLauncherCollectorAndVerifier()throws Exception {
        var f=PublicBenchmarkMainTest.fixture(temp.resolve("revoked"));var plan=f.plan();
        var a=(com.fasterxml.jackson.databind.node.ObjectNode)PublicBenchmarkMain.smallJson(f.approvalFile());a.put("approved",false);f.approval(a);
        var runner=new PublicBenchmarkAgentPipelineRunner();var called=new java.util.concurrent.atomic.AtomicInteger();
        assertThrows(IllegalArgumentException.class,()->runner.runSolve(plan,new PublicBenchmarkModelBrokerTest.Fake(request->{called.incrementAndGet();return PublicBenchmarkModelBrokerTest.reply(1,1);}),
                command->{throw new AssertionError("no attach");},(command,timeout)->{throw new AssertionError("no Docker controls");}));
        assertEquals(0,called.get());assertFalse(Files.exists(f.work()));
    }
    @Test void scopeProjectionOmitsHiddenMaterialAndFullHashHonorsBudgets()throws Exception {
        var f=PublicBenchmarkMainTest.fixture(temp.resolve("projection"));
        Files.writeString(f.source().resolve("HIDDEN_TEST_MARKER.txt"),"PRIVATE_HIDDEN_CANARY");
        Path scope=Files.createDirectory(temp.resolve("scope"));PublicBenchmarkAgentPipelineRunner.projectSources(f.source(),scope,f.input());
        assertFalse(Files.exists(scope.resolve("HIDDEN_TEST_MARKER.txt")));assertEquals(PublicBenchmarkMainTest.ORIGINAL,Files.readString(scope.resolve(PublicBenchmarkMainTest.SOURCE)));
        assertThrows(IllegalArgumentException.class,()->PublicBenchmarkAgentPipelineRunner.fullTreeHash(f.source(),
                new PublicBenchmarkCandidateCollector.Limits(1,1,1,1000)));
    }}
