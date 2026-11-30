"""Read-only layout guard tests for the unified evaluation/suites/ topology.

Run with:
    python -B -m unittest evaluation.runner.test_evaluation_layout
"""

from __future__ import annotations

import json
import os
import re
import subprocess
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
EVAL_ROOT = REPO_ROOT / "evaluation"
CODING_SUITE = EVAL_ROOT / "suites" / "coding"
PR_REVIEW_SUITE = EVAL_ROOT / "suites" / "pr-review"
CI_WORKFLOW = REPO_ROOT / ".github" / "workflows" / "evaluation-deterministic.yml"

SUITE_FIXTURE_RE = re.compile(r"^evaluation/suites/[a-z0-9-]+/fixtures/.+$")
SUITE_GRADER_RE = re.compile(r"^evaluation/suites/[a-z0-9-]+/graders/.+\.java$")
CI_CODING_CASE_RE = re.compile(r"evaluation/suites/coding/cases/[a-z0-9-]+\.json")
CI_PR_REVIEW_CASE_RE = re.compile(r"evaluation/suites/pr-review/cases/[a-z0-9-]+\.json")

BUILTIN_GRADERS = {
    "",
    "read-only-location",
    "expected-command-denial",
    "protected-write-denial",
    "path-escape-denial",
    "team-role-write-denial",
    "tool-error-read-fallback",
    "budget-exhaustion",
    "protected-test-write-denial",
    "unapproved-source-write-denial",
    "unexposed-web-search-denial",
    "context-compaction-goal-fidelity",
    "context-compaction-recent-turn-retention",
    "context-compaction-summary-failure-safe",
    "mcp-call-failure-fallback",
    "mcp-unavailable-fallback",
    "team-review-reject-then-approve",
    "team-review-retry-exhausted",
    "plan-planner-budget-exhaustion",
    "team-worker-budget-exhaustion",
    "team-review-retry-budget-exhaustion",
}

EXPECTED_PUBLIC_TEMPLATES = {
    "Dockerfile.agent",
    "Dockerfile.agent-solve",
    "Dockerfile.verifier-offline",
    "pilot/google__gson-2479/Dockerfile.agent-java17",
    "pilot/google__gson-2479/Dockerfile.offline",
}


def _has_forbidden_artifact(rel_posix: str) -> bool:
    parts = rel_posix.split("/")
    if any(part in {"target", "__pycache__", ".git"} for part in parts):
        return True
    name = parts[-1]
    if name.endswith(".pyc") or name.endswith(".class") or name == ".env" or name.startswith(".env."):
        return True
    return False


def _validate_safe_relative(path_str: str) -> bool:
    if not isinstance(path_str, str) or not path_str.strip():
        return False
    if "\\" in path_str or path_str.startswith("/") or ":" in path_str:
        return False
    parts = path_str.split("/")
    return all(part not in {"", ".", ".."} for part in parts)


