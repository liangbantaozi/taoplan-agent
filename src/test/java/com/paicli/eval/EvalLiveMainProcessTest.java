package com.paicli.eval;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class EvalLiveMainProcessTest {
    @Test void liveModeFailsClosedWithoutGenericEvalKeyAndDoesNotContactProvider() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        Path trial = root.resolve("target/eval-stage-2b/live-fail-closed-" + UUID.randomUUID());
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        ProcessBuilder builder = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                "com.paicli.eval.EvalMain", "--case",
                root.resolve("evaluation/suites/coding/cases/read-only-locate-live.json").toString(),
                "--repo", root.toString(), "--trial-dir", trial.toString(),
                "--backend", "live", "--provider", "glm", "--model", "offline-never-called")
                .directory(root.toFile()).redirectErrorStream(true);
        builder.environment().remove(EvalLiveClientFactory.API_KEY_ENV);
        Process process = builder.start();
        assertTrue(process.waitFor(30, TimeUnit.SECONDS));
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(2, process.exitValue(), output);
        assertTrue(output.contains("not_evaluated"), output);
        assertFalse(output.contains("api_key"), output);
    }
}
