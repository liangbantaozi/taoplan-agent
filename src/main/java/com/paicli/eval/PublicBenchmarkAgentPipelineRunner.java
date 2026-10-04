package com.paicli.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Host-trusted mock Agent -> patch collector -> offline verifier pipeline. */
public final class PublicBenchmarkAgentPipelineRunner {
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private static final DateTimeFormatter RUN_ID = DateTimeFormatter
            .ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC);
    private static final String TASK_ID = "google__gson-2479";
    private final AgentCommandExecutor agentExecutor;
    private final PublicBenchmarkRunner verifier;
    private final PublicBenchmarkRunner.DockerControl imageControl;
    private final PublicBenchmarkCandidateCollector.Limits collectionLimits;

    public PublicBenchmarkAgentPipelineRunner() {
        this(ProcessAgentCommandExecutor::execute, new PublicBenchmarkRunner());
    }

    PublicBenchmarkAgentPipelineRunner(AgentCommandExecutor agentExecutor,
                                       PublicBenchmarkRunner verifier) {
        this(agentExecutor, verifier, PublicBenchmarkRunner::runDockerControl,
                PublicBenchmarkCandidateCollector.Limits.defaults());
    }

    PublicBenchmarkAgentPipelineRunner(AgentCommandExecutor agentExecutor, PublicBenchmarkRunner verifier,
                                       PublicBenchmarkRunner.DockerControl imageControl,
                                       PublicBenchmarkCandidateCollector.Limits collectionLimits) {
        this.imageControl = imageControl;
        this.collectionLimits = collectionLimits;
        this.agentExecutor = agentExecutor;
        this.verifier = verifier;
    }

    public PipelineResult run(Path taskDir, Path workDir, String agentImage,
                              String verifierImage, EvalMode agentMode,
                              Duration agentTimeout, Duration verifierTimeout,
                              long diskWarningBytes) throws Exception {
        validateRoots(taskDir, workDir, agentMode);
        PublicBenchmarkTaskSpec spec = PublicBenchmarkTaskSpec.load(taskDir);
        Files.createDirectories(workDir);
        Path runDir = createRunDirectory(workDir, spec.identity().id());
        Path inputDir = Files.createDirectory(runDir.resolve("agent-input"));
        Path workspace = Files.createDirectory(runDir.resolve("agent-workspace"));
        Path agentOutput = Files.createDirectory(runDir.resolve("agent-output"));
        Path input = inputDir.resolve("task-input.json");
        writeSanitizedInput(taskDir, input, agentMode);

        PublicBenchmarkRunner.writeImageRequest(runDir.resolve("agent-image-identity.json"), agentImage);
        PublicBenchmarkRunner.writeImageRequest(runDir.resolve("verifier-image-identity.json"), verifierImage);
        PublicBenchmarkRunner.ImageIdentity agentIdentity;
        PublicBenchmarkRunner.ImageIdentity verifierIdentity;
        try {
            agentIdentity = PublicBenchmarkRunner.resolveImage(agentImage, imageControl);
            PublicBenchmarkRunner.writeImageIdentity(runDir.resolve("agent-image-identity.json"), agentIdentity);
            verifierIdentity = PublicBenchmarkRunner.resolveImage(verifierImage, imageControl);
            PublicBenchmarkRunner.writeImageIdentity(runDir.resolve("verifier-image-identity.json"), verifierIdentity);
        } catch (Exception e) {
            return finishWithoutVerifier(runDir, new AgentCommandResult(-1, false, ""),
                    "image resolution failed: " + e.getMessage());
        }
        try {
            spec.requireAgentControls(verifierIdentity.imageId());
        } catch (Exception e) {
            return finishWithoutVerifier(runDir, new AgentCommandResult(-1, false, ""),
                    "independent controls required: " + e.getMessage());
        }
        PublicBenchmarkAgentRunner.PreparedRun prepared = PublicBenchmarkAgentRunner.prepare(
                new PublicBenchmarkAgentRunner.Request(input, workspace, agentOutput, agentIdentity.imageId(),
                        agentTimeout, PublicBenchmarkAgentRunner.ResourceLimits.defaults(),
                        Map.of("LANG", "C.UTF-8", "LC_ALL", "C.UTF-8", "TZ", "Etc/UTC")));
        AgentCommandResult agent = agentExecutor.execute(prepared.command(), prepared.timeout(),
                prepared.containerName());
        Files.writeString(runDir.resolve("agent-container.log"), agent.output(), StandardCharsets.UTF_8);
        writeContainerStatus(runDir.resolve("agent-status.json"), agent, prepared.containerName());
        if (agent.timedOut() || agent.exitCode() != 0) {
            return finishWithoutVerifier(runDir, agent,
                    agent.timedOut() ? "agent container timed out" : "agent container exited " + agent.exitCode());
        }

        Path baseline = Files.createDirectory(runDir.resolve("collector-baseline"));
        String collectorContainer = PublicBenchmarkRunner.containerName("collector");
        AgentCommandResult baselineExport = agentExecutor.execute(
                PublicBenchmarkCandidateCollector.baselineExportCommand(
                        baseline, verifierIdentity.imageId(), collectorContainer, spec),
                verifierTimeout, collectorContainer);
        Files.writeString(runDir.resolve("collector-container.log"), baselineExport.output(),
                StandardCharsets.UTF_8);
        writeContainerStatus(runDir.resolve("collector-status.json"), baselineExport, collectorContainer);
        if (baselineExport.timedOut() || baselineExport.exitCode() != 0) {
            return finishWithoutVerifier(runDir, agent,
                    baselineExport.timedOut() ? "trusted baseline export timed out"
                            : "trusted baseline export exited " + baselineExport.exitCode());
        }
        CollectorEvidence collected;
        try {
            collected = collectCandidate(baseline, workspace, agentOutput,
                    runDir.resolve("candidate.patch"), runDir.resolve("collector-evidence.json"),
                    verifierImage, verifierIdentity.imageId(), collectionLimits, spec);
        } catch (Exception e) {
            PipelineResult rejected = new PipelineResult(runDir, "completed", agent.exitCode(), false,
                    "rejected: " + e.getMessage(), null, List.of(), null);
            writeSummary(runDir.resolve("pipeline-summary.json"), rejected);
            return rejected;
        }
        EvalResult verifierResult = verifier.runResolved(taskDir, runDir.resolve("verifier-work"),
                verifierImage, verifierIdentity, verifierTimeout, diskWarningBytes,
                PublicBenchmarkRunner.Mode.MOCK_CANDIDATE, collected.candidatePatch());
        PipelineResult result = new PipelineResult(runDir, "completed", agent.exitCode(), false,
                "collected", collected.candidatePatch(), collected.changedPaths(), verifierResult);
        writeSummary(runDir.resolve("pipeline-summary.json"), result);
        return result;
    }

    static CollectorEvidence collectCandidate(Path trustedBaseline, Path workspaceMount,
                                               Path agentOutput, Path candidatePatch,
                                               Path evidenceFile, String baselineImage) throws Exception {
        return collectCandidate(trustedBaseline, workspaceMount, agentOutput, candidatePatch, evidenceFile,
                baselineImage, "", PublicBenchmarkCandidateCollector.Limits.defaults());
    }

    static CollectorEvidence collectCandidate(Path trustedBaseline, Path workspaceMount,
                                               Path agentOutput, Path candidatePatch, Path evidenceFile,
                                               String baselineImage, String baselineImageId,
                                               PublicBenchmarkCandidateCollector.Limits limits) throws Exception {
        return collectCandidate(trustedBaseline, workspaceMount, agentOutput, candidatePatch, evidenceFile,
                baselineImage, baselineImageId, limits, PublicBenchmarkTaskSpec.pilot());
    }

    static CollectorEvidence collectCandidate(Path trustedBaseline, Path workspaceMount,
                                               Path agentOutput, Path candidatePatch, Path evidenceFile,
                                               String baselineImage, String baselineImageId,
                                               PublicBenchmarkCandidateCollector.Limits limits,
                                               PublicBenchmarkTaskSpec spec) throws Exception {
        Path repository = workspaceMount.resolve("trial/workspace");
        requireDirectory(repository, "Agent repository");
        JsonNode result = requireJson(agentOutput.resolve("agent-result.json"));
        JsonNode usage = requireJson(agentOutput.resolve("usage.json"));
        JsonNode trace = requireJson(agentOutput.resolve("trace.json"));
        if (!"completed".equals(result.path("runStatus").asText())
                || !"mock".equals(result.path("backend").asText())
                || result.path("scoreEligible").asBoolean(true)
                || result.path("realProviderCalls").asInt(-1) != 0
                || !"mock".equals(usage.path("backend").asText())
                || usage.path("realProviderCalls").asInt(-1) != 0) {
            throw new IllegalArgumentException("Agent result is not a completed mock-only non-score run");
        }
        boolean allowedWrite = false;
        for (JsonNode event : trace.path("toolEvents")) {
            if ("write_file".equals(event.path("toolName").asText())
                    && "allow".equals(event.path("outcome").asText())) {
                allowedWrite = true;
            }
        }
        if (!allowedWrite) throw new IllegalArgumentException("missing allowed write_file tool event");

        PublicBenchmarkCandidateCollector.Collected comparison =
                PublicBenchmarkCandidateCollector.collect(trustedBaseline, workspaceMount, limits, System::nanoTime, spec);
        List<String> changed = comparison.changedPaths();
        byte[] patch = comparison.patch();
        atomicCreate(candidatePatch, patch);
        PublicBenchmarkRunner.validateCandidatePatch(candidatePatch, spec);

        LinkedHashMap<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("schemaVersion", "public-agent-collector-v1");
        evidence.put("source", "trusted-image-baseline-file-comparison");
        evidence.put("baselineImage", baselineImage);
        evidence.put("baselineImageId", baselineImageId);
        evidence.put("collectionLimits", limits);
        evidence.put("collectionUsage", comparison.usage());
        evidence.put("baselineCommit", spec.identity().commit());
        evidence.put("baselineTreeSha256", comparison.baselineTreeSha256());
        evidence.put("candidateGitMetadataConsulted", false);
        evidence.put("changedPaths", changed);
        evidence.put("candidatePatch", portable(candidatePatch));
        evidence.put("candidatePatchBytes", patch.length);
        evidence.put("candidatePatchSha256", sha256(patch));
        evidence.put("allowedWriteToolEvent", true);
        evidence.put("backend", "mock");
        evidence.put("realProviderCalls", 0);
        evidence.put("scoreEligible", false);
        JSON.writeValue(evidenceFile.toFile(), evidence);
        return new CollectorEvidence(candidatePatch.toRealPath(), List.copyOf(changed), patch.length, sha256(patch));
    }

    private static void writeSanitizedInput(Path taskDir, Path target, EvalMode mode) throws Exception {
        String taskId = yamlValue(taskDir.resolve("task.yaml"), "instance_id");
        String commit = yamlValue(taskDir.resolve("task.yaml"), "base_commit");
        String repository = yamlValue(taskDir.resolve("task.yaml"), "repo");
        PublicBenchmarkTaskSpec spec = PublicBenchmarkTaskSpec.load(taskDir);
        String problem = Files.readString(taskDir.resolve("problem_statement.md"), StandardCharsets.UTF_8);
        LinkedHashMap<String, Object> input = new LinkedHashMap<>();
        input.put("instanceId", taskId);
        input.put("problemStatement", problem);
        input.put("baseCommit", commit);
        input.put("repoSlug", repository);
        input.put("scenario", PublicBenchmarkAgentInput.SMOKE_SCENARIO);
        input.put("mode", mode.id());
        PublicBenchmarkTaskSpec pilot = PublicBenchmarkTaskSpec.pilot();
        // Retained Gson images use the strict seven-field v1 input contract.
        if (!spec.identity().equals(pilot.identity())
                || !spec.productionRoots().equals(pilot.productionRoots())
                || !spec.smokeSource().equals(pilot.smokeSource())) {
            input.put("productionRoots", spec.productionRoots());
            input.put("smokeSource", spec.smokeSource());
        }
        input.put("budget", Map.of("maxLlmCalls", 16, "maxTotalTokens", 50_000,
                "maxToolCalls", 20, "maxElapsedMillis", 120_000));
        JSON.writeValue(target.toFile(), input);
        PublicBenchmarkAgentInput.read(target);
    }

    private static String yamlValue(Path yaml, String key) throws Exception {
        return Files.readAllLines(yaml, StandardCharsets.UTF_8).stream()
                .filter(line -> line.startsWith(key + ":"))
                .map(line -> line.substring(key.length() + 1).trim())
                .findFirst().orElseThrow(() -> new IllegalArgumentException("missing task field: " + key));
    }

    private static void validateRoots(Path taskDir, Path workDir, EvalMode mode) {
        if (!Files.isDirectory(taskDir) || Files.isSymbolicLink(taskDir)) {
            throw new IllegalArgumentException("task directory must be an existing non-symlink directory");
        }
        if (mode == null) throw new IllegalArgumentException("agent mode is required");
        Path work = workDir.toAbsolutePath().normalize();
        Path home = Path.of(System.getProperty("user.home")).toAbsolutePath().normalize();
        if (work.startsWith(home)) throw new IllegalArgumentException("pipeline work directory must not be under user.home");
    }

    private static Path createRunDirectory(Path workDir, String taskId) throws Exception {
        Path results = workDir.resolve("agent-pipeline-results");
        Files.createDirectories(results);
        Path run = results.resolve(taskId + "-mock-" + RUN_ID.format(Instant.now())
                + "-" + UUID.randomUUID().toString().substring(0, 8));
        return Files.createDirectory(run);
    }

    private static void requireDirectory(Path path, String label) throws Exception {
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) {
            throw new IllegalArgumentException(label + " must be a non-symlink directory");
        }
    }

    private static JsonNode requireJson(Path path) throws Exception {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) {
            throw new IllegalArgumentException("missing regular Agent artifact: " + path.getFileName());
        }
        return JSON.readTree(path.toFile());
    }

    private static void atomicCreate(Path target, byte[] bytes) throws Exception {
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("candidate patch target already exists");
        }
        Path temporary = target.resolveSibling(target.getFileName() + ".tmp-" + UUID.randomUUID());
        Files.write(temporary, bytes);
        try {
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            throw new IllegalStateException("candidate patch filesystem does not support atomic rename", e);
        }
    }

    private static void writeContainerStatus(Path path, AgentCommandResult result,
                                             String containerName) throws Exception {
        JSON.writeValue(path.toFile(), Map.of("exitCode", result.exitCode(), "timedOut", result.timedOut(),
                "containerName", containerName, "containerRunning", false,
                "containerStopConfirmed", true, "containerRetained", true));
    }

    private static PipelineResult finishWithoutVerifier(Path runDir, AgentCommandResult agent,
                                                         String reason) throws Exception {
        PipelineResult result = new PipelineResult(runDir, reason, agent.exitCode(), agent.timedOut(),
                "not_started", null, List.of(), null);
        writeSummary(runDir.resolve("pipeline-summary.json"), result);
        return result;
    }

    private static void writeSummary(Path path, PipelineResult result) throws Exception {
        LinkedHashMap<String, Object> summary = new LinkedHashMap<>();
        summary.put("schemaVersion", "public-agent-pipeline-v2");
        JsonNode input = JSON.readTree(result.runDirectory().resolve("agent-input/task-input.json").toFile());
        summary.put("instanceId", input.path("instanceId").asText());
        summary.put("mode", input.path("mode").asText());
        summary.put("purpose", "plumbing-smoke");
        for (String role : List.of("agent", "verifier")) {
            Path identity = result.runDirectory().resolve(role + "-image-identity.json");
            summary.put(role + "Image", Files.isRegularFile(identity) ? JSON.readTree(identity.toFile()) : null);
        }
        summary.put("scoreEligible", false);
        summary.put("backend", "mock");
        summary.put("realProviderCalls", 0);
        summary.put("runDirectory", portable(result.runDirectory()));
        summary.put("agent", Map.of("status", result.agentStatus(), "exitCode", result.agentExitCode(),
                "timedOut", result.agentTimedOut()));
        summary.put("collector", Map.of("status", result.collectorStatus(),
                "candidatePatch", result.candidatePatch() == null ? "" : portable(result.candidatePatch()),
                "changedPaths", result.changedPaths()));
        summary.put("verifier", result.verifierResult() == null ? null
                : JSON.readTree(result.verifierResult().toJson()));
        JSON.writeValue(path.toFile(), summary);
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static String portable(Path path) {
        return path.toAbsolutePath().normalize().toString().replace('\\', '/');
    }

    public record PipelineResult(Path runDirectory, String agentStatus, int agentExitCode,
                                 boolean agentTimedOut, String collectorStatus,
                                 Path candidatePatch, List<String> changedPaths,
                                 EvalResult verifierResult) {
        public PipelineResult { changedPaths = List.copyOf(changedPaths == null ? List.of() : changedPaths); }
    }

    record CollectorEvidence(Path candidatePatch, List<String> changedPaths,
                             long patchBytes, String sha256) {}
    record AgentCommandResult(int exitCode, boolean timedOut, String output) {}
    @FunctionalInterface
    interface AgentCommandExecutor {
        AgentCommandResult execute(List<String> command, Duration timeout,
                                   String containerName) throws Exception;
    }

    static final class ProcessAgentCommandExecutor {
        static AgentCommandResult execute(List<String> command, Duration timeout,
                                                  String containerName) throws Exception {
            Process process = new ProcessBuilder(new ArrayList<>(command)).redirectErrorStream(true).start();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            Thread reader = new Thread(() -> copy(process.getInputStream(), output), "public-agent-output");
            reader.setDaemon(true);
            reader.start();
            boolean completed = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!completed) {
                process.destroy();
                if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly();
                PublicBenchmarkRunner.requireContainerStopped(containerName, true,
                        PublicBenchmarkRunner::runDockerControl);
            } else {
                PublicBenchmarkRunner.requireContainerStopped(containerName, false,
                        PublicBenchmarkRunner::runDockerControl);
            }
            reader.join(5_000);
            return new AgentCommandResult(completed ? process.exitValue() : -1, !completed,
                    output.toString(StandardCharsets.UTF_8));
        }

        private static void copy(InputStream input, ByteArrayOutputStream output) {
            try (input; output) { input.transferTo(output); } catch (Exception ignored) { }
        }
    }

}
