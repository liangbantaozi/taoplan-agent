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
}
