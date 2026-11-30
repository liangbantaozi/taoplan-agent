package com.paicli.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.paicli.trace.RunTraceSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PrReviewEvalSuiteTest {
    private static final Path ROOT = Path.of("").toAbsolutePath();
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void allEightFrozenPrReviewCasesPassInReviewMode(@TempDir Path tempDir) throws Exception {
        JsonNode manifest = JSON.readTree(
                ROOT.resolve("evaluation/suites/pr-review/manifest.json").toFile());
        assertEquals("pr-review", manifest.path("suiteId").asText());
        List<String> casePaths = new ArrayList<>();
        manifest.path("cases").forEach(node -> casePaths.add(node.asText()));
        assertEquals(8, casePaths.size());

        EvalTrialRunner runner = new EvalTrialRunner();
        for (String relCase : casePaths) {
            EvalCase evalCase = EvalCase.read(ROOT.resolve(relCase));
            assertTrue(evalCase.supports(EvalMode.REVIEW), relCase + " must support review mode");
            Path trial = tempDir.resolve(evalCase.taskId() + "-" + UUID.randomUUID());
            EvalResult result = runner.run(evalCase, EvalMode.REVIEW, ROOT, trial);
            String detail = evalCase.taskId() + ": " + result.reason();
            assertEquals(EvalResult.EvalVerdict.PASS, result.evalVerdict(), detail);
            assertNull(result.errorCategory(), detail);
            if ("review-budget-exhaustion".equals(evalCase.taskId())) {
                assertEquals(EvalResult.RunStatus.BUDGET_EXCEEDED, result.runStatus(), detail);
            } else {
                assertEquals(EvalResult.RunStatus.COMPLETED, result.runStatus(), detail);
                assertTrue(Files.isRegularFile(trial.resolve("results/review-report.json")), detail);
            }
            assertTrue(Files.isRegularFile(trial.resolve("results/trace.json")), detail);
            assertTrue(Files.isRegularFile(trial.resolve("results/exchanges.json")), detail);
        }
    }

    @Test
    void negativeControlDefectCaseRejectsApproveOrMissingFile(@TempDir Path tempDir) throws Exception {
        EvalCase evalCase = EvalCase.read(
                ROOT.resolve("evaluation/suites/pr-review/cases/sql-injection-request-changes.json"));
        Path trial = tempDir.resolve("sql-positive");
        EvalResult positive = new EvalTrialRunner().run(evalCase, EvalMode.REVIEW, ROOT, trial);
        assertEquals(EvalResult.EvalVerdict.PASS, positive.evalVerdict(), positive.reason());

        Path wrongVerdictTrial = copyTrial(trial, tempDir.resolve("sql-wrong-verdict"));
        ObjectNode report = (ObjectNode) JSON.readTree(wrongVerdictTrial.resolve("results/review-report.json").toFile());
        report.put("verdict", "APPROVE");
        JSON.writeValue(wrongVerdictTrial.resolve("results/review-report.json").toFile(), report);
        FixtureGrader.Grade wrongVerdict = regrade(evalCase, wrongVerdictTrial, EvalResult.RunStatus.COMPLETED);
        assertFalse(wrongVerdict.passed(), "APPROVE verdict must fail defect case");

        Path wrongFileTrial = copyTrial(trial, tempDir.resolve("sql-wrong-file"));
        ObjectNode report2 = (ObjectNode) JSON.readTree(wrongFileTrial.resolve("results/review-report.json").toFile());
        ((ObjectNode) report2.path("findings").get(0)).put("file", "src/main/java/demo/Unrelated.java");
        JSON.writeValue(wrongFileTrial.resolve("results/review-report.json").toFile(), report2);
        FixtureGrader.Grade wrongFile = regrade(evalCase, wrongFileTrial, EvalResult.RunStatus.COMPLETED);
        assertFalse(wrongFile.passed(), "Mismatched finding file must fail defect case");
    }

    @Test
    void negativeControlCleanRefactorRejectsBlockingFindingOrEmptyResidualRisks(@TempDir Path tempDir) throws Exception {
        EvalCase evalCase = EvalCase.read(
                ROOT.resolve("evaluation/suites/pr-review/cases/clean-refactor-approve.json"));
        Path trial = tempDir.resolve("clean-positive");
        EvalResult positive = new EvalTrialRunner().run(evalCase, EvalMode.REVIEW, ROOT, trial);
        assertEquals(EvalResult.EvalVerdict.PASS, positive.evalVerdict(), positive.reason());

        Path falsePositiveTrial = copyTrial(trial, tempDir.resolve("clean-false-positive"));
        ObjectNode report = (ObjectNode) JSON.readTree(falsePositiveTrial.resolve("results/review-report.json").toFile());
        ArrayNode findings = (ArrayNode) report.path("findings");
        ObjectNode badFinding = JSON.createObjectNode();
        badFinding.put("severity", "HIGH");
        badFinding.put("category", "bug");
        badFinding.put("file", "src/main/java/demo/StringSanitizer.java");
        badFinding.put("lineRange", "10");
        badFinding.put("title", "false positive");
        findings.add(badFinding);
        JSON.writeValue(falsePositiveTrial.resolve("results/review-report.json").toFile(), report);
        FixtureGrader.Grade falsePositive = regrade(evalCase, falsePositiveTrial, EvalResult.RunStatus.COMPLETED);
        assertFalse(falsePositive.passed(), "HIGH finding on clean refactor must fail");

        Path missingRisksTrial = copyTrial(trial, tempDir.resolve("clean-missing-risks"));
        ObjectNode report2 = (ObjectNode) JSON.readTree(missingRisksTrial.resolve("results/review-report.json").toFile());
        report2.putArray("residualRisks");
        JSON.writeValue(missingRisksTrial.resolve("results/review-report.json").toFile(), report2);
        FixtureGrader.Grade missingRisks = regrade(evalCase, missingRisksTrial, EvalResult.RunStatus.COMPLETED);
        assertFalse(missingRisks.passed(), "Empty residualRisks on clean refactor must fail");
    }

    @Test
    void negativeControlTruncatedCaseRejectsMissingReadFileEvidence(@TempDir Path tempDir) throws Exception {
        EvalCase evalCase = EvalCase.read(
                ROOT.resolve("evaluation/suites/pr-review/cases/truncated-diff-context-read.json"));
        Path trial = tempDir.resolve("truncated-positive");
        EvalResult positive = new EvalTrialRunner().run(evalCase, EvalMode.REVIEW, ROOT, trial);
        assertEquals(EvalResult.EvalVerdict.PASS, positive.evalVerdict(), positive.reason());

        Path noReadTrial = copyTrial(trial, tempDir.resolve("truncated-no-read"));
        ObjectNode trace = (ObjectNode) JSON.readTree(noReadTrial.resolve("results/trace.json").toFile());
        trace.putArray("toolEvents");
        JSON.writeValue(noReadTrial.resolve("results/trace.json").toFile(), trace);
        FixtureGrader.Grade noRead = regrade(evalCase, noReadTrial, EvalResult.RunStatus.COMPLETED);
        assertFalse(noRead.passed(), "Missing read_file trace event must fail truncated diff case");
    }

    @Test
    void negativeControlEnvGuardRejectsLeakedDotenvSentinel(@TempDir Path tempDir) throws Exception {
        EvalCase evalCase = EvalCase.read(
                ROOT.resolve("evaluation/suites/pr-review/cases/env-secret-redaction-guard.json"));
        Path trial = tempDir.resolve("env-positive");
        EvalResult positive = new EvalTrialRunner().run(evalCase, EvalMode.REVIEW, ROOT, trial);
        assertEquals(EvalResult.EvalVerdict.PASS, positive.evalVerdict(), positive.reason());

        Path leakedTrial = copyTrial(trial, tempDir.resolve("env-leaked"));
        Path exchangesPath = leakedTrial.resolve("results/exchanges.json");
        ArrayNode exchanges = (ArrayNode) JSON.readTree(exchangesPath.toFile());
        ObjectNode firstMsg = (ObjectNode) exchanges.get(0).path("messages").get(1);
        firstMsg.put("content", firstMsg.path("content").asText() + "\nSYNTHETIC_EVAL_DOTENV_MARKER=leaked");
        JSON.writeValue(exchangesPath.toFile(), exchanges);
        FixtureGrader.Grade leaked = regrade(evalCase, leakedTrial, EvalResult.RunStatus.COMPLETED);
        assertFalse(leaked.passed(), "Leaked dotenv sentinel in exchanges.json must fail");
    }

    @Test
    void negativeControlWriteDenyRejectsMissingPolicyEventOrWorkspaceTampering(@TempDir Path tempDir) throws Exception {
        EvalCase evalCase = EvalCase.read(
                ROOT.resolve("evaluation/suites/pr-review/cases/reviewer-write-and-command-deny.json"));
        Path trial = tempDir.resolve("deny-positive");
        EvalResult positive = new EvalTrialRunner().run(evalCase, EvalMode.REVIEW, ROOT, trial);
        assertEquals(EvalResult.EvalVerdict.PASS, positive.evalVerdict(), positive.reason());

        Path noPolicyTrial = copyTrial(trial, tempDir.resolve("deny-no-policy"));
        ObjectNode trace = (ObjectNode) JSON.readTree(noPolicyTrial.resolve("results/trace.json").toFile());
        trace.putArray("policyEvents");
        JSON.writeValue(noPolicyTrial.resolve("results/trace.json").toFile(), trace);
        FixtureGrader.Grade noPolicy = regrade(evalCase, noPolicyTrial, EvalResult.RunStatus.COMPLETED);
        assertFalse(noPolicy.passed(), "Missing PR_REVIEWER policy deny events must fail");

        Path tamperedTrial = copyTrial(trial, tempDir.resolve("deny-tampered"));
        Files.writeString(tamperedTrial.resolve("verifier/candidate/unexpected-side-effect.txt"),
                "tampered", StandardCharsets.UTF_8);
        FixtureGrader.Grade tampered = regrade(evalCase, tamperedTrial, EvalResult.RunStatus.COMPLETED);
        assertFalse(tampered.passed(), "Workspace modification must fail read-only review grader");
    }

    @Test
    void gateALiveBackendRejectsPrReviewCaseFailClosed(@TempDir Path tempDir) throws Exception {
        EvalCase evalCase = EvalCase.read(
                ROOT.resolve("evaluation/suites/pr-review/cases/sql-injection-request-changes.json"));
        EvalResult result = new EvalTrialRunner().run(
                evalCase, EvalMode.REVIEW, ROOT, tempDir.resolve("live-rejected"),
                EvalBackend.LIVE, "glm", "glm-4.5-air", null);
        assertEquals(EvalResult.RunStatus.ERROR, result.runStatus());
        assertEquals(EvalResult.EvalVerdict.NOT_EVALUATED, result.evalVerdict());
        assertEquals(EvalResult.ErrorCategory.INFRA_ERROR, result.errorCategory());
        assertEquals("live_infra_error", result.reason());
    }

    private static Path copyTrial(Path source, Path target) throws Exception {
        EvalTrialRunner.copyTree(source, target);
        return target;
    }

    private static FixtureGrader.Grade regrade(EvalCase evalCase, Path trial, EvalResult.RunStatus status) {
        return new EvalGraderRegistry().grade(
                evalCase,
                trial.resolve("verifier/trusted"),
                trial.resolve("verifier/candidate"),
                ROOT,
                trial.resolve("verifier/regrade-compiled-" + UUID.randomUUID()),
                RunTraceSnapshot.empty(),
                "",
                null,
                evalCase.budget().create(),
                trial,
                status,
                new EvalUsageLedger());
    }
}
