import copy
import unittest
import io
import json
from contextlib import redirect_stdout
from unittest.mock import patch
from evaluation.runner import compare_results as compare
from evaluation.runner import run_trials as runner


def report():
    return {"schemaVersion": "3.0", "identity": {
        "backend": "mock", "provider": "mock", "model": "mock-v2", "endpointSha256": "hash", "graderRegistrySha256": "registry", "runnerSha256": "runner",
        "cases": [{"taskId": "a", "datasetVersion": "1", "caseSha256": "a", "fixtureSha256": "b",
                   "grader": "g", "graderSha256": "c", "graderHarnessSha256": "d", "budget": {"calls": 1}, "modes": ["react"]}],
        "modes": ["react"], "repetitions": 1,
        "budgets": dict.fromkeys(("timeoutSeconds", "maxTotalLlmCalls", "maxTotalTokens", "maxTotalElapsedSeconds"), 1),
        "environment": dict.fromkeys(("os", "machine", "cpuCount", "python", "java", "hostSha256", "childEnvironmentPolicy", "timing"), "same"),
        "code": dict.fromkeys(("revision", "sourceSha256", "runnerSha256", "classpathSha256"), "old")},
        "trials": [{"trialId": "t1", "taskId": "a", "mode": "react", "repeat": 1, "processStatus": "completed",
                    "evalVerdict": "pass", "runStatus": "error", "errorCategory": "agent_error", "elapsedMillis": 10, "tokens": 100, "llmCalls": 1}]}


