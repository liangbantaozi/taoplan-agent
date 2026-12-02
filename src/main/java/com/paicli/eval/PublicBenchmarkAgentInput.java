package com.paicli.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Strict, secret-free input contract for the public-benchmark plumbing smoke. */
public record PublicBenchmarkAgentInput(
        String instanceId,
        String problemStatement,
        String baseCommit,
        String repoSlug,
        String scenario,
        EvalMode mode,
        EvalCase.Budget budget,
        List<String> productionRoots,
        String smokeSource
) {
    public static final String SCHEMA_VERSION = "public-agent-input-v2";
    public static final String SMOKE_SCENARIO = "public-agent-smoke";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> ROOT_FIELDS = Set.of(
            "instanceId", "problemStatement", "baseCommit", "repoSlug", "scenario", "mode", "budget");
    private static final Set<String> BUDGET_FIELDS = Set.of(
            "maxLlmCalls", "maxTotalTokens", "maxToolCalls", "maxElapsedMillis");
    private static final Pattern INSTANCE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
    private static final Pattern COMMIT = Pattern.compile("[0-9a-fA-F]{40}");
    private static final Pattern REPOSITORY = Pattern.compile(
            "[A-Za-z0-9][A-Za-z0-9._-]{0,99}/[A-Za-z0-9][A-Za-z0-9._-]{0,99}");
    private static final Pattern SECRET_TEXT = Pattern.compile(
            "(?is)(-----BEGIN [A-Z ]*PRIVATE KEY-----|bearer\\s+[a-z0-9._~+/-]+=*|"
                    + "(?:api[_-]?key|token|secret|password)\\s*[:=]\\s*\\S+)");
    private static final Pattern PATCH_TEXT = Pattern.compile(
            "(?is)(^|\\n)diff --git |(^|\\n)--- a/|(^|\\n)\\+\\+\\+ b/|gold\\.patch|test\\.patch");

    public PublicBenchmarkAgentInput(String instanceId, String problemStatement, String baseCommit,
                                     String repoSlug, String scenario, EvalMode mode, EvalCase.Budget budget) {
        this(instanceId, problemStatement, baseCommit, repoSlug, scenario, mode, budget,
                PublicBenchmarkTaskSpec.pilot().productionRoots(), PublicBenchmarkTaskSpec.pilot().smokeSource());
    }

    public PublicBenchmarkAgentInput {
        requireMatch(instanceId, INSTANCE, "instanceId");
        if (problemStatement == null || problemStatement.isBlank() || problemStatement.length() > 100_000) {
            throw new IllegalArgumentException("problemStatement must contain 1..100000 characters");
        }
        if (SECRET_TEXT.matcher(problemStatement).find() || PATCH_TEXT.matcher(problemStatement).find()) {
            throw new IllegalArgumentException("problemStatement contains forbidden secret or patch material");
        }
        requireMatch(baseCommit, COMMIT, "baseCommit");
        requireMatch(repoSlug, REPOSITORY, "repoSlug");
        if (!SMOKE_SCENARIO.equals(scenario)) {
            throw new IllegalArgumentException("only the deterministic public-agent-smoke scenario is allowed");
        }
        if (mode == null) throw new IllegalArgumentException("mode is required");
        if (budget == null) throw new IllegalArgumentException("budget is required");
        productionRoots = List.copyOf(productionRoots);
        PublicBenchmarkTaskSpec.validateSourceScope(productionRoots, smokeSource);
    }

    public void requirePinnedIdentity() {
        var identity = PublicBenchmarkTaskSpec.identity(instanceId);
        if (!identity.repo().equals(repoSlug) || !identity.commit().equals(baseCommit)) {
            throw new IllegalArgumentException("public task identity mismatch");
        }
    }

    public static PublicBenchmarkAgentInput read(Path path) throws Exception {
        if (path == null || !Files.isRegularFile(path) || Files.isSymbolicLink(path)) {
            throw new IllegalArgumentException("input must be a regular non-symlink JSON file");
        }
        JsonNode root = JSON.readTree(path.toFile());
        requireObject(root, "input");
        boolean scoped = root.has("productionRoots") || root.has("smokeSource");
        var fields = new java.util.HashSet<>(ROOT_FIELDS);
        if (scoped) { fields.add("productionRoots"); fields.add("smokeSource"); }
        requireExactFields(root, fields, "input");
        if (!scoped && !"google__gson-2479".equals(requiredText(root, "instanceId"))) {
            throw new IllegalArgumentException("new tasks require reviewed production scope");
        }
        List<String> roots = new java.util.ArrayList<>();
        if (scoped) {
            if (!root.path("productionRoots").isArray()) throw new IllegalArgumentException("productionRoots must be an array");
            for (JsonNode item : root.path("productionRoots")) {
                if (!item.isTextual()) throw new IllegalArgumentException("production root must be text");
                roots.add(item.textValue());
            }
        } else roots.addAll(PublicBenchmarkTaskSpec.pilot().productionRoots());
        JsonNode budget = root.get("budget");
        requireObject(budget, "budget");
        requireExactFields(budget, BUDGET_FIELDS, "budget");
        PublicBenchmarkAgentInput parsed = new PublicBenchmarkAgentInput(
                requiredText(root, "instanceId"),
                requiredText(root, "problemStatement"),
                requiredText(root, "baseCommit"),
                requiredText(root, "repoSlug"),
                requiredText(root, "scenario"),
                EvalMode.parse(requiredText(root, "mode")),
                new EvalCase.Budget(requiredInt(budget, "maxLlmCalls"),
                        requiredLong(budget, "maxTotalTokens"),
                        requiredInt(budget, "maxToolCalls"),
                        requiredLong(budget, "maxElapsedMillis")), roots,
                scoped ? requiredText(root, "smokeSource") : PublicBenchmarkTaskSpec.pilot().smokeSource());
        if (scoped) parsed.requirePinnedIdentity();
        return parsed;
    }

    private static void requireObject(JsonNode node, String label) {
        if (node == null || !node.isObject()) throw new IllegalArgumentException(label + " must be a JSON object");
    }

    private static void requireExactFields(JsonNode node, Set<String> expected, String label) {
        Set<String> actual = new java.util.HashSet<>();
        Iterator<String> names = node.fieldNames();
        names.forEachRemaining(actual::add);
        if (!actual.equals(expected)) {
            Set<String> missing = new java.util.HashSet<>(expected);
            missing.removeAll(actual);
            Set<String> unknown = new java.util.HashSet<>(actual);
            unknown.removeAll(expected);
            throw new IllegalArgumentException(label + " fields rejected; missing=" + missing + ", unknown=" + unknown);
        }
    }

    private static String requiredText(JsonNode node, String name) {
        JsonNode value = node.get(name);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException(name + " must be a non-blank string");
        }
        return value.asText();
    }

    private static int requiredInt(JsonNode node, String name) {
        JsonNode value = node.get(name);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new IllegalArgumentException(name + " must be an integer");
        }
        return value.intValue();
    }

    private static long requiredLong(JsonNode node, String name) {
        JsonNode value = node.get(name);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) {
            throw new IllegalArgumentException(name + " must be an integer");
        }
        return value.longValue();
    }

    private static void requireMatch(String value, Pattern pattern, String name) {
        if (value == null || !pattern.matcher(value).matches()) {
            throw new IllegalArgumentException(name + " has an invalid format");
        }
    }

    public static final String SOLVE_VERSION = "public-agent-solve-input-v1";
    public static final int MAX_SOLVE_INPUT_BYTES = 1024 * 1024;
    public static final int MAX_SOURCE_BYTES = 1024 * 1024;
    static final int MAX_SOURCE_IDENTITY_COMPARISONS = 50_000;
    static final long MAX_SOURCE_VERIFICATION_MILLIS = 60_000;
    private static final ObjectMapper SOLVE_JSON = new ObjectMapper(com.fasterxml.jackson.core.JsonFactory.builder()
            .enable(com.fasterxml.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(com.fasterxml.jackson.core.StreamReadConstraints.builder()
                    .maxNestingDepth(20).maxStringLength(MAX_SOLVE_INPUT_BYTES).maxNumberLength(20).build()).build())
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    public record SourceFile(String path, String sha256, long bytes) {
        public SourceFile {
            solvePath(path, false);
            solveRequire(path.startsWith(PublicBenchmarkSolveContract.SOURCE_ROOT) && path.endsWith(".java"));
            solveHash(sha256);
            solveRequire(bytes >= 0 && bytes <= MAX_SOURCE_BYTES);
        }
    }
    /** This is data, never execution authorization. Host must independently freeze its canonical digest. */
    public record SolveInput(String schemaVersion, String instanceId, String baseCommit, String mode,
                             String problemStatement, String executionIdentitySha256, EvalCase.Budget budget,
                             List<String> readRoots, List<String> writeRoots, List<String> protectedPaths,
                             List<SourceFile> sourceManifest) {
        public SolveInput {
            solveRequire(SOLVE_VERSION.equals(schemaVersion) && PublicBenchmarkSolveContract.TASK.equals(instanceId)
                    && PublicBenchmarkTaskSpec.identity(instanceId).commit().equals(baseCommit) && "react".equals(mode));
            solveRequire(problemStatement != null && !problemStatement.isBlank()
                    && problemStatement.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 100_000
                    && !SECRET_TEXT.matcher(problemStatement).find() && !PATCH_TEXT.matcher(problemStatement).find()
                    && !problemStatement.contains("@image:") && !problemStatement.contains("@clipboard")
                    && com.paicli.memory.ExplicitMemoryHints.browserLoginFact(problemStatement, List.of()) == null);
            solveHash(executionIdentitySha256); solveRequire(budget != null);
            readRoots = solveRoots(readRoots); writeRoots = solveRoots(writeRoots);
            for (String root : writeRoots) solveRequire(readRoots.stream().anyMatch(root::startsWith));
            solveRequire(protectedPaths != null && !protectedPaths.isEmpty() && protectedPaths.size() <= 64);
            protectedPaths = List.copyOf(protectedPaths);
            solveRequire(new java.util.HashSet<>(protectedPaths).size() == protectedPaths.size());
            for (String path : protectedPaths) {
                // .git is a forbidden metadata root, not a production-source path.
                if (!".git/".equals(path) && !".git".equals(path)) solvePath(path, path.endsWith("/"));
            }
            solveRequire(sourceManifest != null && !sourceManifest.isEmpty() && sourceManifest.size() <= 5000);
            sourceManifest = List.copyOf(sourceManifest);
            Set<String> names = new java.util.HashSet<>(); long total = 0;
            for (SourceFile file : sourceManifest) {
                solveRequire(file != null && names.add(file.path().toLowerCase(java.util.Locale.ROOT))
                        && readRoots.stream().anyMatch(file.path()::startsWith));
                for (String protectedPath : protectedPaths) solveRequire(!protectedFile(file.path(), protectedPath));
                total += file.bytes(); solveRequire(total <= 32L * 1024 * 1024);
            }
        }
        public String digest() {
            try { return sha256(SOLVE_JSON.writeValueAsBytes(this)); }
            catch (Exception e) { throw solveError(); }
        }
        public void requireTrusted(String trustedExecutionIdentity, String trustedInputDigest) {
            solveHash(trustedExecutionIdentity); solveHash(trustedInputDigest);
            solveRequire(executionIdentitySha256.equals(trustedExecutionIdentity) && digest().equals(trustedInputDigest));
        }
        public String toJson() {
            try { return SOLVE_JSON.writeValueAsString(this); } catch (Exception e) { throw solveError(); }
        }
        public Set<String> writableFiles() {
            return sourceManifest.stream().filter(f -> writeRoots.stream().anyMatch(f.path()::startsWith))
                    .map(SourceFile::path).collect(java.util.stream.Collectors.toUnmodifiableSet());
        }
        public void verifySources(Path root) {
            verifySources(root, MAX_SOURCE_IDENTITY_COMPARISONS, MAX_SOURCE_VERIFICATION_MILLIS);
        }
        // Smaller limits support deterministic boundary tests; production cannot loosen these defaults.
        void verifySources(Path root, int maximumComparisons, long maximumMillis) {
            long started = System.nanoTime();
            try {
                solveRequire(maximumComparisons > 0 && maximumComparisons <= MAX_SOURCE_IDENTITY_COMPARISONS
                        && maximumMillis > 0 && maximumMillis <= MAX_SOURCE_VERIFICATION_MILLIS);
                solveVerificationTime(started, maximumMillis);
                solveRequire(root != null && Files.isDirectory(root, java.nio.file.LinkOption.NOFOLLOW_LINKS));
                Path normalized = root.toAbsolutePath().normalize();
                solveRequire(normalized.equals(normalized.toRealPath()) && !Files.isSymbolicLink(normalized));
                Set<Object> keys = new java.util.HashSet<>();
                java.util.Map<String, java.util.List<Path>> sameContent = new java.util.HashMap<>();
                int aliasComparisons = 0;
                for (SourceFile file : sourceManifest) {
                    solveVerificationTime(started, maximumMillis);
                    Path path = solveResolve(normalized, file.path(), false);
                    var attributes = Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
                    if (attributes.fileKey() != null) solveRequire(keys.add(attributes.fileKey()));
                    byte[] bytes = boundedBytes(path, MAX_SOURCE_BYTES);
                    solveRequire(bytes.length == file.bytes() && sha256(bytes).equals(file.sha256()));
                    // Windows may supply no fileKey. Equal-content peers still require identity checks.
                    // Bound fallback IO; do not claim to discover hardlink aliases outside this manifest.
                    solveVerificationTime(started, maximumMillis);
                    var peers = sameContent.computeIfAbsent(file.sha256(), ignored -> new java.util.ArrayList<>());
                    for (Path peer : peers) {
                        solveRequire(++aliasComparisons <= maximumComparisons);
                        solveVerificationTime(started, maximumMillis);
                        solveRequire(!Files.isSameFile(path, peer));
                        solveVerificationTime(started, maximumMillis);
                    }
                    peers.add(path);
                    solveVerificationTime(started, maximumMillis);
                }
            } catch (Exception e) { throw solveError(); }
        }
    }

    public static SolveInput readSolve(Path path) {
        try {
            byte[] bytes = boundedBytes(path, MAX_SOLVE_INPUT_BYTES);
            String text = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            JsonNode root = SOLVE_JSON.readTree(text);
            solveExact(root, Set.of("schemaVersion", "instanceId", "baseCommit", "mode", "problemStatement",
                    "executionIdentitySha256", "budget", "readRoots", "writeRoots", "protectedPaths", "sourceManifest"));
            for (String field : List.of("schemaVersion", "instanceId", "baseCommit", "mode", "problemStatement", "executionIdentitySha256"))
                solveRequire(root.get(field).isTextual());
            solveExact(root.get("budget"), BUDGET_FIELDS);
            for (String field : BUDGET_FIELDS) solveRequire(root.get("budget").get(field).isIntegralNumber());
            for (String field : List.of("readRoots", "writeRoots", "protectedPaths")) {
                solveRequire(root.get(field).isArray()); for (JsonNode value : root.get(field)) solveRequire(value.isTextual());
            }
            solveRequire(root.get("sourceManifest").isArray());
            for (JsonNode file : root.get("sourceManifest")) {
                solveExact(file, Set.of("path", "sha256", "bytes"));
                solveRequire(file.get("path").isTextual() && file.get("sha256").isTextual()
                        && file.get("bytes").isIntegralNumber() && file.get("bytes").canConvertToLong());
            }
            return SOLVE_JSON.treeToValue(root, SolveInput.class);
        } catch (Exception e) { throw solveError(); }
    }
    static byte[] boundedBytes(Path path, int maximum) throws Exception {
        solveRequire(path != null && Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(path) && Files.size(path) <= maximum);
        try (var input = Files.newInputStream(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(maximum + 1); solveRequire(bytes.length <= maximum); return bytes;
        }
    }
    static Path solveResolve(Path root, String relative, boolean directory) throws Exception {
        solvePath(relative, directory);
        Path target = root.resolve(relative).normalize();
        // Retain the production PathGuard, then reject links/reparse aliases even when still inside root.
        solveRequire(new com.paicli.policy.PathGuard(root.toString()).resolveSafe(relative).equals(target));
        Path current = root;
        for (Path part : root.relativize(target)) {
            current = current.resolve(part);
            var a = Files.readAttributes(current, java.nio.file.attribute.BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
            solveRequire(!a.isSymbolicLink() && !a.isOther() && current.equals(current.toRealPath()));
        }
        solveRequire(directory ? Files.isDirectory(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                : Files.isRegularFile(target, java.nio.file.LinkOption.NOFOLLOW_LINKS));
        return target;
    }
    static void solvePath(String path, boolean directory) {
        solveRequire(path != null && path.length() <= 300 && path.matches("[A-Za-z0-9_$/-]+(?:\\.[A-Za-z0-9_$-]+)?/?")
                && !path.startsWith("/") && !path.contains("//") && path.endsWith("/") == directory);
        for (String part : path.split("/")) solveRequire(!part.equals(".") && !part.equals(".."));
    }
    private static List<String> solveRoots(List<String> roots) {
        solveRequire(roots != null && !roots.isEmpty() && roots.size() <= 8);
        roots = List.copyOf(roots); solveRequire(new java.util.HashSet<>(roots).size() == roots.size());
        for (String root : roots) { solvePath(root, true); solveRequire(root.startsWith(PublicBenchmarkSolveContract.SOURCE_ROOT)); }
        return roots;
    }
    private static boolean protectedFile(String file, String protectedPath) {
        return file.equals(protectedPath) || file.startsWith(protectedPath.endsWith("/") ? protectedPath : protectedPath + "/");
    }
    static String sha256(byte[] bytes) {
        try { return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (Exception e) { throw solveError(); }
    }
    private static void solveHash(String hash) { solveRequire(hash != null && hash.matches("[0-9a-f]{64}")); }
    private static void solveExact(JsonNode node, Set<String> fields) {
        solveRequire(node != null && node.isObject()); Set<String> actual = new java.util.HashSet<>();
        node.fieldNames().forEachRemaining(actual::add); solveRequire(actual.equals(fields));
    }
    private static void solveVerificationTime(long started, long maximumMillis) {
        // Cooperative only: a blocked filesystem call cannot be interrupted by this check.
        solveRequire((System.nanoTime() - started) / 1_000_000L < maximumMillis);
    }    static void solveRequire(boolean valid) { if (!valid) throw solveError(); }
    static IllegalArgumentException solveError() { return new IllegalArgumentException("public_solve_input_rejected"); }
}
