import pathlib
import unittest

from evaluation.runner import run_trials


class RunnerSafetyTest(unittest.TestCase):
    def test_child_environment_is_allowlisted(self):
        source = {"PATH": "D:\\java", "SystemRoot": "C:\\Windows",
                  "GLM_API_KEY": "must-not-pass", "TAOPLAN_EVAL_API_KEY": "generic",
                  "TAOPLAN_EVAL_LIVE_AUTHORIZED": "gate-a2-approved"}
        env = run_trials.child_environment(source, pathlib.Path("D:/home"),
                                           pathlib.Path("D:/temp"), pathlib.Path("D:/audit"), True)
        self.assertEqual("generic", env["TAOPLAN_EVAL_API_KEY"])
        self.assertNotIn("GLM_API_KEY", env)
        self.assertEqual("gate-a2-approved", env["TAOPLAN_EVAL_LIVE_AUTHORIZED"])

    def test_mock_environment_does_not_receive_eval_key(self):
        env = run_trials.child_environment({"TAOPLAN_EVAL_API_KEY": "secret"},
                                           pathlib.Path("D:/home"), pathlib.Path("D:/temp"),
                                           pathlib.Path("D:/audit"), False)
        self.assertNotIn("TAOPLAN_EVAL_API_KEY", env)

    def test_redacts_credentials(self):
        text = run_trials.redact("Authorization: Bearer abc.def api_key=secret")
        self.assertNotIn("abc.def", text)
        self.assertNotIn("=secret", text)

    def test_batch_succeeds_with_passes_and_not_applicable_rows(self):
        rows = [
            {"processStatus": "completed", "evalVerdict": "pass"},
            {"processStatus": "not_applicable", "evalVerdict": "not_evaluated"},
        ]
        self.assertTrue(run_trials.batch_succeeded(rows))

    def test_batch_fails_when_completed_trial_fails_grader(self):
        rows = [{"processStatus": "completed", "evalVerdict": "fail"}]
        self.assertFalse(run_trials.batch_succeeded(rows))

    def test_batch_fails_for_infra_timeout_or_not_started(self):
        for row in (
            {"processStatus": "completed", "evalVerdict": "not_evaluated",
             "errorCategory": "infra_error"},
            {"processStatus": "timeout", "evalVerdict": "not_evaluated"},
            {"processStatus": "not_started", "evalVerdict": "not_evaluated"},
        ):
            with self.subTest(row=row):
                self.assertFalse(run_trials.batch_succeeded([row]))

    def test_batch_rejects_empty_or_all_not_applicable_matrix(self):
        self.assertFalse(run_trials.batch_succeeded([]))
        self.assertFalse(run_trials.batch_succeeded([
            {"processStatus": "not_applicable", "evalVerdict": "not_evaluated"}
        ]))


if __name__ == "__main__":
    unittest.main()
