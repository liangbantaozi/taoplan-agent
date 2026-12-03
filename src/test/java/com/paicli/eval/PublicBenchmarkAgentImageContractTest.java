package com.paicli.eval;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublicBenchmarkAgentImageContractTest {
    private static final Path DOCKERFILE = Path.of(
            "evaluation/public/pilot/google__gson-2479/Dockerfile.agent-java17");

    @Test
    void genericTemplatesUseDeterministicTreeHashAndExplicitReviewedInputs() throws Exception {
        for (String name : new String[]{"Dockerfile.agent", "Dockerfile.verifier-offline"}) {
            String text = Files.readString(Path.of("evaluation/public", name));
            assertTrue(text.contains("export LC_ALL=C;"));
            assertTrue(text.contains("$BASELINE_TREE_SHA256"));
            assertTrue(text.contains("$BASE_COMMIT"));
            assertFalse(text.contains("COPY . "));
            assertFalse(text.contains("rm -"));
        }
    }

    @Test
    void pinsAuditedTaskSourceJava17AndMockOnlyRuntime() throws Exception {
        String dockerfile = Files.readString(DOCKERFILE);

        assertTrue(dockerfile.contains("FROM taoplan-eval/sweb-gson-2479:pilot-offline AS task-source"));
        assertTrue(dockerfile.contains("FROM maven:3.9.12-eclipse-temurin-17-noble"));
        assertTrue(dockerfile.contains("4dfae77af3d543bea2782f85a154cc070290f086"));
        assertTrue(dockerfile.contains("COPY --from=task-source --chown=65532:65532 /testbed /testbed"));
        assertTrue(dockerfile.contains("COPY --chown=65532:65532 tao-plan-agent.jar"));
        assertTrue(dockerfile.contains("com.paicli.eval.backend=\"mock\""));
        assertTrue(dockerfile.contains("USER 65532:65532"));
        assertTrue(dockerfile.contains("test ! -e /gold.patch"));
        assertTrue(dockerfile.contains("test ! -e /test.patch"));
    }

    @Test
    void buildContextCannotImportHostRepositoryOrHiddenBenchmarkMaterial() throws Exception {
        String dockerfile = Files.readString(DOCKERFILE);

        assertFalse(dockerfile.contains("COPY . "));
        assertFalse(dockerfile.contains("ADD . "));
        assertFalse(dockerfile.matches("(?s).*COPY(?! --from=)[^\\n]*(gold|test)\\.patch.*"));
        assertFalse(dockerfile.matches("(?s).*COPY(?! --from=)[^\\n]*\\.env.*"));
        assertFalse(dockerfile.matches("(?s).*COPY(?! --from=)[^\\n]*(?:/|\\s)(?:home|repo)(?:/|\\s).*"));
    }
}