class ComparisonTest(unittest.TestCase):
    def test_cli_exit_codes_json_and_markdown(self):
        for expected, change in ((0, lambda r: None), (1, lambda r: r["trials"][0].update(evalVerdict="fail")),
                                 (2, lambda r: r.pop("identity")), (3, lambda r: r["trials"][0].update(tokens=200))):
            candidate = report()
            change(candidate)
            for fmt in ("json", "markdown"):
                with patch("pathlib.Path.read_text", side_effect=[json.dumps(report()), json.dumps(candidate)]), redirect_stdout(io.StringIO()) as output:
                    self.assertEqual(expected, compare.main(["baseline.json", "candidate.json", "--format", fmt]))
                    self.assertTrue(output.getvalue())

    def test_code_changes_are_comparable_and_expected_error_pass_is_success(self):
        a, b = report(), report()
        b["identity"]["code"]["revision"] = "new"
        self.assertEqual("ok", compare.compare(a, b)["status"])
        self.assertEqual("none", runner.failure_class(b["trials"][0]))

    def test_identity_mismatch(self):
        for key in ("backend", "provider", "model", "endpointSha256", "graderRegistrySha256", "runnerSha256", "environment", "budgets", "cases", "modes", "repetitions"):
            a, b = report(), report()
            b["identity"][key] = "different"
            self.assertEqual("incompatible", compare.compare(a, b)["status"], key)

    def test_mock_cannot_be_labeled_live(self):
        mismatch = report()
        mismatch["backend"] = "live"
        self.assertEqual("incompatible", compare.compare(mismatch, mismatch)["status"])
        spoof = report()
        spoof["identity"]["backend"] = "live"
        self.assertEqual("incompatible", compare.compare(spoof, spoof)["status"])
        live = report()
        live["identity"].update(backend="live", provider="glm", model="glm-4.5-air",
                                liveEvidencePolicy={"version": "no-payload-v1", "logbackConfigurationSha256": "a" * 64})
        self.assertEqual("ok", compare.compare(live, live)["status"])

    def test_mock_script_grader_and_manifest_hashes_are_control_variables(self):
        baseline = report()
        baseline["identity"]["cases"][0].update(taskId="coverage-controls", grader="coverage-runtime", mockScriptSha256="a" * 64,
                                                 graderImplementationSha256="b" * 64)
        baseline["trials"][0]["taskId"] = "coverage-controls"
        baseline["identity"]["codingManifest"] = {"datasetVersion": "4.0", "sha256": "c" * 64}
        self.assertEqual("ok", compare.compare(baseline, baseline)["status"])
        for field in ("mockScriptSha256", "graderImplementationSha256"):
            candidate = copy.deepcopy(baseline)
            candidate["identity"]["cases"][0][field] = "d" * 64
            self.assertEqual("incompatible", compare.compare(baseline, candidate)["status"], field)
        candidate = copy.deepcopy(baseline)
        candidate["identity"].pop("codingManifest")
        self.assertEqual("incompatible", compare.compare(candidate, baseline)["status"])
        self.assertEqual("incompatible", compare.compare(baseline, candidate)["status"])
        missing_script = copy.deepcopy(baseline)
        del missing_script["identity"]["cases"][0]["mockScriptSha256"]
        result = compare.compare(missing_script, missing_script)
        self.assertEqual("incompatible", result["status"])
        self.assertIn("baseline: missing coverage mock script identity", result["reasons"])

    def test_old_missing_duplicate_and_missing_metrics(self):
        variants = [{"schemaVersion": "2.1"}]
        for mutation in (lambda r: r["trials"].clear(), lambda r: r["trials"].append(copy.deepcopy(r["trials"][0])),
                         lambda r: r["trials"][0].pop("tokens"), lambda r: r["trials"][0].update(elapsedMillis=float("nan"))):
            r = report()
            mutation(r)
            variants.append(r)
        for r in variants:
            self.assertEqual("incompatible", compare.compare(report(), r)["status"])

    def test_thresholds_and_failure_priority(self):
        a, b = report(), report()
        b["trials"][0]["elapsedMillis"] = 11
        self.assertEqual("ok", compare.compare(a, b)["status"])
        b["trials"][0]["elapsedMillis"] = 12
        self.assertEqual("regression", compare.compare(a, b)["status"])
        b["trials"][0]["evalVerdict"] = "fail"
        self.assertEqual("failed", compare.compare(a, b)["status"])
        for threshold in (-1, float("nan"), float("inf")):
            with self.assertRaises(ValueError):
                compare.compare(a, b, latency_increase=threshold)

    def test_comparison_does_not_echo_secrets(self):
        a = report()
        a["trials"][0]["reason"] = "Bearer secret-value"
        result = compare.compare(a, a)
        self.assertNotIn("secret-value", str(result))

    def test_percentiles_and_missing_total(self):
        metric = runner.metric([0, 10, 20, 30])
        self.assertEqual(15, metric["p50"])
        self.assertAlmostEqual(28.5, metric["p95"])
        self.assertIsNone(runner.metric([10, None])["total"])
        self.assertEqual(1, runner.metric([10, None])["missing"])

    def test_denominator_exclusions(self):
        rows = []
        for status, verdict, category in (("completed", "pass", None), ("completed", "fail", "agent_error"),
                ("completed", "not_evaluated", "infra_error"), ("completed", "not_evaluated", "operator_cancelled"),
                ("not_started", "not_evaluated", None), ("not_applicable", "not_evaluated", None)):
            rows.append(dict(mode="react", processStatus=status, evalVerdict=verdict, errorCategory=category))
        summary = runner.summarize_rows(rows)["overall"]
        self.assertEqual(.5, summary["successRate"])
        self.assertEqual(2, summary["valid"])
        for key in ("infraError", "cancelledOrUnclassified", "notStarted", "notApplicable"):
            self.assertEqual(1, summary[key])
        self.assertIsNone(summary["tokens"])

    def test_review_mode_report_validation_and_comparison(self):
        a = report()
        a["identity"]["modes"] = ["review"]
        a["identity"]["cases"][0]["modes"] = ["review"]
        a["trials"][0]["mode"] = "review"
        a["trials"][0]["runStatus"] = "completed"
        a["trials"][0]["errorCategory"] = None
        b = copy.deepcopy(a)
        b["identity"]["code"]["revision"] = "new"
        res = compare.compare(a, b)
        self.assertEqual("ok", res["status"])
        self.assertIn("review", res["byMode"])
        self.assertEqual(1.0, res["byMode"]["review"]["candidate"]["successRate"])


if __name__ == "__main__":
    unittest.main()
