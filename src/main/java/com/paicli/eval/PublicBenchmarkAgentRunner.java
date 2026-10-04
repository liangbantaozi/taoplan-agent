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
