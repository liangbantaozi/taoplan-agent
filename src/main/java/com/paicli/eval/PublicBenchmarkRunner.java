package com.paicli.eval;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Runs the pinned Gson public-benchmark verifier without exposing the gold patch to an Agent. */
public final class PublicBenchmarkRunner {
    static final String TASK_ID = "google__gson-2479";
    private static final Pattern SUCCESSFUL_TEST = Pattern.compile(
            "Tests run: 1, Failures: 0, Errors: 0, Skipped: 0,"
                    + "[^\\r\\n]* -- in com\\.google\\.gson\\.GsonBuilderTest");
    private static final Pattern TEST_CLASS_RUN = Pattern.compile(
            "Running com\\.google\\.gson\\.GsonBuilderTest");
    private static final DateTimeFormatter RUN_ID = DateTimeFormatter
            .ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC);
    static final long MAX_CANDIDATE_PATCH_BYTES = 1024L * 1024L;
    private final CommandExecutor executor;
    private final DockerControl imageControl;

    public PublicBenchmarkRunner() {
        this(ProcessCommandExecutor::execute);
    }

    PublicBenchmarkRunner(CommandExecutor executor) {
        this(executor, PublicBenchmarkRunner::runDockerControl);
    }

    PublicBenchmarkRunner(CommandExecutor executor, DockerControl imageControl) {
        this.executor = executor;
        this.imageControl = imageControl;
    }

    public EvalResult run(Path taskDir, Path workDir, String image,
                          Duration timeout, long diskWarningBytes) throws Exception {
        return run(taskDir, workDir, image, timeout, diskWarningBytes, Mode.GOLD, null);
    }

    public EvalResult run(Path taskDir, Path workDir, String image,
                          Duration timeout, long diskWarningBytes,
                          Mode mode, Path candidatePatch) throws Exception {
        return runResolved(taskDir, workDir, image, null, timeout, diskWarningBytes, mode, candidatePatch);
    }

    EvalResult runResolved(Path taskDir, Path workDir, String image, ImageIdentity pinned,
                           Duration timeout, long diskWarningBytes,
                           Mode mode, Path candidatePatch) throws Exception {
        PublicBenchmarkTaskSpec spec = PublicBenchmarkTaskSpec.load(taskDir);
        validateInputs(taskDir, workDir, image, timeout, diskWarningBytes, mode, candidatePatch, spec);
        Files.createDirectories(workDir);
        Path runDir = workDir.resolve("results").resolve(
                spec.identity().id() + "-" + mode.id() + "-" + RUN_ID.format(Instant.now()));
        Files.createDirectories(runDir);
        Path log = runDir.resolve("verifier.log");
        Path resultFile = runDir.resolve("result.json");
        FileStore store = Files.getFileStore(workDir);
        long freeBefore = store.getUsableSpace();

        CommandResult command;
        String verifierContainerName = containerName("verifier");
        writeImageRequest(runDir.resolve("image-identity.json"), image);
        try {
            ImageIdentity identity = pinned == null ? resolveImage(image, imageControl) : pinned;
            if (!identity.requestedReference().equals(image)) {
                throw new IllegalArgumentException("pinned image reference does not match request");
            }
            writeImageIdentity(runDir.resolve("image-identity.json"), identity);
            Path solutionPatch = mode == Mode.GOLD ? taskDir.resolve("gold.patch") : candidatePatch;
            command = executor.execute(dockerCommand(taskDir, solutionPatch, identity.imageId(), verifierContainerName, spec),
                    timeout, verifierContainerName);
        } catch (Exception e) {
            EvalResult result = result(runDir, spec, mode, EvalResult.RunStatus.ERROR,
                    EvalResult.EvalVerdict.NOT_EVALUATED, EvalResult.ErrorCategory.INFRA_ERROR,
                    "public benchmark infrastructure error: " + e.getMessage(), 0, false, 0, 0,
                    verifierContainerName, false);
            Files.writeString(log, "", StandardCharsets.UTF_8);
            Files.writeString(resultFile, result.toJson(), StandardCharsets.UTF_8);
            return result;
        }

        Files.writeString(log, command.output(), StandardCharsets.UTF_8);
        long growth = Math.max(0, freeBefore - store.getUsableSpace());
        boolean diskWarning = growth >= diskWarningBytes;
        EvalResult result;
        if (command.timedOut()) {
            result = result(runDir, spec, mode, EvalResult.RunStatus.TIMEOUT,
                    EvalResult.EvalVerdict.NOT_EVALUATED, null,
                    "public benchmark verifier timed out", growth, diskWarning, 0, 0,
                    verifierContainerName, true);
        } else if (command.exitCode() == 125) {
            result = result(runDir, spec, mode, EvalResult.RunStatus.ERROR,
                    EvalResult.EvalVerdict.NOT_EVALUATED, EvalResult.ErrorCategory.INFRA_ERROR,
                    "public benchmark Docker infrastructure failed before verifier completion",
                    growth, diskWarning, 0, 0, verifierContainerName, true);
        } else {
            var grade = spec.grade(command.output(), command.exitCode(), mode == Mode.BASELINE);
            int executedTests = grade.executed();
            int successfulSummaries = grade.successful();
            boolean passed = grade.passed();
            String reason = mode.id() + (passed ? " passed; " : " failed; ") + grade.reason();
            if (diskWarning) reason += "; disk growth warning threshold reached";
            result = result(runDir, spec, mode,
                    grade.complete() ? EvalResult.RunStatus.COMPLETED : EvalResult.RunStatus.ERROR,
                    !grade.complete() ? EvalResult.EvalVerdict.NOT_EVALUATED : passed ? EvalResult.EvalVerdict.PASS : EvalResult.EvalVerdict.FAIL,
                    grade.complete() ? null : EvalResult.ErrorCategory.INFRA_ERROR, reason, growth, diskWarning, executedTests, successfulSummaries,
                    verifierContainerName, true);
        }
        Files.writeString(resultFile, result.toJson(), StandardCharsets.UTF_8);
        return result;
    }

    static int countSuccessfulTests(String output) {
        return countMatches(SUCCESSFUL_TEST, output);
    }

    private static int countMatches(Pattern pattern, String output) {
        int count = 0;
        Matcher matcher = pattern.matcher(output == null ? "" : output);
        while (matcher.find()) count++;
        return count;
    }

    static List<String> dockerCommand(Path taskDir, String image) {
        return dockerCommand(taskDir, taskDir.resolve("gold.patch"), image, containerName("verifier"));
    }

    static List<String> dockerCommand(Path taskDir, Path solutionPatch, String image) {
        return dockerCommand(taskDir, solutionPatch, image, containerName("verifier"));
    }

    static List<String> dockerCommand(Path taskDir, Path solutionPatch, String image,
                                      String containerName) {
        return dockerCommand(taskDir, solutionPatch, image, containerName, PublicBenchmarkTaskSpec.pilot());
    }

    static List<String> dockerCommand(Path taskDir, Path solutionPatch, String image,
                                      String containerName, PublicBenchmarkTaskSpec spec) {
        String script = "set -uo pipefail; cd /testbed; "
                + "test $(git -c safe.directory=/testbed -c core.hooksPath=/dev/null -c core.fsmonitor=false rev-parse HEAD) = '"
                + spec.identity().commit() + "' || exit 22; git config core.fileMode false; ";
        if (spec.identity().id().equals(TASK_ID)) {
            script += "sed -i 's/\\r$//' gson/src/test/java/com/google/gson/GsonBuilderTest.java "
                    + "gson/src/test/java/com/google/gson/GsonTest.java; ";
        }
        if (solutionPatch != null) script += "git apply /solution.patch || exit 20; ";
        script += "git apply /test.patch || exit 21; " + spec.testScript();
        // Gradle's build daemon plus its forked test executor exceed 256 threads (RxJava baseline: EAGAIN).
        String pids = spec.identity().build() == PublicBenchmarkTaskSpec.Build.GRADLE ? "512" : "256";
        List<String> command = new ArrayList<>(List.of("docker", "run", "--pull=never", "--name", containerName,
                "--network", "none", "--cpus", "2", "--memory", "4294967296", "--pids-limit", pids));
        if (solutionPatch != null) command.addAll(List.of("-v", solutionPatch.toAbsolutePath().normalize() + ":/solution.patch:ro"));
        command.addAll(List.of("-v", taskDir.resolve("test.patch").toAbsolutePath().normalize() + ":/test.patch:ro",
                image, "bash", "--noprofile", "--norc", "-c", script));
        return List.copyOf(command);
    }

    private static void validateInputs(Path taskDir, Path workDir, String image,
                                       Duration timeout, long diskWarningBytes,
                                       Mode mode, Path candidatePatch, PublicBenchmarkTaskSpec spec) {
        if (!Files.isDirectory(taskDir)) throw new IllegalArgumentException("task directory not found: " + taskDir);
        List<String> requiredFiles = mode == Mode.GOLD
                ? List.of("task.yaml", "gold.patch", "test.patch")
                : List.of("task.yaml", "test.patch");
        for (String required : requiredFiles) {
            if (!Files.isRegularFile(taskDir.resolve(required))) {
                throw new IllegalArgumentException("missing public task file: " + required);
            }
        }
        if (image == null || image.isBlank()) throw new IllegalArgumentException("image must not be blank");
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        if (diskWarningBytes <= 0) throw new IllegalArgumentException("disk warning must be positive");
        if (mode == null) throw new IllegalArgumentException("mode must not be null");
        if (mode == Mode.MOCK_CANDIDATE
                && (candidatePatch == null || !Files.isRegularFile(candidatePatch))) {
            throw new IllegalArgumentException("candidate patch not found: " + candidatePatch);
        }
        if (mode == Mode.MOCK_CANDIDATE) validateCandidatePatch(candidatePatch, spec);
        if (workDir.toAbsolutePath().normalize().startsWith(Path.of(System.getProperty("user.home")))) {
            throw new IllegalArgumentException("public benchmark work directory must not be under user.home");
        }
    }

    static void validateCandidatePatch(Path candidatePatch) {
        validateCandidatePatch(candidatePatch, PublicBenchmarkTaskSpec.pilot());
    }

    static void validateCandidatePatch(Path candidatePatch, PublicBenchmarkTaskSpec spec) {
        try {
            if (Files.isSymbolicLink(candidatePatch) || Files.size(candidatePatch) == 0
                    || Files.size(candidatePatch) > MAX_CANDIDATE_PATCH_BYTES) {
                throw new IllegalArgumentException("candidate patch must be a non-empty regular non-symlink file within size limit");
            }
            String patch = Files.readString(candidatePatch, StandardCharsets.UTF_8);
            if (!patch.startsWith("diff --git ")) {
                throw new IllegalArgumentException("candidate patch must start with a git diff header");
            }
            if (patch.indexOf('\0') >= 0 || patch.contains("new file mode 120000")
                    || patch.contains("old mode 120000") || patch.contains("GIT binary patch")) {
                throw new IllegalArgumentException("candidate patch contains forbidden link or binary content");
            }
            List<String> paths = new ArrayList<>();
            for (String line : patch.split("\\R")) {
                if (line.startsWith("diff --git ")) {
                    String[] fields = line.substring("diff --git ".length()).split(" ");
                    if (fields.length != 2 || !fields[0].startsWith("a/") || !fields[1].startsWith("b/")) {
                        throw new IllegalArgumentException("candidate patch has malformed diff header");
                    }
                    paths.add(fields[0].substring(2));
                    paths.add(fields[1].substring(2));
                } else if (line.startsWith("--- ") || line.startsWith("+++ ")) {
                    String value = line.substring(4).split("\\t", 2)[0];
                    if (!"/dev/null".equals(value)) {
                        if (!(value.startsWith("a/") || value.startsWith("b/"))) {
                            throw new IllegalArgumentException("candidate patch has unsafe file header");
                        }
                        paths.add(value.substring(2));
                    }
                }
            }
            if (paths.isEmpty()) throw new IllegalArgumentException("candidate patch has no file changes");
            for (String path : paths) validateCandidatePath(path, spec);
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("cannot read candidate patch", e);
        }
    }

    static void validateCandidatePath(String value) {
        validateCandidatePath(value, PublicBenchmarkTaskSpec.pilot());
    }

    static void validateCandidatePath(String value, PublicBenchmarkTaskSpec spec) {
        PublicBenchmarkTaskSpec.validateSourcePath(spec.productionRoots(), value);
    }

    private static String readTaskId(Path taskYaml) {
        try {
            return Files.readAllLines(taskYaml, StandardCharsets.UTF_8).stream()
                    .filter(line -> line.startsWith("instance_id:"))
                    .map(line -> line.substring("instance_id:".length()).trim())
                    .findFirst().orElse("");
        } catch (Exception e) {
            throw new IllegalArgumentException("cannot read task.yaml", e);
        }
    }

    private static EvalResult result(Path runDir, PublicBenchmarkTaskSpec spec, Mode mode, EvalResult.RunStatus status,
                                     EvalResult.EvalVerdict verdict, EvalResult.ErrorCategory category,
                                     String reason, long growth, boolean warning,
                                     int executedTests, int successfulTests,
                                     String containerName, boolean stopConfirmed) {
        return new EvalResult(EvalResult.SCHEMA_VERSION, runDir.getFileName().toString(), spec.identity().id(),
                "public-" + mode.id(), status, verdict, category, reason, "public-verifier",
                List.of(
                        new EvalResult.Evidence("verifierLog", portable(runDir.resolve("verifier.log"))),
                        new EvalResult.Evidence("imageIdentity", portable(runDir.resolve("image-identity.json"))),
                        new EvalResult.Evidence("taskSpecFingerprint", spec.fingerprint()),
                        new EvalResult.Evidence("baseCommit", spec.identity().commit()),
                        new EvalResult.Evidence("testsSha256", spec.testsSha256()),
                        new EvalResult.Evidence("diskGrowthBytes", Long.toString(growth)),
                        new EvalResult.Evidence("diskWarning", Boolean.toString(warning)),
                        new EvalResult.Evidence("executedSelectedTests", Integer.toString(executedTests)),
                        new EvalResult.Evidence("successfulSelectedTests", Integer.toString(successfulTests)),
                        new EvalResult.Evidence("containerName", containerName),
                        new EvalResult.Evidence("containerStopConfirmed", Boolean.toString(stopConfirmed)),
                        new EvalResult.Evidence("containerRetained", "true"),
                        new EvalResult.Evidence("modelCalls", "disabled")),
                List.of());
    }

    public enum Mode {
        BASELINE("baseline"), GOLD("gold"), MOCK_CANDIDATE("mock-candidate");

        private final String id;
        Mode(String id) { this.id = id; }
        public String id() { return id; }

        static Mode parse(String value) {
            for (Mode mode : values()) if (mode.id.equals(value)) return mode;
            throw new IllegalArgumentException("public pilot mode must be gold or mock-candidate");
        }
    }

    private static String portable(Path path) {
        return path.toAbsolutePath().normalize().toString().replace('\\', '/');
    }

    @FunctionalInterface
    interface CommandExecutor {
        CommandResult execute(List<String> command, Duration timeout, String containerName) throws Exception;
    }

    record CommandResult(int exitCode, boolean timedOut, String output) {}

    static final class ProcessCommandExecutor {
        static CommandResult execute(List<String> command, Duration timeout,
                                             String containerName) throws Exception {
            Process process = new ProcessBuilder(new ArrayList<>(command)).redirectErrorStream(true).start();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            Thread reader = new Thread(() -> copy(process.getInputStream(), output),
                    "public-benchmark-output");
            reader.setDaemon(true);
            reader.start();
            boolean completed = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!completed) {
                process.destroy();
                if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly();
                requireContainerStopped(containerName, true, PublicBenchmarkRunner::runDockerControl);
            } else {
                requireContainerStopped(containerName, false, PublicBenchmarkRunner::runDockerControl);
            }
            reader.join(5_000);
            return new CommandResult(completed ? process.exitValue() : -1, !completed,
                    output.toString(StandardCharsets.UTF_8));
        }

        private static void copy(InputStream input, ByteArrayOutputStream output) {
            try (input; output) {
                input.transferTo(output);
            } catch (Exception ignored) { }
        }
    }

    /** Local inspection only; a full image ID prevents tag drift, not untrusted image provenance. */
    static ImageIdentity resolveImage(String reference, DockerControl control) throws Exception {
        if (reference == null || !reference.matches("[A-Za-z0-9][A-Za-z0-9._/@:-]{0,254}")) {
            throw new IllegalArgumentException("invalid Docker image reference");
        }
        DockerControlResult result = control.execute(
                List.of("docker", "image", "inspect", "--format={{.Id}}", reference), Duration.ofSeconds(15));
        String id = result.output().trim();
        if (result.exitCode() != 0 || !id.matches("sha256:[0-9a-f]{64}")) {
            throw new IllegalStateException("local image resolution failed: " + reference);
        }
        return new ImageIdentity(reference, id);
    }

    static void writeImageRequest(Path path, String reference) throws Exception {
        new com.fasterxml.jackson.databind.ObjectMapper().writeValue(path.toFile(),
                java.util.Map.of("requestedReference", reference, "resolutionStatus", "not_resolved"));
    }

    static void writeImageIdentity(Path path, ImageIdentity identity) throws Exception {
        new com.fasterxml.jackson.databind.ObjectMapper().writeValue(path.toFile(), identity);
    }

    record ImageIdentity(String requestedReference, String imageId) {
        ImageIdentity {
            if (requestedReference == null || requestedReference.isBlank()
                    || imageId == null || !imageId.matches("sha256:[0-9a-f]{64}")) {
                throw new IllegalArgumentException("full local image identity required");
            }
        }
    }

    static String containerName(String role) {
        return "taoplan-public-" + role + "-" + UUID.randomUUID().toString().replace("-", "");
    }

    static void requireContainerStopped(String containerName, boolean stopFirst,
                                        DockerControl control) throws Exception {
        if (stopFirst) {
            stopContainer(containerName, control);
        }
        DockerControlResult inspect = inspectContainer(containerName, control);
        if (!stopFirst && inspect.exitCode() == 0 && "true".equals(inspect.output().trim())) {
            stopContainer(containerName, control);
            inspect = inspectContainer(containerName, control);
        }
        if (inspect.exitCode() != 0 || !"false".equals(inspect.output().trim())) {
            throw new IllegalStateException("container stop could not be confirmed for " + containerName
                    + ": " + inspect.output());
        }
    }

    private static void stopContainer(String containerName, DockerControl control) throws Exception {
        DockerControlResult stop = control.execute(
                List.of("docker", "stop", "--time", "5", containerName), Duration.ofSeconds(15));
        if (stop.exitCode() != 0) {
            throw new IllegalStateException("cannot stop trial container " + containerName
                    + ": " + stop.output());
        }
    }

    private static DockerControlResult inspectContainer(String containerName,
                                                         DockerControl control) throws Exception {
        return control.execute(List.of("docker", "inspect", "--format={{.State.Running}}", containerName),
                Duration.ofSeconds(15));
    }

    static DockerControlResult runDockerControl(List<String> command, Duration timeout) throws Exception {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> ProcessCommandExecutor.copy(process.getInputStream(), output),
                "public-benchmark-docker-control");
        reader.setDaemon(true);
        reader.start();
        if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("Docker control command timed out");
        }
        reader.join(5_000);
        return new DockerControlResult(process.exitValue(), output.toString(StandardCharsets.UTF_8));
    }

    @FunctionalInterface
    interface DockerControl {
        DockerControlResult execute(List<String> command, Duration timeout) throws Exception;
    }

    record DockerControlResult(int exitCode, String output) {}
}
