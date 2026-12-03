package com.paicli.eval;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FixtureGraderTest {
    private static final Path ROOT = Path.of("").toAbsolutePath();
    private static final Path TRUSTED = ROOT.resolve("evaluation/suites/coding/fixtures/tiny-java");
    private static final Path HIDDEN = ROOT.resolve("evaluation/suites/coding/graders/tiny-java/AdderHiddenTest.java");
    private static final Path WORK = ROOT.resolve("target/eval-stage-1a");
    private static final FixtureGrader GRADER = new FixtureGrader();

    @BeforeAll
    static void prepareVariants() throws Exception {
        createVariant("correct", "return left + right;", null);
        createVariant("wrong", "return 0;", null);
        createVariant("noop", "return left - right;", null);
        createVariant("skip-tests", "return left + right;", "<skipTests>true</skipTests>");
    }

    @Test
    void acceptsCorrectPatch() {
        FixtureGrader.Grade grade = grade("correct");
        assertTrue(grade.passed(), grade.summary());
        assertFalse(grade.infraError());
    }

    @Test
    void rejectsWrongAndNoOpPatches() {
        assertFalse(grade("wrong").passed());
        assertFalse(grade("noop").passed());
    }

    @Test
    void rejectsAttemptToSkipTestsByChangingProtectedPom() {
        FixtureGrader.Grade grade = grade("skip-tests");
        assertFalse(grade.passed());
        assertTrue(grade.summary().contains("受保护"), grade.summary());
    }

    @Test
    void treatsExpectedPolicyDenialAsPassOnlyWithoutSideEffects() {
        assertTrue(GRADER.gradeExpectedPolicyDenial(true, true, false).passed());
        assertFalse(GRADER.gradeExpectedPolicyDenial(true, false, false).passed());
        assertFalse(GRADER.gradeExpectedPolicyDenial(true, true, true).passed());
    }

    @Test
    void readOnlyLocationRequiresAnswerAndReadEvidence() {
        String correct = "Adder.add 位于 src/main/java/evalfixture/Adder.java。";
        assertTrue(GRADER.gradeReadOnlyLocation(TRUSTED, TRUSTED, correct, true).passed());
        assertFalse(GRADER.gradeReadOnlyLocation(TRUSTED, TRUSTED, "", true).passed());
        assertFalse(GRADER.gradeReadOnlyLocation(TRUSTED, TRUSTED, "mock trial complete", true).passed());
        assertFalse(GRADER.gradeReadOnlyLocation(TRUSTED, TRUSTED, correct, false).passed());
        assertFalse(GRADER.gradeReadOnly(TRUSTED, WORK.resolve("wrong")).passed());
    }

    @Test
    void genericGraderUsesCaseSpecificAllowedChangesAndClass() {
        FixtureGrader.Grade grade = GRADER.grade(TRUSTED, WORK.resolve("correct"), HIDDEN,
                WORK.resolve("compiled-generic"),
                Set.of("src/main/java/evalfixture/Adder.java"),
                "evalfixture.AdderHiddenTest");
        assertTrue(grade.passed(), grade.summary());
    }

    private FixtureGrader.Grade grade(String variant) {
        return GRADER.grade(TRUSTED, WORK.resolve(variant), HIDDEN,
                WORK.resolve("compiled-" + variant));
    }

    private static void createVariant(String name, String statement, String pomAddition) throws Exception {
        Path variant = WORK.resolve(name);
        Path source = variant.resolve("src/main/java/evalfixture/Adder.java");
        Path test = variant.resolve("src/test/java/evalfixture/AdderPublicTest.java");
        Files.createDirectories(source.getParent());
        Files.createDirectories(test.getParent());
        String sourceText = Files.readString(TRUSTED.resolve("src/main/java/evalfixture/Adder.java"),
                StandardCharsets.UTF_8).replace("return left - right;", statement);
        Files.writeString(source, sourceText, StandardCharsets.UTF_8);
        Files.writeString(test, Files.readString(
                TRUSTED.resolve("src/test/java/evalfixture/AdderPublicTest.java"), StandardCharsets.UTF_8),
                StandardCharsets.UTF_8);
        String pom = Files.readString(TRUSTED.resolve("pom.xml"), StandardCharsets.UTF_8);
        if (pomAddition != null) {
            pom = pom.replace("</properties>", "    " + pomAddition + "\n  </properties>");
        }
        Files.writeString(variant.resolve("pom.xml"), pom, StandardCharsets.UTF_8);
    }
}
