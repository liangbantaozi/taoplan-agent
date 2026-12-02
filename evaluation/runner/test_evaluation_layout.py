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
from unittest.mock import patch
from evaluation.runner import run_trials

REPO_ROOT = Path(__file__).resolve().parents[2]
EVAL_ROOT = REPO_ROOT / "evaluation"
CODING_SUITE = EVAL_ROOT / "suites" / "coding"
PR_REVIEW_SUITE = EVAL_ROOT / "suites" / "pr-review"
CI_WORKFLOW = REPO_ROOT / ".github" / "workflows" / "evaluation-deterministic.yml"

SUITE_FIXTURE_RE = re.compile(r"^evaluation/suites/[a-z0-9-]+/fixtures/.+$")
SUITE_GRADER_RE = re.compile(r"^evaluation/suites/[a-z0-9-]+/graders/.+\.java$")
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
    "coverage-runtime",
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

    def test_ci_uses_the_frozen_coding_manifest(self) -> None:
        workflow_text = CI_WORKFLOW.read_text(encoding="utf-8")
        self.assertIn("--coding-manifest", workflow_text)
        self.assertNotIn("evaluation/suites/coding/cases/", workflow_text)
        self.assertEqual(workflow_text.count(".\\mvnw.cmd"), 3)
        manifest, cases = run_trials.load_coding_manifest(REPO_ROOT)
        self.assertEqual(len(cases), 50, f"Expected 50 coding cases for dataset {manifest['datasetVersion']}")
        self.assertEqual({path.stem for path, data in cases}, {data["taskId"] for path, data in cases})

    def test_coding_manifest_rejects_duplicates_omissions_live_and_invalid_case_identity(self) -> None:
        manifest_path = REPO_ROOT / run_trials.CODING_MANIFEST
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        original_read = Path.read_text
        first = REPO_ROOT / manifest["cases"][0]
        for mutation in ("duplicate", "missing", "live", "unknown", "taskId", "modes"):
            def read(path, *args, **kwargs):
                value = json.loads(original_read(path, *args, **kwargs))
                if path == manifest_path:
                    entries = value["cases"]
                    if mutation == "duplicate":
                        entries[0] = entries[1]
                    elif mutation == "missing":
                        entries.pop(0)
                    elif mutation == "live":
                        entries[0] = "evaluation/suites/coding/cases/read-only-locate-live.json"
                    elif mutation == "unknown":
                        entries[0] = "evaluation/suites/coding/cases/unknown.json"
                if path == first and mutation in ("taskId", "modes"):
                    value[mutation] = "different" if mutation == "taskId" else ["review"]
                return json.dumps(value)
            with self.subTest(mutation=mutation), patch.object(Path, "read_text", read):
                with self.assertRaises(ValueError):
                    run_trials.load_coding_manifest(REPO_ROOT)

    def test_all_coding_cases_reference_valid_existing_fixtures_and_graders(self) -> None:
        case_files = sorted((CODING_SUITE / "cases").glob("*.json"))
        for case_file in case_files:
            data = json.loads(case_file.read_text(encoding="utf-8"))
            if data.get("mockScenario") == "coverage-script":
                script = CODING_SUITE / "mock-scripts" / case_file.name
                self.assertTrue(script.is_file(), f"Missing mock script for {case_file.name}")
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
