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
