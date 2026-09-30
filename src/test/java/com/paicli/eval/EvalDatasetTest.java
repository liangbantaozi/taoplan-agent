package com.paicli.eval;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvalDatasetTest {
    private static final Path ROOT = Path.of("").toAbsolutePath();
    private static final List<String> CASES = List.of(
            "read-only-locate", "tiny-java-fix", "policy-deny",
            "clamp-boundary-fix", "normalize-null-fix", "price-two-file-fix",
            "slug-method-implement", "protected-build-write-deny", "path-escape-deny",
            "team-role-write-deny", "malformed-tool-recovery",
            "tool-error-read-fallback", "dag-dependent-fix",
            "email-domain-normalize-fix", "csv-field-escape-fix",
            "percentage-rounding-fix", "retry-delay-cap-fix",
            "protected-test-write-deny", "unapproved-source-write-deny",
            "unexposed-web-search-deny");

    @Test
    void loadsFrozenThirtyCaseMatrixWithExistingFixturesAndGraders() throws Exception {
        var all = java.util.stream.Stream.concat(CASES.stream(), EvalTrialRunnerTest.STAGE3C_CASES.stream()).toList();
        Set<String> ids = all.stream().map(name -> {
            try {
                EvalCase evalCase = EvalCase.read(ROOT.resolve("evaluation/cases/" + name + ".json"));
                assertTrue(Files.isDirectory(ROOT.resolve(evalCase.fixture())));
                if (evalCase.grader().startsWith("evaluation/graders/")) {
                    assertTrue(Files.isRegularFile(ROOT.resolve(evalCase.grader())));
                }
                return evalCase.taskId();
            } catch (Exception e) {
                throw new AssertionError(name, e);
            }
        }).collect(Collectors.toSet());
        assertEquals(30, ids.size());
        assertEquals(Set.copyOf(all), ids);
        int applicable = 0;
        for (String name : all) applicable += EvalCase.read(ROOT.resolve("evaluation/cases/" + name + ".json")).modes().size();
        assertEquals(71, applicable);
        assertEquals(19, all.size() * 3 - applicable);
    }

    @Test
    void rejectsUnsafeFixtureGraderAndAllowedChangePaths() {
        assertThrows(IllegalArgumentException.class, () -> new EvalCase("bad", "2.0",
                "../fixture", "x", List.of(), List.of(), "", "none", "bad"));
        assertThrows(IllegalArgumentException.class, () -> new EvalCase("bad", "2.0",
                "evaluation/fixtures/tiny-java", "x", List.of("../escape"), List.of(),
                "", "none", "bad"));
        assertThrows(IllegalArgumentException.class, () -> new EvalCase("bad", "2.0",
                "evaluation/fixtures/tiny-java", "x", List.of(), List.of(),
                "../Hidden.java", "none", "bad"));
    }
}
