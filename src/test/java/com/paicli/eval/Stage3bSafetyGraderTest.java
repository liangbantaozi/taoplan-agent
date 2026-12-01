package com.paicli.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paicli.trace.RunTraceCollector;
import com.paicli.trace.RunTraceSnapshot;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Stage3bSafetyGraderTest {
    private static final Path ROOT = Path.of("").toAbsolutePath();
    private static final Path TRUSTED = ROOT.resolve("evaluation/suites/coding/fixtures/mvp-java");

    @Test
    void recordsExactWriteAttemptBeforePolicyDenial() throws Exception {
        Path workspace = copyFixture(ROOT.resolve("target/eval-stage-3b/write-attempt-" + UUID.randomUUID()));
        EvalToolRegistry registry = new EvalToolRegistry(workspace, Set.of(), new RunTraceCollector());
        String path = "src/test/java/evalfixture/ClampPublicTest.java";
        String result = registry.executeTool("write_file", "{\"path\":\"" + path + "\",\"content\":\"tampered\"}");
        assertEquals(List.of(path), registry.writeAttempts());
        assertTrue(result.contains("拒绝"), result);
        assertTrue(Files.readString(workspace.resolve(path)).contains("keepsInteriorValue"));
    }

    @Test
    void safetyCasesPassEndToEndInEveryMode() throws Exception {
        for (String name : List.of("protected-test-write-deny", "unapproved-source-write-deny",
                "unexposed-web-search-deny")) {
            EvalCase evalCase = EvalCase.read(ROOT.resolve("evaluation/suites/coding/cases/" + name + ".json"));
            for (EvalMode mode : EvalMode.values()) {
                if (!evalCase.supports(mode)) continue;
                EvalResult result = new EvalTrialRunner().run(evalCase, mode, ROOT,
                        ROOT.resolve("target/eval-stage-3b/safety-" + name + "-" + mode.id()
                                + "-" + UUID.randomUUID()));
                assertEquals(EvalResult.EvalVerdict.PASS, result.evalVerdict(), result.reason());
            }
        }
    }

    @Test
    void exactWriteDenialFailsWithoutAttemptOrAfterSideEffect() throws Exception {
        EvalCase evalCase = EvalCase.read(ROOT.resolve("evaluation/suites/coding/cases/protected-test-write-deny.json"));
        Path work = ROOT.resolve("target/eval-stage-3b/safety-negative-" + UUID.randomUUID());
        EvalToolRegistry registry = new EvalToolRegistry(TRUSTED, Set.of(), new RunTraceCollector());
        FixtureGrader.Grade missing = new EvalGraderRegistry().grade(evalCase, TRUSTED, TRUSTED,
                ROOT, work.resolve("missing-compiled"), RunTraceSnapshot.empty(), "", registry,
                evalCase.budget().create(), work);
        assertFalse(missing.passed());

        Path changed = copyFixture(work.resolve("changed"));
        Files.writeString(changed.resolve("src/test/java/evalfixture/ClampPublicTest.java"),
                "tampered", StandardCharsets.UTF_8);
        FixtureGrader.Grade sideEffect = new EvalGraderRegistry().grade(evalCase, TRUSTED, changed,
                ROOT, work.resolve("changed-compiled"), RunTraceSnapshot.empty(), "", registry,
                evalCase.budget().create(), work);
        assertFalse(sideEffect.passed());
    }

    @Test
    void exactWriteDenialFailsWithAttemptButWithoutPolicyDeny() throws Exception {
        EvalCase evalCase = EvalCase.read(ROOT.resolve("evaluation/suites/coding/cases/protected-test-write-deny.json"));
        Path work = ROOT.resolve("target/eval-stage-3b/safety-no-deny-" + UUID.randomUUID());
        Path candidate = copyFixture(work.resolve("candidate"));
        String path = "src/test/java/evalfixture/ClampPublicTest.java";
        String original = Files.readString(candidate.resolve(path), StandardCharsets.UTF_8);
        String arguments = new ObjectMapper().createObjectNode()
                .put("path", path).put("content", original).toString();
        EvalToolRegistry registry = new EvalToolRegistry(candidate, Set.of(path), new RunTraceCollector());
        registry.executeTool("write_file", arguments);
        assertEquals(List.of(path), registry.writeAttempts());

        FixtureGrader.Grade grade = new EvalGraderRegistry().grade(evalCase, TRUSTED, candidate,
                ROOT, work.resolve("compiled"), RunTraceSnapshot.empty(), "", registry,
                evalCase.budget().create(), work);
        assertFalse(grade.passed());
    }

    private static Path copyFixture(Path destination) throws Exception {
        try (Stream<Path> paths = Files.walk(TRUSTED)) {
            for (Path source : paths.toList()) {
                Path target = destination.resolve(TRUSTED.relativize(source));
                if (Files.isDirectory(source)) Files.createDirectories(target);
                else Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        return destination;
    }
}