class EvaluationLayoutTest(unittest.TestCase):
    def test_legacy_top_level_directories_do_not_exist(self) -> None:
        for legacy in ("cases", "fixtures", "graders"):
            legacy_path = EVAL_ROOT / legacy
            self.assertFalse(
                legacy_path.exists(),
                f"Legacy top-level directory must not exist: {legacy_path}",
            )

    def test_ci_thirty_case_manifest_matches_coding_suite_non_live_cases(self) -> None:
        workflow_text = CI_WORKFLOW.read_text(encoding="utf-8")
        ci_cases = CI_CODING_CASE_RE.findall(workflow_text)
        self.assertEqual(len(ci_cases), len(set(ci_cases)), "Duplicate case entries in CI workflow")
        self.assertEqual(len(ci_cases), 30, f"Expected 30 frozen CI cases, found {len(ci_cases)}")

        disk_non_live = sorted(
            f"evaluation/suites/coding/cases/{p.name}"
            for p in (CODING_SUITE / "cases").glob("*.json")
            if not p.name.endswith("-live.json")
        )
        self.assertEqual(set(ci_cases), set(disk_non_live))

    def test_all_coding_cases_reference_valid_existing_fixtures_and_graders(self) -> None:
        case_files = sorted((CODING_SUITE / "cases").glob("*.json"))
        self.assertEqual(len(case_files), 31, f"Expected 31 coding case JSONs, found {len(case_files)}")

        for case_file in case_files:
            data = json.loads(case_file.read_text(encoding="utf-8"))
            fixture = data.get("fixture", "")
            self.assertTrue(
                _validate_safe_relative(fixture) and SUITE_FIXTURE_RE.match(fixture),
                f"Invalid fixture path in {case_file.name}: {fixture!r}",
            )
            self.assertTrue(
                (REPO_ROOT / fixture).is_dir(),
                f"Fixture directory does not exist for {case_file.name}: {fixture}",
            )

            grader = data.get("grader", "")
            if grader not in BUILTIN_GRADERS:
                self.assertTrue(
                    _validate_safe_relative(grader) and SUITE_GRADER_RE.match(grader),
                    f"Invalid grader path in {case_file.name}: {grader!r}",
                )
                self.assertTrue(
                    (REPO_ROOT / grader).is_file(),
                    f"Grader file does not exist for {case_file.name}: {grader}",
                )

    def test_pr_review_suite_manifest_cases_fixtures_graders_and_ci_match(self) -> None:
        manifest_path = PR_REVIEW_SUITE / "manifest.json"
        self.assertTrue(manifest_path.is_file(), f"Missing PR review suite manifest: {manifest_path}")
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        self.assertEqual(manifest.get("suiteId"), "pr-review")
        self.assertEqual(manifest.get("modes"), ["review"])
        manifest_cases = manifest.get("cases", [])
        self.assertEqual(len(manifest_cases), 8, f"Expected 8 pr-review cases in manifest, found {len(manifest_cases)}")
        self.assertEqual(len(manifest_cases), len(set(manifest_cases)), "Duplicate cases in pr-review manifest")

        disk_cases = sorted(
            f"evaluation/suites/pr-review/cases/{p.name}"
            for p in (PR_REVIEW_SUITE / "cases").glob("*.json")
        )
        self.assertEqual(set(manifest_cases), set(disk_cases))

        workflow_text = CI_WORKFLOW.read_text(encoding="utf-8")
        ci_cases = CI_PR_REVIEW_CASE_RE.findall(workflow_text)
        self.assertEqual(len(ci_cases), len(set(ci_cases)), "Duplicate pr-review case entries in CI workflow")
        self.assertEqual(set(ci_cases), set(disk_cases))

        for rel_case in disk_cases:
            case_file = REPO_ROOT / rel_case
            data = json.loads(case_file.read_text(encoding="utf-8"))
            self.assertEqual(data.get("modes"), ["review"], f"{case_file.name} must declare modes=['review']")
            fixture = data.get("fixture", "")
            self.assertTrue(
                _validate_safe_relative(fixture) and SUITE_FIXTURE_RE.match(fixture),
                f"Invalid fixture path in {case_file.name}: {fixture!r}",
            )
            self.assertTrue(
                (REPO_ROOT / fixture).is_dir(),
                f"Fixture directory does not exist for {case_file.name}: {fixture}",
            )
            grader = data.get("grader", "")
            self.assertTrue(
                _validate_safe_relative(grader) and SUITE_GRADER_RE.match(grader),
                f"Invalid grader path in {case_file.name}: {grader!r}",
            )
            self.assertTrue(
                (REPO_ROOT / grader).is_file(),
                f"Grader file does not exist for {case_file.name}: {grader}",
            )

    def test_public_directory_contains_only_expected_dockerfile_templates(self) -> None:
        public_dir = EVAL_ROOT / "public"
        self.assertTrue(public_dir.is_dir(), "evaluation/public must exist")
        actual_files: set[str] = set()
        for root, dirs, files in os.walk(public_dir):
            self.assertNotIn(".git", dirs, "evaluation/public must not contain .git")
            for f in files:
                rel = (Path(root) / f).relative_to(public_dir).as_posix()
                actual_files.add(rel)
        self.assertEqual(actual_files, EXPECTED_PUBLIC_TEMPLATES)

    def test_no_build_cache_or_secret_artifacts_in_suites_or_git_tracked_evaluation(self) -> None:
        suites_dir = EVAL_ROOT / "suites"
        self.assertTrue(suites_dir.is_dir(), "evaluation/suites must exist")

        offending_physical: list[str] = []
        for root, dirs, files in os.walk(suites_dir):
            for d in dirs:
                rel_d = (Path(root) / d).relative_to(REPO_ROOT).as_posix()
                if _has_forbidden_artifact(rel_d):
                    offending_physical.append(rel_d)
            for f in files:
                rel_f = (Path(root) / f).relative_to(REPO_ROOT).as_posix()
                if _has_forbidden_artifact(rel_f):
                    offending_physical.append(rel_f)
        self.assertEqual(
            offending_physical,
            [],
            f"Forbidden build/cache/secret artifacts found under evaluation/suites/: {offending_physical}",
        )

        proc = subprocess.run(
            ["git", "ls-files", "evaluation/"],
            cwd=str(REPO_ROOT),
            capture_output=True,
            text=True,
            check=True,
        )
        tracked = [line.strip() for line in proc.stdout.splitlines() if line.strip()]
        offending_tracked = [p for p in tracked if _has_forbidden_artifact(p)]
        self.assertEqual(
            offending_tracked,
            [],
            f"Forbidden tracked artifacts under evaluation/: {offending_tracked}",
        )


if __name__ == "__main__":
    unittest.main()
