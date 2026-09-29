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


if __name__ == "__main__":
    unittest.main()
