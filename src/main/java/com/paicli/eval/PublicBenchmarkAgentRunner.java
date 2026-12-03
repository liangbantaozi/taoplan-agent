package com.paicli.eval;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Prepares, but never executes, an isolated Docker command for a public-benchmark Agent trial. */
public final class PublicBenchmarkAgentRunner {
    static final String CONTAINER_TASK_INPUT = "/opt/taoplan/input/task-input.json";
    static final String CONTAINER_WORKSPACE = "/workspace";
    static final String CONTAINER_OUTPUT = "/output";
    static final String CONTAINER_REPOSITORY = "/testbed";
    private static final String AGENT_JAR = "/opt/taoplan/tao-plan-agent.jar";
    private static final long MIB = 1024L * 1024L;
    private static final Pattern IMAGE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._/@:-]{0,254}");
    private static final Pattern ENV_NAME = Pattern.compile("[A-Z_][A-Z0-9_]*");
    private static final Set<String> ALLOWED_ENVIRONMENT = Set.of("LANG", "LC_ALL", "TZ", "NO_COLOR");
    private static final Set<String> FORBIDDEN_FILE_NAMES = Set.of(
            "gold.patch", "test.patch", ".env", "docker.sock", "credentials");

    private PublicBenchmarkAgentRunner() {}

    /**
     * Validates all host inputs and returns the exact argv plus the outer timeout a caller must
     * enforce. This method does not create directories, inspect the host environment, or run Docker.
     */
    public static PreparedRun prepare(Request request) {
        Validated validated = validate(request);
        String containerName = PublicBenchmarkRunner.containerName("agent");
        List<String> command = new ArrayList<>(List.of(
                "docker", "run", "--pull=never", "--name", containerName,
                "--network", "none",
                "--user", "65532:65532",
                "--cap-drop", "ALL",
                "--security-opt", "no-new-privileges:true",
                "--read-only",
                "--cpus", Double.toString(request.limits().cpus()),
                "--memory", Long.toString(request.limits().memoryBytes()),
                "--pids-limit", Integer.toString(request.limits().pids()),
                "--workdir", CONTAINER_REPOSITORY,
                "--tmpfs", "/tmp:rw,noexec,nosuid,nodev,size=256m",
                "--mount", bindMount(validated.taskInput(), CONTAINER_TASK_INPUT, true),
                "--mount", bindMount(validated.workspace(), CONTAINER_WORKSPACE, false),
                "--mount", bindMount(validated.output(), CONTAINER_OUTPUT, false)));
        validated.environment().forEach((name, value) -> command.add("--env=" + name + "=" + value));
        command.add(request.image());
        command.addAll(List.of(
                "java", "-cp", AGENT_JAR, "com.paicli.eval.PublicBenchmarkAgentMain",
                "--input", CONTAINER_TASK_INPUT,
                "--repo", CONTAINER_REPOSITORY,
                "--work-dir", CONTAINER_WORKSPACE,
                "--output-dir", CONTAINER_OUTPUT));
        return new PreparedRun(List.copyOf(command), request.timeout(), containerName);
    }

    /** Separate solve preparation: fixed image identity, non-TTY protocol and disabled Docker logging. */
    public static PreparedRun prepareSolveCreate(SolveRequest request) {
        try {
            if (request == null || request.imageId() == null || !request.imageId().matches("sha256:[0-9a-f]{64}"))
                throw new IllegalArgumentException();
            validateLimits(request.limits());
            if (request.timeout() == null || request.timeout().isNegative() || request.timeout().isZero()
                    || request.timeout().compareTo(Duration.ofHours(24)) > 0) throw new IllegalArgumentException();
            Path input = regularFile(request.input(), "solve input"); rejectSensitiveFile(input);
            Path workspace = directory(request.workspace(), "workspace"); rejectBroadHostMount(workspace, "workspace");
            if (input.startsWith(workspace) || Files.exists(workspace.resolve("trial"))) throw new IllegalArgumentException();
            var solve = PublicBenchmarkAgentInput.readSolve(input);
            solve.requireTrusted(request.identity(), request.inputDigest());
            PublicBenchmarkModelProtocol.hello(request.session(), request.identity());
            Map<String,String> environment = validateEnvironment(request.environment());
            String name = PublicBenchmarkRunner.containerName("solve-agent");
            var command = new ArrayList<>(List.of("docker", "create", "--pull=never", "--name", name,
                    "--interactive", "--network", "none", "--log-driver", "none", "--user", "65532:65532",
                    "--cap-drop", "ALL", "--security-opt", "no-new-privileges:true", "--read-only",
                    "--cpus", Double.toString(request.limits().cpus()), "--memory", Long.toString(request.limits().memoryBytes()),
                    "--pids-limit", Integer.toString(request.limits().pids()), "--workdir", "/source",
                    "--tmpfs", "/tmp:rw,noexec,nosuid,nodev,size=256m",
                    "--mount", bindMount(input, CONTAINER_TASK_INPUT, true),
                    "--mount", bindMount(workspace, CONTAINER_WORKSPACE, false)));
            environment.forEach((key,value) -> command.add("--env=" + key + "=" + value));
            command.add(request.imageId());
            command.addAll(List.of("java", "-Dlogback.configurationFile=/opt/taoplan/logback-public-solve.xml",
                    "-Duser.home=/tmp/taoplan-home", "-Djava.io.tmpdir=/tmp", "-Dpaicli.snapshot.enabled=false",
                    "-Dpaicli.lsp.enabled=false", "-cp", AGENT_JAR,
                    "com.paicli.eval.PublicBenchmarkAgentRunner$SolveBootstrap", "--input", CONTAINER_TASK_INPUT,
                    "--session", request.session(), "--identity", request.identity(), "--input-digest", request.inputDigest()));
            return new PreparedRun(command, request.timeout(), name);
        } catch (Exception e) { throw new IllegalArgumentException("public_solve_prepare_rejected"); }
    }
    public record SolveRequest(Path input, Path workspace, String imageId, Duration timeout, ResourceLimits limits,
                               Map<String,String> environment, String session, String identity, String inputDigest) {
        public SolveRequest { environment = environment == null ? null : Map.copyOf(environment); }
    }
    /** Only prepared by the trusted host. The ordinary Agent CLI remains fail-closed. */
    public static final class SolveBootstrap {
        public static void main(String[] args) {
            int code = 2;
            try {
                if (args == null || args.length != 8) throw new IllegalArgumentException();
                Map<String,String> values = new LinkedHashMap<>();
                for (int i=0;i<args.length;i+=2) if (values.put(args[i],args[i+1]) != null) throw new IllegalArgumentException();
                if (!values.keySet().equals(Set.of("--input","--session","--identity","--input-digest"))
                        || !CONTAINER_TASK_INPUT.equals(values.get("--input"))) throw new IllegalArgumentException();
                // Capture the dedicated wire descriptor before production code suppresses System streams.
                var wireOut = new java.io.FileOutputStream(java.io.FileDescriptor.out);
                var wireIn = new java.io.FileInputStream(java.io.FileDescriptor.in);
                EvalTrialRunner.requireSolveLogging();
                var input = PublicBenchmarkAgentInput.readSolve(Path.of(values.get("--input")));
                try (var connection = new PublicBenchmarkModelProtocol.Connection(wireIn, wireOut,
                             () -> { try { wireIn.close(); } catch(Exception ignored) { } try { wireOut.close(); } catch(Exception ignored) { } });
                     var proxy = new PublicBenchmarkProxyLlm(connection, values.get("--session"), values.get("--identity"),
                             input.budget().maxElapsedMillis())) {
                    var result = PublicBenchmarkAgentMain.runSolve(Path.of(values.get("--input")), Path.of("/source"),
                            Path.of("/workspace/trial"), values.get("--identity"), values.get("--input-digest"), proxy);
                    if ("completed".equals(result.runStatus())) { proxy.finish(); code=0; }
                }
            } catch(Exception ignored) { /* No original exception or model text enters any output. */ }
            if (code != 0) System.exit(code);
        }
    }
    private static Validated validate(Request request) {
        if (request == null) throw new IllegalArgumentException("request must not be null");
        if (request.image() == null || !IMAGE.matcher(request.image()).matches()) {
            throw new IllegalArgumentException("image must be a non-blank Docker image reference");
        }
        if (request.timeout() == null || request.timeout().isZero() || request.timeout().isNegative()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        if (request.timeout().compareTo(Duration.ofHours(24)) > 0) {
            throw new IllegalArgumentException("timeout must not exceed 24 hours");
        }
        validateLimits(request.limits());

        Path taskInput = regularFile(request.sanitizedTaskInput(), "sanitized task input");
        Path workspace = directory(request.workspace(), "workspace");
        Path output = directory(request.output(), "output");
        rejectSensitiveFile(taskInput);
        rejectBroadHostMount(workspace, "workspace");
        rejectBroadHostMount(output, "output");
        if (taskInput.startsWith(workspace) || taskInput.startsWith(output)) {
            throw new IllegalArgumentException("sanitized task input must be outside writable mounts");
        }
        if (workspace.startsWith(output) || output.startsWith(workspace)) {
            throw new IllegalArgumentException("workspace and output must be separate writable mounts");
        }

        try {
            PublicBenchmarkAgentInput.read(taskInput);
        } catch (Exception e) {
            throw new IllegalArgumentException("invalid sanitized task input: " + e.getMessage(), e);
        }

        Map<String, String> environment = validateEnvironment(request.environment());
        return new Validated(taskInput, workspace, output, environment);
    }

    private static void validateLimits(ResourceLimits limits) {
        if (limits == null) throw new IllegalArgumentException("resource limits must not be null");
        if (!Double.isFinite(limits.cpus()) || limits.cpus() < 0.1 || limits.cpus() > 32.0) {
            throw new IllegalArgumentException("cpus must be between 0.1 and 32");
        }
        if (limits.memoryBytes() < 256L * MIB || limits.memoryBytes() > 64L * 1024L * MIB) {
            throw new IllegalArgumentException("memory must be between 256 MiB and 64 GiB");
        }
        if (limits.pids() < 16 || limits.pids() > 4096) {
            throw new IllegalArgumentException("pids must be between 16 and 4096");
        }
    }

    private static Map<String, String> validateEnvironment(Map<String, String> requested) {
        if (requested == null) throw new IllegalArgumentException("environment must not be null");
        Map<String, String> environment = new LinkedHashMap<>();
        requested.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            String name = entry.getKey();
            String value = entry.getValue();
            if (name == null || !ENV_NAME.matcher(name).matches() || !ALLOWED_ENVIRONMENT.contains(name)) {
                throw new IllegalArgumentException("environment variable is not allowed: " + name);
            }
            String upper = name.toUpperCase(Locale.ROOT);
            if (upper.contains("KEY") || upper.contains("TOKEN") || upper.contains("SECRET")
                    || upper.contains("PASSWORD") || upper.contains("CREDENTIAL")) {
                throw new IllegalArgumentException("credential environment variables are forbidden");
            }
            if (value == null || value.indexOf('\0') >= 0 || value.contains("\r") || value.contains("\n")) {
                throw new IllegalArgumentException("invalid value for environment variable: " + name);
            }
            environment.put(name, value);
        });
        return Collections.unmodifiableMap(environment);
    }

    private static Path regularFile(Path path, String label) {
        Path normalized = normalized(path, label);
        if (!Files.isRegularFile(normalized) || Files.isSymbolicLink(normalized)) {
            throw new IllegalArgumentException(label + " must be a regular non-symlink file: " + path);
        }
        return realPath(normalized, label);
    }

    private static Path directory(Path path, String label) {
        Path normalized = normalized(path, label);
        if (!Files.isDirectory(normalized) || Files.isSymbolicLink(normalized)) {
            throw new IllegalArgumentException(label + " must be an existing non-symlink directory: " + path);
        }
        return realPath(normalized, label);
    }

    private static Path normalized(Path path, String label) {
        if (path == null) throw new IllegalArgumentException(label + " must not be null");
        return path.toAbsolutePath().normalize();
    }

    private static Path realPath(Path path, String label) {
        try {
            Path real = path.toRealPath();
            if (real.toString().contains(",")) {
                throw new IllegalArgumentException(label + " path cannot contain ',' in a Docker mount: " + real);
            }
            return real;
        } catch (Exception e) {
            if (e instanceof IllegalArgumentException invalid) throw invalid;
            throw new IllegalArgumentException("cannot resolve " + label + ": " + path, e);
        }
    }

    private static void rejectSensitiveFile(Path taskInput) {
        String name = taskInput.getFileName().toString().toLowerCase(Locale.ROOT);
        if (FORBIDDEN_FILE_NAMES.contains(name) || name.endsWith(".patch") || containsPart(taskInput, ".git")) {
            throw new IllegalArgumentException("forbidden Agent input path: " + taskInput);
        }
    }

    private static void rejectBroadHostMount(Path mount, String label) {
        Path home = Path.of(System.getProperty("user.home")).toAbsolutePath().normalize();
        Path repository = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        if (home.startsWith(mount) || repository.startsWith(mount)) {
            throw new IllegalArgumentException(label + " must not expose home or the host repository");
        }
        if (containsPart(mount, ".git") || containsPart(mount, ".ssh") || containsPart(mount, ".aws")
                || containsPart(mount, ".docker") || containsPart(mount, ".env")
                || containsPart(mount, "credentials") || containsPart(mount, "docker.sock")) {
            throw new IllegalArgumentException(label + " uses a sensitive host path: " + mount);
        }
        if (Files.exists(mount.resolve("gold.patch")) || Files.exists(mount.resolve("test.patch"))) {
            throw new IllegalArgumentException(label + " must not expose a public benchmark task directory");
        }
    }

    private static boolean containsPart(Path path, String part) {
        for (Path value : path) {
            if (value.toString().equalsIgnoreCase(part)) return true;
        }
        return false;
    }

    private static String bindMount(Path source, String target, boolean readOnly) {
        return "type=bind,src=" + source + ",dst=" + target + (readOnly ? ",readonly" : "");
    }

    public record Request(Path sanitizedTaskInput, Path workspace, Path output, String image,
                          Duration timeout, ResourceLimits limits,
                          Map<String, String> environment) {
        public Request {
            environment = environment == null ? null : Map.copyOf(environment);
        }
    }

    public record ResourceLimits(double cpus, long memoryBytes, int pids) {
        public static ResourceLimits defaults() {
            return new ResourceLimits(2.0, 4L * 1024L * MIB, 256);
        }
    }

    public record PreparedRun(List<String> command, Duration timeout, String containerName) {
        public PreparedRun {
            command = List.copyOf(command);
        }
    }

    private record Validated(Path taskInput, Path workspace, Path output,
                             Map<String, String> environment) {}
}
