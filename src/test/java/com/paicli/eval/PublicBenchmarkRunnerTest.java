package com.paicli.eval;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublicBenchmarkRunnerTest {
    @TempDir Path temp;

    @Test void javaParserIncompleteClassReportsAreInfrastructureErrors() throws Exception {
        Path task = PublicBenchmarkTaskSpecTest.prepared(temp.resolve("javaparser-partial"), PublicBenchmarkTaskSpec.catalog().get(1));
        Files.writeString(task.resolve("gold.patch"), "gold");
        Files.writeString(task.resolve("test.patch"), "test");
        String partial = PublicBenchmarkTaskSpecTest.xmlReport("com.github.javaparser.ast.NodeTest", "findNodeByRange", "pass")
                + PublicBenchmarkTaskSpecTest.xmlReport("com.github.javaparser.ast.NodePositionTest", "packageProtectedClassShouldHavePositionSet", "pass");
        var runner = mockRunner((command, timeout, name) -> new PublicBenchmarkRunner.CommandResult(0, false, partial));
        var result = runner.run(task, temp.resolve("partial-work"), "image", Duration.ofSeconds(5), 1024 * 1024);
        assertEquals(EvalResult.RunStatus.ERROR, result.runStatus());
        assertEquals(EvalResult.EvalVerdict.NOT_EVALUATED, result.evalVerdict());
        assertEquals(EvalResult.ErrorCategory.INFRA_ERROR, result.errorCategory());
        assertTrue(result.reason().contains("frozen class test identities"));
    }

    @Test void javaParserFullReportsKeepBaselineControlAndCandidateVerdictsSeparate() throws Exception {
        Path task = PublicBenchmarkTaskSpecTest.prepared(temp.resolve("javaparser-full"), PublicBenchmarkTaskSpec.catalog().get(1));
        Files.writeString(task.resolve("gold.patch"), "gold");
        Files.writeString(task.resolve("test.patch"), "test");
        var passing = mockRunner((command, timeout, name) ->
                new PublicBenchmarkRunner.CommandResult(0, false, PublicBenchmarkTaskSpecTest.javaParserReports(false)));
        assertEquals(EvalResult.EvalVerdict.PASS, passing.run(task, temp.resolve("full-gold"), "image", Duration.ofSeconds(5), 1024 * 1024).evalVerdict());
        var failing = mockRunner((command, timeout, name) ->
                new PublicBenchmarkRunner.CommandResult(1, false, PublicBenchmarkTaskSpecTest.javaParserReports(true)));
        var baseline = failing.run(task, temp.resolve("full-baseline"), "image", Duration.ofSeconds(5), 1024 * 1024,
                PublicBenchmarkRunner.Mode.BASELINE, null);
        assertEquals(EvalResult.RunStatus.COMPLETED, baseline.runStatus());
        assertEquals(EvalResult.EvalVerdict.PASS, baseline.evalVerdict());
        var candidate = failing.run(task, temp.resolve("full-fail"), "image", Duration.ofSeconds(5), 1024 * 1024);
        assertEquals(EvalResult.RunStatus.COMPLETED, candidate.runStatus());
        assertEquals(EvalResult.EvalVerdict.FAIL, candidate.evalVerdict());
    }

    @Test
    void goldControlRequiresThreeActuallyExecutedTests() throws Exception {
        Path task = taskDir();
        String passLine = PublicBenchmarkTaskSpecTest.pilotReports(false);
        PublicBenchmarkRunner runner = mockRunner((command, timeout, containerName) ->
                new PublicBenchmarkRunner.CommandResult(0, false, passLine));

        EvalResult result = runner.run(task, temp.resolve("work"), "pilot-image",
                Duration.ofSeconds(5), 1024 * 1024);

        assertEquals(EvalResult.EvalVerdict.PASS, result.evalVerdict());
        assertTrue(result.reason().contains("3/3"));
        assertTrue(result.llmCalls().isEmpty());
        assertTrue(Files.isRegularFile(Path.of(result.evidence().get(0).summary())));
    }

    @Test
    void zeroTestsCannotPassEvenWhenCommandReturnsZero() throws Exception {
        PublicBenchmarkRunner runner = mockRunner((command, timeout, containerName) ->
                new PublicBenchmarkRunner.CommandResult(0, false,
                        "Tests run: 0, Failures: 0, Errors: 0, Skipped: 0\nBUILD SUCCESS"));

        EvalResult result = runner.run(taskDir(), temp.resolve("work-zero"), "pilot-image",
                Duration.ofSeconds(5), 1024 * 1024);

        assertEquals(EvalResult.EvalVerdict.NOT_EVALUATED, result.evalVerdict());
        assertEquals(EvalResult.ErrorCategory.INFRA_ERROR, result.errorCategory());
        assertTrue(result.reason().contains("executed selected tests=0/3"));
    }

    @Test
    void successfulTestCountIgnoresMavenAggregateDuplicate() {
        String output = """
                [INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.01 s -- in com.google.gson.GsonBuilderTest
                [INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0
                """;

        assertEquals(1, PublicBenchmarkRunner.countSuccessfulTests(output));
    }

    @Test
    void timeoutIsNotEvaluated() throws Exception {
        PublicBenchmarkRunner runner = mockRunner((command, timeout, containerName) ->
                new PublicBenchmarkRunner.CommandResult(-1, true, "partial"));
        EvalResult result = runner.run(taskDir(), temp.resolve("work-timeout"), "pilot-image",
                Duration.ofSeconds(5), 1024 * 1024);
        assertEquals(EvalResult.RunStatus.TIMEOUT, result.runStatus());
        assertEquals(EvalResult.EvalVerdict.NOT_EVALUATED, result.evalVerdict());
    }

    @Test
    void timeoutLifecycleStopsOnlyTrialContainerThenConfirmsItIsNotRunning() throws Exception {
        List<List<String>> commands = new ArrayList<>();
        PublicBenchmarkRunner.requireContainerStopped("taoplan-public-verifier-trial123", true,
                (command, timeout) -> {
                    commands.add(List.copyOf(command));
                    return command.get(1).equals("inspect")
                            ? new PublicBenchmarkRunner.DockerControlResult(0, "false\n")
                            : new PublicBenchmarkRunner.DockerControlResult(0, "trial123\n");
                });

        assertEquals(List.of("docker", "stop", "--time", "5",
                "taoplan-public-verifier-trial123"), commands.get(0));
        assertEquals(List.of("docker", "inspect", "--format={{.State.Running}}",
                "taoplan-public-verifier-trial123"), commands.get(1));
        assertFalse(commands.stream().flatMap(List::stream).anyMatch("rm"::equals));
    }

    @Test
    void lifecycleFailsClosedWhenStoppedStateCannotBeConfirmed() {
        assertThrows(IllegalStateException.class, () ->
                PublicBenchmarkRunner.requireContainerStopped("taoplan-public-agent-trial456", true,
                        (command, timeout) -> command.get(1).equals("inspect")
                                ? new PublicBenchmarkRunner.DockerControlResult(0, "true\n")
                                : new PublicBenchmarkRunner.DockerControlResult(0, "trial456\n")));
    }

    @Test
    void completedDockerCliStillStopsItsNamedContainerIfInspectFindsItRunning() throws Exception {
        List<List<String>> commands = new ArrayList<>();
        int[] inspections = {0};
        PublicBenchmarkRunner.requireContainerStopped("taoplan-public-agent-trial999", false,
                (command, timeout) -> {
                    commands.add(List.copyOf(command));
                    if (command.get(1).equals("inspect")) {
                        return new PublicBenchmarkRunner.DockerControlResult(0,
                                inspections[0]++ == 0 ? "true\n" : "false\n");
                    }
                    return new PublicBenchmarkRunner.DockerControlResult(0, "trial999\n");
                });

        assertEquals("inspect", commands.get(0).get(1));
        assertEquals(List.of("docker", "stop", "--time", "5",
                "taoplan-public-agent-trial999"), commands.get(1));
        assertEquals("inspect", commands.get(2).get(1));
    }

    @Test
    void dockerCliFailureIsInfrastructureNotCandidateFailure() throws Exception {
        PublicBenchmarkRunner runner = mockRunner((command, timeout, containerName) ->
                new PublicBenchmarkRunner.CommandResult(125, false,
                        "error waiting for container: unexpected EOF"));
        EvalResult result = runner.run(taskDir(), temp.resolve("work-docker-infra"), "pilot-image",
                Duration.ofSeconds(5), 1024 * 1024);
        assertEquals(EvalResult.RunStatus.ERROR, result.runStatus());
        assertEquals(EvalResult.EvalVerdict.NOT_EVALUATED, result.evalVerdict());
        assertEquals(EvalResult.ErrorCategory.INFRA_ERROR, result.errorCategory());
    }

    @Test
    void commandUsesEphemeralOfflineContainerAndReadOnlyPatches() throws Exception {
        var command = PublicBenchmarkRunner.dockerCommand(taskDir(), "pilot-image");
        assertEquals("docker", command.get(0));
        assertTrue(command.contains("--pull=never"));
        assertFalse(command.contains("--rm"));
        assertTrue(command.contains("--name"));
        int nameIndex = command.indexOf("--name");
        assertTrue(command.get(nameIndex + 1).startsWith("taoplan-public-verifier-"));
        assertFalse(command.get(nameIndex + 1).equals(
                PublicBenchmarkRunner.dockerCommand(taskDir(), "pilot-image")
                        .get(nameIndex + 1)));
        assertTrue(command.contains("none"));
        assertTrue(command.stream().anyMatch(value -> value.endsWith("gold.patch:/solution.patch:ro")));
        assertTrue(command.stream().anyMatch(value -> value.endsWith("test.patch:/test.patch:ro")));
        assertFalse(String.join(" ", command).contains("eval.sh"));
        String script = command.get(command.size() - 1);
        assertFalse(script.startsWith("set -e"));
        assertEquals(3, script.split("/usr/share/maven/bin/mvn", -1).length - 1);
        assertTrue(script.endsWith("exit $rc"));
        assertEquals("256", command.get(command.indexOf("--pids-limit") + 1));
    }

    @Test
    void gradleVerifierGetsLargerThreadBudgetOnly() throws Exception {
        var gradle = PublicBenchmarkTaskSpecTest.synthetic(PublicBenchmarkTaskSpec.catalog().get(4),
                "p.SwitchTest > race", "p.SwitchTest > normal");
        var command = PublicBenchmarkRunner.dockerCommand(taskDir(), taskDir().resolve("gold.patch"),
                "gradle-image", "taoplan-public-verifier-test", gradle);
        assertEquals("512", command.get(command.indexOf("--pids-limit") + 1));
        assertTrue(command.contains("none"));
        for (int i = 1; i < 4; i++) {
            var other = PublicBenchmarkTaskSpecTest.synthetic(PublicBenchmarkTaskSpec.catalog().get(i),
                    i == 2 ? "a(p.T)" : "p.T#a", i == 2 ? "b(p.T)" : "p.T#b");
            var otherCommand = PublicBenchmarkRunner.dockerCommand(taskDir(), taskDir().resolve("gold.patch"),
                    "other-image", "taoplan-public-verifier-test", other);
            assertEquals("256", otherCommand.get(otherCommand.indexOf("--pids-limit") + 1));
        }
    }

    @Test
    void rejectsUnknownTask() throws Exception {
        Path task = taskDir();
        Files.writeString(task.resolve("task.yaml"), "instance_id: another-task\n", StandardCharsets.UTF_8);
        PublicBenchmarkRunner runner = mockRunner((command, timeout, containerName) -> {
            throw new AssertionError("must not execute");
        });
        assertThrows(IllegalArgumentException.class, () -> runner.run(task, temp.resolve("work-reject"),
                "pilot-image", Duration.ofSeconds(5), 1024));
    }

    @Test
    void mockCandidateUsesSeparateReadOnlySolutionPatch() throws Exception {
        Path task = taskDir();
        Path candidate = temp.resolve("captured-candidate.patch");
        Files.writeString(candidate, validCandidatePatch(), StandardCharsets.UTF_8);
        PublicBenchmarkRunner runner = mockRunner((command, timeout, containerName) -> {
            assertTrue(command.stream().anyMatch(value ->
                    value.endsWith("captured-candidate.patch:/solution.patch:ro")));
            assertFalse(command.stream().anyMatch(value -> value.contains("gold.patch")));
            return new PublicBenchmarkRunner.CommandResult(0, false, PublicBenchmarkTaskSpecTest.pilotReports(false));
        });

        EvalResult result = runner.run(task, temp.resolve("work-candidate"), "pilot-image",
                Duration.ofSeconds(5), 1024 * 1024,
                PublicBenchmarkRunner.Mode.MOCK_CANDIDATE, candidate);

        assertEquals("public-mock-candidate", result.mode());
        assertEquals(EvalResult.EvalVerdict.PASS, result.evalVerdict());
        assertTrue(result.reason().startsWith("mock-candidate passed"));
    }

    @Test
    void candidatePatchRejectsTestsBuildFilesTraversalAndSymlinks() throws Exception {
        for (String path : new String[]{
                "gson/src/test/java/com/google/gson/GsonBuilderTest.java",
                "pom.xml", "../escape.java", ".git/config", "verifier/output.java"}) {
            Path candidate = temp.resolve("candidate-" + Math.abs(path.hashCode()) + ".patch");
            Files.writeString(candidate, "diff --git a/" + path + " b/" + path + "\n"
                    + "--- a/" + path + "\n+++ b/" + path + "\n@@ -1 +1 @@\n-old\n+new\n");
            assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkRunner.validateCandidatePatch(candidate));
        }
        Path linkPatch = temp.resolve("link.patch");
        Files.writeString(linkPatch, "diff --git a/gson/src/main/java/X.java b/gson/src/main/java/X.java\n"
                + "new file mode 120000\n--- /dev/null\n+++ b/gson/src/main/java/X.java\n@@ -0,0 +1 @@\n+target\n");
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkRunner.validateCandidatePatch(linkPatch));

        Path prefixed = temp.resolve("prefixed.patch");
        Files.writeString(prefixed, "warning: contaminated stderr\n" + validCandidatePatch());
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkRunner.validateCandidatePatch(prefixed));
    }

    private static final String IMAGE_ID = "sha256:" + "a".repeat(64);

    private static PublicBenchmarkRunner mockRunner(PublicBenchmarkRunner.CommandExecutor executor) {
        return new PublicBenchmarkRunner(executor, (command, timeout) ->
                new PublicBenchmarkRunner.DockerControlResult(0, IMAGE_ID));
    }

    @Test
    void imageInspectionRejectsMissingShortMalformedAndMultipleIds() {
        for (String output : List.of("", "abc123", "sha256:xyz", IMAGE_ID + "\n" + IMAGE_ID)) {
            assertThrows(IllegalStateException.class, () -> PublicBenchmarkRunner.resolveImage("local:tag",
                    (command, timeout) -> new PublicBenchmarkRunner.DockerControlResult(0, output)));
        }
        assertThrows(IllegalStateException.class, () -> PublicBenchmarkRunner.resolveImage("local:missing",
                (command, timeout) -> new PublicBenchmarkRunner.DockerControlResult(1, IMAGE_ID)));
    }

    @Test
    void failedResolutionNeverStartsVerifierAndReportsInfrastructureError() throws Exception {
        var runner = new PublicBenchmarkRunner((command, timeout, name) -> {
            throw new AssertionError("must not start verifier");
        }, (command, timeout) -> new PublicBenchmarkRunner.DockerControlResult(1, "missing"));
        var result = runner.run(taskDir(), temp.resolve("resolution-failure"), "missing:tag",
                Duration.ofSeconds(5), 1024);
        assertEquals(EvalResult.ErrorCategory.INFRA_ERROR, result.errorCategory());
        assertEquals(EvalResult.EvalVerdict.NOT_EVALUATED, result.evalVerdict());
    }

    @Test
    void verifierExecutesResolvedIdAndRetainsRequestedTag() throws Exception {
        int[] inspections = {0};
        var runner = new PublicBenchmarkRunner((command, timeout, name) -> {
            assertTrue(command.contains(IMAGE_ID));
            assertTrue(command.contains("--pull=never"));
            assertFalse(command.contains("moving:tag"));
            assertEquals(1, inspections[0]);
            return new PublicBenchmarkRunner.CommandResult(0, false, "");
        }, (command, timeout) -> {
            assertEquals(List.of("docker", "image", "inspect", "--format={{.Id}}", "moving:tag"), command);
            return new PublicBenchmarkRunner.DockerControlResult(0,
                    inspections[0]++ == 0 ? IMAGE_ID : "sha256:" + "b".repeat(64));
        });
        var result = runner.run(taskDir(), temp.resolve("pinned"), "moving:tag", Duration.ofSeconds(5), 1024);
        var identity = result.evidence().stream().filter(e -> e.type().equals("imageIdentity")).findFirst().orElseThrow();
        String json = Files.readString(Path.of(identity.summary()));
        assertTrue(json.contains(IMAGE_ID));
        assertTrue(json.contains("moving:tag"));
        assertEquals(1, inspections[0]);
    }

    private static String validCandidatePatch() {
        return "diff --git a/gson/src/main/java/com/google/gson/GsonBuilder.java "
                + "b/gson/src/main/java/com/google/gson/GsonBuilder.java\n"
                + "--- a/gson/src/main/java/com/google/gson/GsonBuilder.java\n"
                + "+++ b/gson/src/main/java/com/google/gson/GsonBuilder.java\n"
                + "@@ -1 +1 @@\n-old\n+new\n";
    }

    private Path taskDir() throws Exception {
        Path task = Files.createDirectories(temp.resolve("task-" + System.nanoTime()));
        Files.writeString(task.resolve("task.yaml"), "instance_id: google__gson-2479\nbase_commit: 4dfae77af3d543bea2782f85a154cc070290f086\nrepo: google/gson\n", StandardCharsets.UTF_8);
        Files.writeString(task.resolve("gold.patch"), "gold", StandardCharsets.UTF_8);
        Files.writeString(task.resolve("test.patch"), "test", StandardCharsets.UTF_8);
        return task;
    }
}
