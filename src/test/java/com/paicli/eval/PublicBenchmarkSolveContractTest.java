package com.paicli.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PublicBenchmarkSolveContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String HASH = "a".repeat(64);
    private static final String IMAGE = "sha256:" + HASH;
    @TempDir Path temp;

    @Test void roundTripsAndReadsBoundedFile() throws Exception {
        var contract = valid();
        assertEquals(contract, PublicBenchmarkSolveContract.parse(contract.toJson()));
        Path file = temp.resolve("proposal.json");
        Files.writeString(file, contract.toJson());
        assertEquals(contract, PublicBenchmarkSolveContract.read(file));
        assertThrows(UnsupportedOperationException.class, () -> contract.readRoots().add("other/"));
    }

    @Test void rejectsMissingUnknownSecretAndPatchFieldsWithoutEchoing() throws Exception {
        ObjectNode missing = tree();
        missing.remove("authorizationSha256");
        rejected(missing);
        for (String field : List.of("apiKey", "goldPatch", "testPatch", "authorized", "backend")) {
            ObjectNode node = tree();
            node.put(field, "sensitive-sentinel");
            var error = rejected(node);
            assertEquals("invalid public solve proposal", error.getMessage());
            assertNull(error.getCause());
        }
        ObjectNode budget = tree();
        ((ObjectNode) budget.get("budget")).put("apiKey", "sensitive-sentinel");
        rejected(budget);
    }

    @Test void rejectsDuplicateFieldsTrailingTokensAndScalarCoercion() throws Exception {
        String text = valid().toJson();
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkSolveContract.parse(
                text.replace("\"mode\":\"react\"", "\"mode\":\"react\",\"mode\":\"react\"")));
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkSolveContract.parse(text + " {}"));
        ObjectNode node = tree();
        node.put("repetitions", "1");
        rejected(node);
        node = tree();
        node.put("outerTimeoutMillis", 180000.1);
        rejected(node);
        node = tree();
        node.putArray("readRoots").add(1);
        rejected(node);
    }

    @Test void rejectsWrongTaskCommitAndUnpinnedIdentities() throws Exception {
        for (String field : List.of("instanceId", "baseCommit", "specFingerprint", "verifierImageId",
                "agentImageId", "agentJarSha256", "authorizationSha256", "schemaVersion")) {
            ObjectNode node = tree();
            node.put(field, "incorrect");
            rejected(node);
        }
    }

    @Test void restrictsPilotModeCountProviderModelAndEndpoint() throws Exception {
        for (String field : List.of("mode", "provider", "model", "endpoint")) {
            ObjectNode node = tree();
            node.put(field, "other");
            rejected(node);
        }
        ObjectNode node = tree();
        node.put("repetitions", 2);
        rejected(node);
    }

    @Test void rejectsZeroNegativeOverflowAndFractionalBudgets() throws Exception {
        for (String field : List.of("maxLlmCalls", "maxTotalTokens", "maxToolCalls", "maxElapsedMillis")) {
            for (long value : new long[]{0, -1}) {
                ObjectNode node = tree();
                ((ObjectNode) node.get("budget")).put(field, value);
                rejected(node);
            }
            ObjectNode node = tree();
            ((ObjectNode) node.get("budget")).put(field, 1.5);
            rejected(node);
        }
        ObjectNode node = tree();
        ((ObjectNode) node.get("budget")).put("maxLlmCalls", Long.MAX_VALUE);
        rejected(node);
    }

    @Test void requiresOuterTimeoutToExceedAgentBudget() throws Exception {
        ObjectNode node = tree();
        node.put("outerTimeoutMillis", 120000);
        rejected(node);
        node.put("outerTimeoutMillis", 119999);
        rejected(node);
        node.put("outerTimeoutMillis", 120001);
        assertNotNull(PublicBenchmarkSolveContract.parse(node.toString()));
    }

    @Test void rejectsEscapesBroadTestAndDuplicateSourceRoots() throws Exception {
        for (String root : List.of("/tmp/", "../src/", "C:/src/", "javaparser-core/",
                "javaparser-core/src/test/java/", PublicBenchmarkSolveContract.SOURCE_ROOT + "../",
                PublicBenchmarkSolveContract.SOURCE_ROOT + ".git/",
                PublicBenchmarkSolveContract.SOURCE_ROOT + "test/")) {
            ObjectNode node = tree();
            node.putArray("readRoots").add(root);
            rejected(node);
        }
        ObjectNode node = tree();
        node.putArray("writeRoots").add(PublicBenchmarkSolveContract.SOURCE_ROOT)
                .add(PublicBenchmarkSolveContract.SOURCE_ROOT);
        rejected(node);
    }

    @Test void rejectsWriteScopeOutsideReadScopeAndProtectedOverlap() throws Exception {
        ObjectNode node = tree();
        node.putArray("readRoots").add(PublicBenchmarkSolveContract.SOURCE_ROOT + "a/");
        rejected(node);
        for (String path : List.of("javaparser-core/", PublicBenchmarkSolveContract.SOURCE_ROOT,
                PublicBenchmarkSolveContract.SOURCE_ROOT + "Node.java")) {
            node = tree();
            node.putArray("protectedPaths").add(path);
            rejected(node);
        }
    }

    @Test void rejectsMissingOrAdditionalEgressAndUnsafeAuthorizationReferences() throws Exception {
        ObjectNode node = tree();
        node.putArray("egressCategories").add("gold-patch");
        rejected(node);
        node = tree();
        node.withArray("egressCategories").add("hidden-tests");
        rejected(node);
        for (String reference : List.of("../auth.json", "C:/auth.json", "/auth.json", "auth/", "api_key=secret")) {
            node = tree();
            node.put("authorizationRef", reference);
            rejected(node);
        }
    }

    @Test void bindsProposalToIndependentlyProvidedIdentitiesAndSpecification() throws Exception {
        var spec = specification();
        var contract = valid();
        assertDoesNotThrow(() -> contract.requireMatches(spec, IMAGE, IMAGE, HASH, HASH));
        assertThrows(IllegalArgumentException.class, () -> contract.requireMatches(spec, "sha256:" + "b".repeat(64), IMAGE, HASH, HASH));
        assertThrows(IllegalArgumentException.class, () -> contract.requireMatches(spec, IMAGE, "sha256:" + "b".repeat(64), HASH, HASH));
        assertThrows(IllegalArgumentException.class, () -> contract.requireMatches(spec, IMAGE, IMAGE, "b".repeat(64), HASH));
        assertThrows(IllegalArgumentException.class, () -> contract.requireMatches(spec, IMAGE, IMAGE, HASH, "b".repeat(64)));
        assertThrows(IllegalArgumentException.class, () -> contract.requireMatches(PublicBenchmarkTaskSpec.pilot(), IMAGE, IMAGE, HASH, HASH));
        ObjectNode node = tree();
        node.put("specFingerprint", "b".repeat(64));
        var stale = PublicBenchmarkSolveContract.parse(node.toString());
        assertThrows(IllegalArgumentException.class, () -> stale.requireMatches(spec, IMAGE, IMAGE, HASH, HASH));
    }

    @Test void leavesMockContractClosedAndRejectsOversizedInput() throws Exception {
        Path file = temp.resolve("solve.json");
        Files.writeString(file, valid().toJson());
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentInput.read(file));
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkSolveContract.parse(" ".repeat(65537)));
        Files.writeString(file, " ".repeat(65537));
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkSolveContract.read(file));
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkSolveContract.read(temp));
    }

    private static PublicBenchmarkTaskSpec specification() {
        return new PublicBenchmarkTaskSpec(PublicBenchmarkTaskSpec.identity(PublicBenchmarkSolveContract.TASK),
                List.of(PublicBenchmarkSolveContract.SOURCE_ROOT),
                PublicBenchmarkSolveContract.SOURCE_ROOT + "com/github/javaparser/ast/Node.java",
                List.of(new PublicBenchmarkTaskSpec.Selector("NodeTest#findNodeByRange", true)),
                null, null, null, HASH);
    }

    private static PublicBenchmarkSolveContract valid() {
        return new PublicBenchmarkSolveContract(PublicBenchmarkSolveContract.VERSION,
                PublicBenchmarkSolveContract.TASK, specification().identity().commit(), specification().fingerprint(),
                IMAGE, IMAGE, HASH, "react", 1, "glm", "glm-4.5-air", PublicBenchmarkSolveContract.ENDPOINT,
                new EvalCase.Budget(20, 60000, 16, 120000), 180000,
                List.of(PublicBenchmarkSolveContract.SOURCE_ROOT), List.of(PublicBenchmarkSolveContract.SOURCE_ROOT),
                List.of("javaparser-core-testing/", "gold.patch", "test.patch"),
                List.of("reviewed-problem-statement", "scoped-production-source", "trial-conversation-and-tool-results"),
                "authorization/operator-record.json", HASH);
    }

    private static ObjectNode tree() throws Exception { return (ObjectNode) JSON.readTree(valid().toJson()); }
    private static IllegalArgumentException rejected(ObjectNode node) {
        return assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkSolveContract.parse(node.toString()));
    }
}
