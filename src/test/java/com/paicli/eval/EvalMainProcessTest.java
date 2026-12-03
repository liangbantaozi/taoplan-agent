package com.paicli.eval;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvalMainProcessTest {
    private static final Path ROOT = Path.of("").toAbsolutePath();

    @Test
    void evalMainRunsAsIsolatedChildProcess() throws Exception {
        Path trial = ROOT.resolve("target/eval-stage-1b/process-" + UUID.randomUUID());
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process process = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                "com.paicli.eval.EvalMain", "--case",
                ROOT.resolve("evaluation/suites/coding/cases/read-only-locate.json").toString(),
                "--repo", ROOT.toString(), "--trial-dir", trial.toString())
                .directory(ROOT.toFile()).redirectErrorStream(true).start();
        assertTrue(process.waitFor(30, TimeUnit.SECONDS));
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.exitValue(), output);
        assertTrue(Files.isRegularFile(trial.resolve("results/result.json")), output);
        assertTrue(output.contains("\"evalVerdict\" : \"pass\""), output);
    }
}
