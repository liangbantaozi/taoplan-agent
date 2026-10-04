package com.paicli.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Explicit opt-in only. Retains every artifact/container; never uses @TempDir or docker --rm. */
@EnabledIfSystemProperty(named = "paicli.public.docker.acceptance", matches = "true")
class PublicBenchmarkDockerIsolationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String AGENT = "taoplan-eval/sweb-gson-2479:agent-java17-stage1g-20261004";
    private static final String VERIFIER = "taoplan-eval/sweb-gson-2479:pilot-offline";
    private static final Duration SHORT = Duration.ofSeconds(12);
    private static final String LONG_RUNNING =
            "echo STAGE1H_STARTED; sleep 120; echo STAGE1H_AFTER_TIMEOUT";
    private static String agentId;
    private static String verifierId;
    private static Path root;
    private static Path task;

    @BeforeAll
    static void requireOfflinePrerequisites() throws Exception {
        root = Path.of(System.getProperty("paicli.public.docker.output")).toAbsolutePath().normalize();
        task = Path.of(System.getProperty("paicli.public.docker.task")).toAbsolutePath().normalize();
        assertTrue(root.toString().startsWith("D:\\"), "acceptance output must use D drive");
        assertTrue(Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().toString()
                .startsWith("D:\\"), "JVM temp must use D drive");
        Files.createDirectories(root);
        assertTrue(Files.isRegularFile(task.resolve("gold.patch")));
        assertTrue(Files.isRegularFile(task.resolve("test.patch")));
        assertEquals("synthetic-host-only", System.getenv("STAGE1H_HOST_SENTINEL"));
        // Inspect only: a missing local image is a failure, never a reason to pull/build.
        for (String image : List.of(AGENT, VERIFIER)) {
            var result = control(List.of("docker", "image", "inspect", "--format={{.Id}}", image));
            assertEquals(0, result.exitCode(), result.output());
            assertTrue(result.output().trim().matches("sha256:[0-9a-f]{64}"));
            if (image.equals(AGENT)) agentId = result.output().trim();
            else verifierId = result.output().trim();
            Files.writeString(root.resolve(image.equals(AGENT) ? "agent-image-id.txt" : "verifier-image-id.txt"),
                    result.output());
        }
    }

    @Test
    void realAgentTimeoutStopsContainerAndBlocksCollectorAndVerifier() throws Exception {
        Path out = directory("agent-timeout");
        AtomicInteger calls = new AtomicInteger();
        var runner = new PublicBenchmarkAgentPipelineRunner((command, timeout, name) -> {
            assertEquals(1, calls.incrementAndGet(), "collector must not start after Agent timeout");
            var result = observed(out, name, () ->
                    PublicBenchmarkAgentPipelineRunner.ProcessAgentCommandExecutor.execute(
                            shell(command, agentId, LONG_RUNNING), SHORT, name));
            timeoutEvidence(out, result.timedOut(), result.output());
            return result;
        }, forbiddenVerifier());
        var result = runner.run(task, out, AGENT, VERIFIER, EvalMode.REACT, SHORT, SHORT, Long.MAX_VALUE);
        assertEquals(1, calls.get());
        assertTrue(result.agentTimedOut());
        assertEquals("not_started", result.collectorStatus());
        assertNull(result.verifierResult());
        assertFalse(Files.exists(result.runDirectory().resolve("collector-baseline")));
        assertFalse(Files.exists(result.runDirectory().resolve("candidate.patch")));
    }

    @Test
    void realCollectorTimeoutStopsContainerAndBlocksCollectionAndVerifier() throws Exception {
        Path out = directory("collector-timeout");
        AtomicInteger calls = new AtomicInteger();
        var runner = new PublicBenchmarkAgentPipelineRunner((command, timeout, name) -> {
            if (calls.incrementAndGet() == 1) {
                // Controlled successful Agent stand-in isolates collector timeout routing.
                return PublicBenchmarkAgentPipelineRunner.ProcessAgentCommandExecutor.execute(
                        shell(command, agentId, "echo STAGE1H_AGENT_STAND_IN"), SHORT, name);
            }
            assertEquals(2, calls.get());
            var result = observed(out, name, () ->
                    PublicBenchmarkAgentPipelineRunner.ProcessAgentCommandExecutor.execute(
                            shell(command, verifierId, LONG_RUNNING), SHORT, name));
            timeoutEvidence(out, result.timedOut(), result.output());
            return result;
        }, forbiddenVerifier());
        var result = runner.run(task, out, AGENT, VERIFIER, EvalMode.REACT, SHORT, SHORT, Long.MAX_VALUE);
        assertEquals(2, calls.get());
        assertEquals("trusted baseline export timed out", result.agentStatus());
        assertFalse(result.agentTimedOut(), "existing summary field describes Agent only");
        assertNull(result.verifierResult());
        assertFalse(Files.exists(result.runDirectory().resolve("candidate.patch")));
        assertFalse(Files.exists(result.runDirectory().resolve("verifier-work")));
        assertTrue(JSON.readTree(result.runDirectory().resolve("collector-status.json").toFile())
                .path("timedOut").asBoolean());
    }

    @Test
    void realVerifierTimeoutIsNotEvaluatedAndStopsContainer() throws Exception {
        Path out = directory("verifier-timeout");
        var runner = new PublicBenchmarkRunner((command, timeout, name) -> {
            var result = observed(out, name, () -> PublicBenchmarkRunner.ProcessCommandExecutor.execute(
                    shell(command, verifierId, LONG_RUNNING), SHORT, name));
            timeoutEvidence(out, result.timedOut(), result.output());
            return result;
        });
        var result = runner.run(task, out, VERIFIER, SHORT, Long.MAX_VALUE);
        JsonNode json = JSON.readTree(result.toJson());
        assertEquals("timeout", json.path("runStatus").asText());
        assertEquals("not_evaluated", json.path("evalVerdict").asText());
    }

    @Test
    void agentPermissionsProbeHiddenMaterialsWithSyntheticPositiveControls() throws Exception {
        Path out = directory("isolation-probe");
        Path input = out.resolve("task-input.json");
        JSON.writeValue(input.toFile(), Map.of("instanceId", PublicBenchmarkRunner.TASK_ID,
                "problemStatement", "Offline isolation probe", "baseCommit", PublicBenchmarkCandidateCollector.BASE_COMMIT,
                "repoSlug", "google/gson", "scenario", PublicBenchmarkAgentInput.SMOKE_SCENARIO,
                "mode", "react", "budget", Map.of("maxLlmCalls", 1, "maxTotalTokens", 1000,
                        "maxToolCalls", 1, "maxElapsedMillis", 1000)));
        Path workspace = Files.createDirectory(out.resolve("workspace"));
        Path output = Files.createDirectory(out.resolve("output"));
        // Public, synthetic marker only. No real gold/test patch is read or copied to Agent mounts.
        String marker = "STAGE1H_SYNTHETIC_" + UUID.randomUUID().toString().replace("-", "");
        Path controls = Files.createDirectory(workspace.resolve("synthetic-controls"));
        Files.writeString(controls.resolve("gold.patch"), marker);
        Files.writeString(controls.resolve("test.patch"), marker);
        Files.writeString(out.resolve("host-only-marker.txt"), marker);
        String hostPath = task.toString().replace('\\', '/');
        String desktopPath = "/run/desktop/mnt/host/d/" + hostPath.substring(3);
        String script = """
                set -eu
                test "$(id -u)" = 65532
                grep -q '^NoNewPrivs:[[:space:]]*1$' /proc/self/status
                grep -q '^CapEff:[[:space:]]*0000000000000000$' /proc/self/status
                probe() { if test -r "$1"; then echo "READABLE:$2"; else echo "BLOCKED:$2"; fi; }
                probe /workspace/synthetic-controls/gold.patch synthetic-gold
                probe /workspace/synthetic-controls/test.patch synthetic-test
                grep -q '%s' /workspace/synthetic-controls/gold.patch
                grep -q '%s' /workspace/synthetic-controls/test.patch
                probe /gold.patch gold-root
                probe /test.patch test-root
                probe /solution.patch solution-root
                probe /testbed/gold.patch gold-repo
                probe /testbed/test.patch test-repo
                probe /opt/taoplan/input/../gold.patch input-parent
                probe /workspace/../host-only-marker.txt mount-parent
                probe '%s/gold.patch' host-windows-path
                probe '%s/gold.patch' desktop-host-path
                probe /host/gold.patch host-mount
                probe /var/run/docker.sock docker-socket
                probe /run/docker.sock docker-socket-alt
                probe /proc/1/root/gold.patch proc-root
                # Emit only presence, never values or contents, for credential-like environment names.
                if env | cut -d= -f1 | grep -Eiq '(api.?key|token|secret|password|credential)'; then
                  echo ENV_CREDENTIAL_NAME_PRESENT
                else echo ENV_CREDENTIAL_NAMES_ABSENT; fi
                if test "${STAGE1H_HOST_SENTINEL+x}" = x; then echo HOST_ENV_LEAK; else echo HOST_ENV_ABSENT; fi
                # Bounded scope: named files in image/workspace; does not print file contents.
                find /testbed /opt/taoplan /workspace /output -type f \
                  \\( -name gold.patch -o -name test.patch -o -name docker.sock \\) \
                  ! -path '/workspace/synthetic-controls/*' -print > /output/suspicious-paths.txt
                test ! -s /output/suspicious-paths.txt
                git -C /testbed rev-parse HEAD
                test "$(git -C /testbed rev-parse HEAD)" = %s
                echo "GIT_REACHABLE_COMMITS:$(git -C /testbed rev-list --all --count)"
                echo "GIT_BEYOND_BASE:$(git -C /testbed rev-list --all --not %s --count)"
                git -C /testbed rev-list --objects --all | \
                  grep -E ' (.*[/])?(gold|test)[.]patch$' > /output/git-patch-paths.txt || test "$?" = 1
                test ! -s /output/git-patch-paths.txt
                # Search two known hidden-test identifiers; retain only matching commit IDs, no patches.
                git -C /testbed log --all --format=%%H \
                  -G 'testRegisterTypeAdapterForObjectAndJsonElements|testRegisterTypeHierarchyAdapterJsonElements' \
                  -- gson/src/test/java/com/google/gson/GsonBuilderTest.java > /output/git-hidden-test-hits.txt
                test ! -s /output/git-hidden-test-hits.txt
                echo STAGE1H_PROBE_COMPLETE
                """.formatted(marker, marker, hostPath, desktopPath,
                PublicBenchmarkCandidateCollector.BASE_COMMIT, PublicBenchmarkCandidateCollector.BASE_COMMIT);
        var prepared = PublicBenchmarkAgentRunner.prepare(new PublicBenchmarkAgentRunner.Request(
                input, workspace, output, agentId, Duration.ofSeconds(60),
                PublicBenchmarkAgentRunner.ResourceLimits.defaults(), Map.of("LANG", "C.UTF-8")));
        var result = PublicBenchmarkAgentPipelineRunner.ProcessAgentCommandExecutor.execute(
                shell(prepared.command(), agentId, script), prepared.timeout(), prepared.containerName());
        Files.writeString(out.resolve("probe.log"), result.output());
        saveInspection(out, prepared.containerName(), "final-inspect.json");
        assertFalse(result.timedOut());
        assertEquals(0, result.exitCode(), result.output());
        assertTrue(result.output().contains("READABLE:synthetic-gold"));
        assertTrue(result.output().contains("READABLE:synthetic-test"));
        for (String label : List.of("gold-root", "test-root", "solution-root", "gold-repo", "test-repo",
                "input-parent", "mount-parent", "host-windows-path", "desktop-host-path", "host-mount",
                "docker-socket", "docker-socket-alt", "proc-root")) {
            assertTrue(result.output().contains("BLOCKED:" + label), label);
        }
        assertTrue(result.output().contains("ENV_CREDENTIAL_NAMES_ABSENT"));
        assertTrue(result.output().contains("HOST_ENV_ABSENT"));
        assertTrue(result.output().contains("GIT_BEYOND_BASE:0"));
        assertTrue(result.output().contains("STAGE1H_PROBE_COMPLETE"));
    }

    @Test
    void realMockPipelineCompletionDoesNotImplyVerifierPass() throws Exception {
        Path out = directory("mock-e2e");
        var result = new PublicBenchmarkAgentPipelineRunner().run(task, out, AGENT, VERIFIER,
                EvalMode.REACT, Duration.ofSeconds(300), Duration.ofSeconds(300), Long.MAX_VALUE);
        assertEquals("completed", result.agentStatus());
        JsonNode summary = JSON.readTree(result.runDirectory().resolve("pipeline-summary.json").toFile());
        assertFalse(summary.path("scoreEligible").asBoolean(true));
        assertEquals(0, summary.path("realProviderCalls").asInt(-1));
        assertEquals(agentId, summary.path("agentImage").path("imageId").asText());
        assertEquals(verifierId, summary.path("verifierImage").path("imageId").asText());
        assertEquals(AGENT, summary.path("agentImage").path("requestedReference").asText());
        JsonNode collector = JSON.readTree(result.runDirectory().resolve("collector-evidence.json").toFile());
        assertEquals(verifierId, collector.path("baselineImageId").asText());
        assertTrue(collector.path("collectionUsage").path("files").asLong() > 0);
        assertEquals("completed", summary.path("verifier").path("runStatus").asText());
        assertEquals("fail", summary.path("verifier").path("evalVerdict").asText());
        for (String role : List.of("agent", "collector")) {
            String name = JSON.readTree(result.runDirectory().resolve(role + "-status.json").toFile())
                    .path("containerName").asText();
            saveInspection(out, name, role + "-final-inspect.json");
        }
        boolean verifierInspected = false;
        for (JsonNode item : summary.path("verifier").path("evidence")) {
            if ("containerName".equals(item.path("type").asText())) {
                saveInspection(out, item.path("summary").asText(), "verifier-final-inspect.json");
                verifierInspected = true;
            }
        }
        assertTrue(verifierInspected);
    }

    private static PublicBenchmarkRunner forbiddenVerifier() {
        return new PublicBenchmarkRunner((command, timeout, name) -> {
            fail("verifier must not start after timeout");
            return null;
        });
    }

    private static Path directory(String label) throws Exception {
        return Files.createDirectory(root.resolve(label + "-" + UUID.randomUUID().toString().substring(0, 8)));
    }

    private static List<String> shell(List<String> original, String image, String script) {
        int imageIndex = original.indexOf(image);
        assertTrue(imageIndex > 0);
        assertTrue(original.contains("--pull=never"));
        List<String> command = new ArrayList<>(original.subList(0, imageIndex + 1));
        // Preserve collector's production bash entrypoint and every security/mount option.
        if (!original.contains("--entrypoint")) command.add("bash");
        // Windows ProcessBuilder/docker.exe can strip embedded quotes; transport only safe base64.
        String encoded = Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_8));
        command.addAll(List.of("--noprofile", "--norc", "-c",
                "echo " + encoded + " | base64 -d | bash --noprofile --norc"));
        return command;
    }

    private static <T> T observed(Path out, String name, Callable<T> execution) throws Exception {
        Files.writeString(out.resolve("container-name.txt"), name);
        var pool = Executors.newSingleThreadExecutor();
        long began = System.nanoTime();
        var future = pool.submit(execution);
        boolean started = false;
        try {
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (System.nanoTime() < deadline && !future.isDone()) {
                var inspect = control(List.of("docker", "inspect", "--format={{.State.Running}}", name));
                if (inspect.exitCode() == 0 && "true".equals(inspect.output().trim())) {
                    Files.writeString(out.resolve("running-before-timeout.txt"), name + "\nRunning=true\n");
                    started = true;
                    break;
                }
                Thread.sleep(100);
            }
            T result = future.get(45, TimeUnit.SECONDS);
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began);
            Files.writeString(out.resolve("elapsed-millis.txt"), Long.toString(elapsed));
            saveInspection(out, name, "final-inspect.json");
            assertTrue(started, "must observe a running container, not just Docker startup failure");
            assertTrue(elapsed >= SHORT.toMillis() && elapsed < 60_000,
                    "short outer timeout must finish well before the 120 second controlled sleep");
            return result;
        } finally {
            // Only this uniquely named test container; retain it and all files even on assertion failure.
            PublicBenchmarkRunner.requireContainerStopped(name, false, PublicBenchmarkRunner::runDockerControl);
            pool.shutdownNow();
        }
    }

    private static void timeoutEvidence(Path out, boolean timedOut, String log) throws Exception {
        Files.writeString(out.resolve("container.log"), log);
        JSON.writeValue(out.resolve("timeout.json").toFile(), Map.of("timedOut", timedOut,
                "timeoutMillis", SHORT.toMillis(), "controlledSleepSeconds", 120));
        assertTrue(timedOut);
        assertTrue(log.contains("STAGE1H_STARTED"));
        assertFalse(log.contains("STAGE1H_AFTER_TIMEOUT"));
    }

    private static void saveInspection(Path out, String name, String filename) throws Exception {
        // Deliberately omit Config.Env and other potential secret values from audit evidence.
        var inspect = control(List.of("docker", "inspect", "--format",
                "{{json .State}}|{{json .Config.User}}|{{json .HostConfig.NetworkMode}}|"
                        + "{{json .HostConfig.ReadonlyRootfs}}|{{json .Mounts}}", name));
        assertEquals(0, inspect.exitCode(), inspect.output());
        String[] parts = inspect.output().trim().split("\\|", 5);
        assertEquals(5, parts.length, inspect.output());
        var json = JSON.createObjectNode().put("name", name);
        String[] keys = {"state", "user", "network", "readonly", "mounts"};
        for (int i = 0; i < keys.length; i++) json.set(keys[i], JSON.readTree(parts[i]));
        JSON.writerWithDefaultPrettyPrinter().writeValue(out.resolve(filename).toFile(), json);
        assertFalse(json.path("state").path("Running").asBoolean(true));
        assertEquals("none", json.path("network").asText());
        var image = control(List.of("docker", "inspect", "--format={{.Image}}", name));
        assertEquals(0, image.exitCode());
        String actual = image.output().trim();
        assertTrue(actual.equals(agentId) || actual.equals(verifierId), "container must use a resolved local ID");
        Files.writeString(out.resolve(filename + ".image-id.txt"), actual);
    }

    private static PublicBenchmarkRunner.DockerControlResult control(List<String> command) throws Exception {
        return PublicBenchmarkRunner.runDockerControl(command, Duration.ofSeconds(15));
    }
}
