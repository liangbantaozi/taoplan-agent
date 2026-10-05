import pathlib
import unittest
import json
from unittest.mock import Mock

from evaluation.runner import run_trials


class RunnerSafetyTest(unittest.TestCase):
    def test_result_identity_includes_repeat_trial(self):
        path = Mock()
        result = dict(taskId="a", mode="react", trialId="repeat-1", evalVerdict="pass", runStatus="error")
        path.read_text.return_value = json.dumps(result)
        self.assertEqual("pass", run_trials.read_result(path, "a", "react", "repeat-1")["evalVerdict"])
        self.assertEqual("infra_error", run_trials.read_result(path, "a", "react", "repeat-2")["errorCategory"])
        path.read_text.return_value = "invalid json"
        self.assertEqual("infra_error", run_trials.read_result(path, "a", "react", "repeat-1")["errorCategory"])

    def test_java_identity_ignores_ephemeral_launcher_options(self):
        first = 'Picked up JAVA_TOOL_OPTIONS: -Djava.io.tmpdir=D:/first\nopenjdk version "17"'
        second = 'Picked up JAVA_TOOL_OPTIONS: -Djava.io.tmpdir=D:/second\nopenjdk version "17"'
        self.assertEqual(run_trials.java_version_identity(first), run_trials.java_version_identity(second))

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

    def test_live_command_suppresses_agent_info_logs_and_mock_does_not(self):
        def command(backend):
            args = Mock(backend=backend, classpath="app.jar", provider="glm", model="m", base_url=None)
            return run_trials.java_command(args, pathlib.Path("D:/repo"), pathlib.Path("D:/case.json"),
                                           pathlib.Path("D:/trial"), "react", pathlib.Path("D:/home"),
                                           pathlib.Path("D:/temp"), pathlib.Path("D:/audit"))
        live = command("live")
        self.assertIn("-Dpaicli.log.level=ERROR", live)
        self.assertLess(live.index("-Dpaicli.log.level=ERROR"), live.index("-cp"))
        self.assertEqual(["--provider", "glm", "--model", "m"], live[-4:])
        self.assertNotIn("-Dpaicli.log.level=ERROR", command("mock"))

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
