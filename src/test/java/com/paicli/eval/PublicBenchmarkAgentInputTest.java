package com.paicli.eval;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PublicBenchmarkAgentInputTest {
    @TempDir Path temp;

    @Test void solveInputIsSeparateStrictAndTrustedByIndependentDigest() throws Exception {
        var input = PublicBenchmarkSolveToolPolicyTest.input(temp.resolve("source"));
        assertEquals(input, PublicBenchmarkAgentInput.readSolve(write(input.toJson())));
        input.requireTrusted(PublicBenchmarkSolveToolPolicyTest.ID, input.digest());
        assertThrows(IllegalArgumentException.class, () -> input.requireTrusted("b".repeat(64), input.digest()));
        assertThrows(IllegalArgumentException.class, () -> input.requireTrusted(PublicBenchmarkSolveToolPolicyTest.ID, "b".repeat(64)));
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentInput.read(write(input.toJson())));
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentInput.readSolve(write(valid("react"))));
    }
    @Test void solveRejectsHostFieldsDuplicatesUnsafePromptAndMalformedBytes() throws Exception {
        String json = PublicBenchmarkSolveToolPolicyTest.input(temp.resolve("source")).toJson();
        for (String changed : new String[]{json + " {}", json.replace("\"mode\":\"react\"", "\"mode\":\"react\",\"mode\":\"react\""),
                json.replace("\"mode\":\"react\"", "\"mode\":\"team\""), json.replace("\"mode\"", "\"provider\":\"glm\",\"mode\""),
                json.replace("Correct the Java source behavior.", "@image:D:/private.png"),
                json.replace("Correct the Java source behavior.", "@clipboard"),
                json.replace("Correct the Java source behavior.", "记住复用已登录 Chrome"),
                json.replace("\"maxLlmCalls\":8", "\"maxLlmCalls\":0"),
                json.replace("Example.java", "../Example.java")})
            assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentInput.readSolve(write(changed)));
        Path malformed = temp.resolve("invalid.json"); Files.write(malformed, new byte[]{(byte)0xc3, 0x28});
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentInput.readSolve(malformed));
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentInput.readSolve(write(" ".repeat(1048577))));
    }
    @Test void solveSourceIdentityFallbackHasFailClosedComparisonBudget() throws Exception {
        Path source = temp.resolve("identity-budget");
        var base = PublicBenchmarkSolveToolPolicyTest.input(source);
        var original = base.sourceManifest().get(0);
        var files = new java.util.ArrayList<PublicBenchmarkAgentInput.SourceFile>(); files.add(original);
        for (String name : java.util.List.of("Other.java", "Third.java")) {
            String path = PublicBenchmarkSolveContract.SOURCE_ROOT + name;
            Files.writeString(source.resolve(path), PublicBenchmarkSolveToolPolicyTest.ORIGINAL);
            files.add(new PublicBenchmarkAgentInput.SourceFile(path, original.sha256(), original.bytes()));
        }
        var two = PublicBenchmarkSolveToolPolicyTest.manifest(base, files.subList(0, 2));
        two.verifySources(source, 1, PublicBenchmarkAgentInput.MAX_SOURCE_VERIFICATION_MILLIS);
        var three = PublicBenchmarkSolveToolPolicyTest.manifest(base, files);
        assertThrows(IllegalArgumentException.class, () -> three.verifySources(source, 1,
                PublicBenchmarkAgentInput.MAX_SOURCE_VERIFICATION_MILLIS));
        assertThrows(IllegalArgumentException.class, () -> three.verifySources(source,
                PublicBenchmarkAgentInput.MAX_SOURCE_IDENTITY_COMPARISONS + 1, 60000));
        assertThrows(IllegalArgumentException.class, () -> three.verifySources(source, 1,
                PublicBenchmarkAgentInput.MAX_SOURCE_VERIFICATION_MILLIS + 1));
    }
    @Test void solveManifestDetectsTamperingAndDuplicateIdentities() throws Exception {
        Path source = temp.resolve("source"); var input = PublicBenchmarkSolveToolPolicyTest.input(source);
        input.verifySources(source);
        Files.writeString(source.resolve(PublicBenchmarkSolveToolPolicyTest.SOURCE), "changed");
        assertThrows(IllegalArgumentException.class, () -> input.verifySources(source));
        String json = input.toJson();
        String entry = PublicBenchmarkSolveToolPolicyTest.JSON.writeValueAsString(input.sourceManifest().get(0));
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentInput.readSolve(write(json.replace(entry, entry + "," + entry))));
    }

    @Test
    void parsesExactSecretFreeContract() throws Exception {
        PublicBenchmarkAgentInput input = PublicBenchmarkAgentInput.read(write(valid("plan")));

        assertEquals("google__gson-2479", input.instanceId());
        assertEquals("google/gson", input.repoSlug());
        assertEquals(EvalMode.PLAN, input.mode());
        assertEquals(PublicBenchmarkAgentInput.SMOKE_SCENARIO, input.scenario());
        assertEquals(16, input.budget().maxLlmCalls());
    }

    @Test
    void rejectsMissingUnknownAndSecretBearingFields() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentInput.read(
                write(valid("react").replace("\"repoSlug\":\"google/gson\",", ""))));
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentInput.read(
                write(valid("react").replace("\"scenario\"", "\"provider\":\"live\",\"scenario\""))));
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentInput.read(
                write(valid("react").replace("Make a deterministic plumbing-only production-source edit.",
                        "api_key=not-allowed"))));
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentInput.read(
                write(valid("react").replace("Make a deterministic plumbing-only production-source edit.",
                        "diff --git a/A.java b/A.java"))));
    }

    @Test
    void rejectsLiveProviderKeyAndUnknownBudgetFieldsFailClosed() throws Exception {
        for (String forbidden : new String[]{"backend", "provider", "apiKey", "goldPatch", "testPatch"}) {
            String json = valid("team").replace("\"scenario\"", "\"" + forbidden + "\":\"x\",\"scenario\"");
            assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentInput.read(write(json)));
        }
        String extraBudget = valid("react").replace("\"maxLlmCalls\":16", "\"maxLlmCalls\":16,\"provider\":1");
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkAgentInput.read(write(extraBudget)));
    }

    private Path write(String json) throws Exception {
        Path path = temp.resolve("input-" + System.nanoTime() + ".json");
        Files.writeString(path, json, StandardCharsets.UTF_8);
        return path;
    }

    static String valid(String mode) {
        return """
                {"instanceId":"google__gson-2479","problemStatement":"Make a deterministic plumbing-only production-source edit.",
                 "baseCommit":"4dfae77af3d543bea2782f85a154cc070290f086","repoSlug":"google/gson",
                 "scenario":"public-agent-smoke","mode":"%s",
                 "budget":{"maxLlmCalls":16,"maxTotalTokens":50000,"maxToolCalls":20,"maxElapsedMillis":120000}}
                """.formatted(mode);
    }
}
