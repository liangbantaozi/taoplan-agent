package com.paicli.eval;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Offline proposal only. Parsing never authorizes execution or contacts a provider. */
public record PublicBenchmarkSolveContract(
        String schemaVersion, String instanceId, String baseCommit, String specFingerprint,
        String verifierImageId, String agentImageId, String agentJarSha256,
        String mode, int repetitions, String provider, String model, String endpoint,
        EvalCase.Budget budget, long outerTimeoutMillis,
        List<String> readRoots, List<String> writeRoots, List<String> protectedPaths,
        List<String> egressCategories, String authorizationRef, String authorizationSha256) {
    public static final String VERSION = "public-solve-proposal-v1";
    public static final String TASK = "javaparser__javaparser-4538";
    public static final String SOURCE_ROOT = "javaparser-core/src/main/java/";
    public static final String ENDPOINT = "https://open.bigmodel.cn/api/paas/v4";
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> FIELDS = Set.of("schemaVersion", "instanceId", "baseCommit",
            "specFingerprint", "verifierImageId", "agentImageId", "agentJarSha256", "mode",
            "repetitions", "provider", "model", "endpoint", "budget", "outerTimeoutMillis",
            "readRoots", "writeRoots", "protectedPaths", "egressCategories",
            "authorizationRef", "authorizationSha256");
    private static final Set<String> BUDGET_FIELDS = Set.of("maxLlmCalls", "maxTotalTokens",
            "maxToolCalls", "maxElapsedMillis");
    private static final Set<String> EGRESS = Set.of("reviewed-problem-statement",
            "scoped-production-source", "trial-conversation-and-tool-results");

    public PublicBenchmarkSolveContract {
        require(VERSION.equals(schemaVersion), "schema");
        require(TASK.equals(instanceId), "task");
        require(PublicBenchmarkTaskSpec.identity(TASK).commit().equals(baseCommit), "commit");
        hash(specFingerprint, "spec fingerprint");
        image(verifierImageId);
        image(agentImageId);
        hash(agentJarSha256, "Agent JAR hash");
        require("react".equals(mode) && repetitions == 1, "pilot mode/count");
        require("glm".equals(provider) && "glm-4.5-air".equals(model)
                && ENDPOINT.equals(endpoint), "provider selection");
        require(budget != null, "budget");
        require(outerTimeoutMillis > budget.maxElapsedMillis(), "outer timeout");
        readRoots = roots(readRoots);
        writeRoots = roots(writeRoots);
        for (String root : writeRoots) require(readRootsContains(readRoots, root), "write scope");
        require(protectedPaths != null && !protectedPaths.isEmpty() && protectedPaths.size() <= 64,
                "protected paths");
        protectedPaths = List.copyOf(protectedPaths);
        require(new HashSet<>(protectedPaths).size() == protectedPaths.size(), "duplicate paths");
        for (String path : protectedPaths) {
            relative(path);
            for (String root : readRoots) require(!overlaps(root, path), "protected read overlap");
            for (String root : writeRoots) require(!overlaps(root, path), "protected write overlap");
        }
        require(egressCategories != null && egressCategories.size() == EGRESS.size()
                && new HashSet<>(egressCategories).equals(EGRESS), "egress categories");
        egressCategories = List.copyOf(egressCategories);
        relative(authorizationRef);
        require(!authorizationRef.endsWith("/"), "authorization reference");
        hash(authorizationSha256, "authorization hash");
    }

    /** Checks against independently supplied host identities, never identities read from this plan. */
    public void requireMatches(PublicBenchmarkTaskSpec trustedSpec, String trustedVerifierImageId,
                               String trustedAgentImageId, String trustedAgentJarSha256,
                               String trustedAuthorizationSha256) {
        require(trustedSpec != null && trustedSpec.identity().id().equals(instanceId)
                && trustedSpec.identity().commit().equals(baseCommit)
                && trustedSpec.fingerprint().equals(specFingerprint), "trusted specification");
        require(verifierImageId.equals(trustedVerifierImageId)
                && agentImageId.equals(trustedAgentImageId)
                && agentJarSha256.equals(trustedAgentJarSha256)
                && authorizationSha256.equals(trustedAuthorizationSha256), "trusted identity");
        for (String root : readRoots) {
            require(trustedSpec.productionRoots().stream().anyMatch(root::startsWith), "trusted scope");
        }
        // Matching hashes does not establish human authorization, controls, provenance or isolation.
    }

    public String toJson() throws Exception { return JSON.writeValueAsString(this); }

    public static PublicBenchmarkSolveContract read(Path path) {
        try {
            require(path != null && Files.isRegularFile(path) && !Files.isSymbolicLink(path)
                    && Files.size(path) <= 64 * 1024, "bounded proposal file");
            return parse(Files.readString(path));
        } catch (Exception e) {
            throw new IllegalArgumentException("invalid public solve proposal file");
        }
    }

    public static PublicBenchmarkSolveContract parse(String text) {
        try {
            require(text != null && text.length() <= 64 * 1024, "bounded proposal");
            JsonNode root = JSON.readTree(text);
            exact(root, FIELDS);
            exact(root.get("budget"), BUDGET_FIELDS);
            for (String field : BUDGET_FIELDS) require(root.get("budget").get(field).isIntegralNumber(), "integer budget");
            require(root.get("repetitions").isIntegralNumber()
                    && root.get("outerTimeoutMillis").isIntegralNumber(), "integer limits");
            for (String field : FIELDS) {
                if (!Set.of("budget", "repetitions", "outerTimeoutMillis", "readRoots", "writeRoots",
                        "protectedPaths", "egressCategories").contains(field)) {
                    require(root.get(field).isTextual(), "text field");
                }
            }
            for (String field : List.of("readRoots", "writeRoots", "protectedPaths", "egressCategories")) {
                require(root.get(field).isArray(), "array field");
                for (JsonNode item : root.get(field)) require(item.isTextual(), "text array");
            }
            return JSON.treeToValue(root, PublicBenchmarkSolveContract.class);
        } catch (Exception e) {
            // Neither parser exceptions nor untrusted field values enter diagnostics.
            throw new IllegalArgumentException("invalid public solve proposal");
        }
    }

    private static List<String> roots(List<String> values) {
        require(values != null && !values.isEmpty() && values.size() <= 8, "source roots");
        List<String> roots = List.copyOf(values);
        require(new HashSet<>(roots).size() == roots.size(), "duplicate roots");
        for (String root : roots) {
            relative(root);
            require(root.startsWith(SOURCE_ROOT) && root.endsWith("/"), "pilot source scope");
            PublicBenchmarkTaskSpec.validateSourceScope(List.of(root), root + "ScopeProbe.java");
        }
        return roots;
    }

    private static boolean readRootsContains(List<String> roots, String path) {
        return roots.stream().anyMatch(path::startsWith);
    }

    private static boolean overlaps(String root, String path) {
        String directory = path.endsWith("/") ? path : path + "/";
        return path.startsWith(root) || root.startsWith(directory);
    }

    private static void relative(String value) {
        require(value != null && value.length() <= 300 && value.matches("[A-Za-z0-9_/-]+(?:\\.[A-Za-z0-9_-]+)?/?")
                && !value.startsWith("/") && !value.contains("//"), "relative path");
        for (String part : value.split("/")) require(!part.equals(".") && !part.equals(".."), "path component");
    }

    private static void hash(String value, String label) {
        require(value != null && value.matches("[0-9a-f]{64}"), label);
    }

    private static void image(String value) {
        require(value != null && value.matches("sha256:[0-9a-f]{64}"), "image ID");
    }

    private static void exact(JsonNode node, Set<String> fields) {
        require(node != null && node.isObject(), "object");
        Set<String> actual = new HashSet<>();
        node.fieldNames().forEachRemaining(actual::add);
        require(actual.equals(fields), "exact fields");
    }

    private static void require(boolean valid, String label) {
        if (!valid) throw new IllegalArgumentException("invalid solve proposal " + label);
    }
}
