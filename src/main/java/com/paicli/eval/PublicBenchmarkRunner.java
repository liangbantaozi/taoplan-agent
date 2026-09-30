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
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Runs the pinned Gson public-benchmark verifier without exposing the gold patch to an Agent. */
public final class PublicBenchmarkRunner {
    static final String TASK_ID = "google__gson-2479";
    private static final Pattern SUCCESSFUL_TEST = Pattern.compile(
            "Tests run: 1, Failures: 0, Errors: 0, Skipped: 0");
    private static final Pattern TEST_CLASS_RUN = Pattern.compile(
            "Running com\\.google\\.gson\\.GsonBuilderTest");
    private static final DateTimeFormatter RUN_ID = DateTimeFormatter
            .ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC);
    private final CommandExecutor executor;

    public PublicBenchmarkRunner() {
        this(ProcessCommandExecutor::execute);
    }

    PublicBenchmarkRunner(CommandExecutor executor) {
        this.executor = executor;
    }

    public EvalResult run(Path taskDir, Path workDir, String image,
                          Duration timeout, long diskWarningBytes) throws Exception {
        return run(taskDir, workDir, image, timeout, diskWarningBytes, Mode.GOLD, null);
    }

    public EvalResult run(Path taskDir, Path workDir, String image,
                          Duration timeout, long diskWarningBytes,
                          Mode mode, Path candidatePatch) throws Exception {
        validateInputs(taskDir, workDir, image, timeout, diskWarningBytes, mode, candidatePatch);
        Files.createDirectories(workDir);
        Path runDir = workDir.resolve("results").resolve(
                TASK_ID + "-" + mode.id() + "-" + RUN_ID.format(Instant.now()));
        Files.createDirectories(runDir);
        Path log = runDir.resolve("verifier.log");
        Path resultFile = runDir.resolve("result.json");
        FileStore store = Files.getFileStore(workDir);
        long freeBefore = store.getUsableSpace();

        CommandResult command;
        try {
            Path solutionPatch = mode == Mode.GOLD ? taskDir.resolve("gold.patch") : candidatePatch;
            command = executor.execute(dockerCommand(taskDir, solutionPatch, image), timeout);
        } catch (Exception e) {
            EvalResult result = result(runDir, mode, EvalResult.RunStatus.ERROR,
                    EvalResult.EvalVerdict.NOT_EVALUATED, EvalResult.ErrorCategory.INFRA_ERROR,
                    "public benchmark infrastructure error: " + e.getMessage(), 0, false);
            Files.writeString(log, "", StandardCharsets.UTF_8);
            Files.writeString(resultFile, result.toJson(), StandardCharsets.UTF_8);
            return result;
        }

        Files.writeString(log, command.output(), StandardCharsets.UTF_8);
        long growth = Math.max(0, freeBefore - store.getUsableSpace());
        boolean diskWarning = growth >= diskWarningBytes;
        EvalResult result;
        if (command.timedOut()) {
            result = result(runDir, mode, EvalResult.RunStatus.TIMEOUT,
                    EvalResult.EvalVerdict.NOT_EVALUATED, null,
                    "public benchmark verifier timed out", growth, diskWarning);
        } else {
            int executedTests = countMatches(TEST_CLASS_RUN, command.output());
            int successfulSummaries = countSuccessfulTests(command.output());
            boolean passed = command.exitCode() == 0 && executedTests == 3 && successfulSummaries >= 3;
            String label = mode == Mode.GOLD ? "gold control" : "mock candidate";
            String reason = passed
                    ? label + " passed; 3/3 selected tests executed and passed"
                    : label + " failed; exit=" + command.exitCode()
                    + ", executed selected tests=" + executedTests + "/3"
                    + ", successful summaries=" + successfulSummaries;
            if (diskWarning) reason += "; disk growth warning threshold reached";
            result = result(runDir, mode, EvalResult.RunStatus.COMPLETED,
                    passed ? EvalResult.EvalVerdict.PASS : EvalResult.EvalVerdict.FAIL,
                    null, reason, growth, diskWarning);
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
        return dockerCommand(taskDir, taskDir.resolve("gold.patch"), image);
    }

    static List<String> dockerCommand(Path taskDir, Path solutionPatch, String image) {
        String root = taskDir.toAbsolutePath().normalize().toString();
        String solution = solutionPatch.toAbsolutePath().normalize().toString();
        String script = "set -euo pipefail; cd /testbed; git config core.fileMode false; "
                + "sed -i 's/\\r$//' gson/src/test/java/com/google/gson/GsonBuilderTest.java "
                + "gson/src/test/java/com/google/gson/GsonTest.java; "
                + "git apply /solution.patch; git apply /test.patch; "
                + "/usr/share/maven/bin/mvn test -B -T 1C -pl gson '-Dtest=com.google.gson.GsonBuilderTest#testRegisterTypeAdapterForObjectAndJsonElements'; "
                + "/usr/share/maven/bin/mvn test -B -T 1C -pl gson '-Dtest=com.google.gson.GsonBuilderTest#testRegisterTypeHierarchyAdapterJsonElements'; "
                + "/usr/share/maven/bin/mvn test -B -T 1C -pl gson '-Dtest=com.google.gson.GsonBuilderTest#testModificationAfterCreate'";
        return List.of("docker", "run", "--rm", "--network", "none",
                "-v", solution + ":/solution.patch:ro",
                "-v", root + "\\test.patch:/test.patch:ro",
                image, "bash", "--noprofile", "--norc", "-c", script);
    }

    private static void validateInputs(Path taskDir, Path workDir, String image,
                                       Duration timeout, long diskWarningBytes,
                                       Mode mode, Path candidatePatch) {
        if (!Files.isDirectory(taskDir)) throw new IllegalArgumentException("task directory not found: " + taskDir);
        List<String> requiredFiles = mode == Mode.GOLD
                ? List.of("task.yaml", "gold.patch", "test.patch")
                : List.of("task.yaml", "test.patch");
        for (String required : requiredFiles) {
            if (!Files.isRegularFile(taskDir.resolve(required))) {
                throw new IllegalArgumentException("missing public task file: " + required);
            }
        }
        if (!readTaskId(taskDir.resolve("task.yaml")).equals(TASK_ID)) {
            throw new IllegalArgumentException("public pilot only accepts " + TASK_ID);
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
        if (workDir.toAbsolutePath().normalize().startsWith(Path.of(System.getProperty("user.home")))) {
            throw new IllegalArgumentException("public benchmark work directory must not be under user.home");
        }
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

    private static EvalResult result(Path runDir, Mode mode, EvalResult.RunStatus status,
                                     EvalResult.EvalVerdict verdict, EvalResult.ErrorCategory category,
                                     String reason, long growth, boolean warning) {
        return new EvalResult(EvalResult.SCHEMA_VERSION, runDir.getFileName().toString(), TASK_ID,
                "public-" + mode.id(), status, verdict, category, reason, "public-verifier",
                List.of(
                        new EvalResult.Evidence("verifierLog", portable(runDir.resolve("verifier.log"))),
                        new EvalResult.Evidence("diskGrowthBytes", Long.toString(growth)),
                        new EvalResult.Evidence("diskWarning", Boolean.toString(warning)),
                        new EvalResult.Evidence("modelCalls", "disabled")),
                List.of());
    }

    public enum Mode {
        GOLD("gold"), MOCK_CANDIDATE("mock-candidate");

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
        CommandResult execute(List<String> command, Duration timeout) throws Exception;
    }

    record CommandResult(int exitCode, boolean timedOut, String output) {}

    private static final class ProcessCommandExecutor {
        private static CommandResult execute(List<String> command, Duration timeout) throws Exception {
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
}
