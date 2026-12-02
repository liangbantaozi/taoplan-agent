#!/usr/bin/env python3
"""Thin phase-2a runner: one Java process and one fresh D-drive directory per trial."""
import argparse
import json
import os
import pathlib
import subprocess
import sys
import time
import uuid
import re
import hashlib
import math
import platform
from collections import Counter

SECRET = re.compile(r"(?i)(api[_-]?key|token|secret|password)(\s*[:=]\s*)([^\s,;]+)")
BEARER = re.compile(r"(?i)bearer\s+[a-z0-9._~+/-]+=*")
LIVE_LOGBACK_CONFIG = '<configuration><root level="OFF"/></configuration>\n'
CODING_MANIFEST = pathlib.Path("evaluation/suites/coding/manifest.json")
CODING_MODES = ["react", "plan", "team"]


def load_coding_manifest(repo):
    manifest = json.loads((repo / CODING_MANIFEST).read_text(encoding="utf-8"))
    if (manifest.get("suiteId"), manifest.get("backend"), manifest.get("modes")) != ("coding", "mock", CODING_MODES):
        raise ValueError("invalid coding manifest identity or modes")
    paths = manifest.get("cases")
    if (not isinstance(manifest.get("datasetVersion"), str) or not manifest["datasetVersion"]
            or not isinstance(paths, list) or not paths
            or any(not isinstance(name, str) or not re.fullmatch(
                r"evaluation/suites/coding/cases/[a-z0-9-]+\.json", name) or name.endswith("-live.json") for name in paths)
            or len(set(paths)) != len(paths)):
        raise ValueError("invalid or duplicate coding manifest case path")
    case_directory = repo / CODING_MANIFEST.parent / "cases"
    # Inventory only rejects omissions. Execution uses the explicit ordered manifest.
    disk = {path.relative_to(repo).as_posix() for path in case_directory.glob("*.json")
            if path.name != "read-only-locate-live.json"}
    if set(paths) != disk:
        raise ValueError("coding manifest does not match the offline case inventory")
    cases = []
    for name in paths:
        path = repo / name
        if path.resolve() != path or not path.is_file():
            raise ValueError("coding manifest case is not a regular in-repository file")
        case = json.loads(path.read_text(encoding="utf-8"))
        modes = case.get("modes", CODING_MODES)
        if (case.get("taskId") != path.stem or not isinstance(modes, list) or not modes
                or any(mode not in CODING_MODES for mode in modes) or len(set(modes)) != len(modes)):
            raise ValueError("coding manifest case identity or applicability is invalid")
        cases.append((path, case))
    return manifest, cases


def captured_streams(backend, stdout, stderr):
    if backend == "live":
        return "[live stdout capture disabled]", "[live stderr capture disabled]"
    return redact(stdout[-4000:]), redact(stderr[-4000:])


def reported_reason(backend, result, stderr):
    if backend != "live":
        return redact(result.get("reason", stderr[-1000:]))
    safe = {"live_verifier_pass", "live_verifier_fail", "live_agent_error",
            "live_infra_error", "live_budget_stop", "live_call_usage_incomplete",
            "outer timeout terminated process tree", "missing, invalid or mismatched result"}
    reason = result.get("reason")
    return reason if reason in safe else "live result reason capture disabled"


def redact(value: str) -> str:
    return SECRET.sub(r"\1\2[REDACTED]", BEARER.sub("Bearer [REDACTED]", value or ""))


def child_environment(source: dict[str, str], bootstrap_home: pathlib.Path,
                      bootstrap_temp: pathlib.Path, bootstrap_audit: pathlib.Path,
                      live: bool) -> dict[str, str]:
    allowed = ("SystemRoot", "WINDIR", "ComSpec", "PATH", "PATHEXT", "JAVA_HOME")
    child = {key: source[key] for key in allowed if source.get(key)}
    child.update({"TEMP": str(bootstrap_temp), "TMP": str(bootstrap_temp),
                  "USERPROFILE": str(bootstrap_home), "HOME": str(bootstrap_home),
                  "PAICLI_AUDIT_DIR": str(bootstrap_audit), "PYTHONDONTWRITEBYTECODE": "1"})
    if live and source.get("TAOPLAN_EVAL_API_KEY"):
        child["TAOPLAN_EVAL_API_KEY"] = source["TAOPLAN_EVAL_API_KEY"]
    if live and source.get("TAOPLAN_EVAL_LIVE_AUTHORIZED") == "gate-a2-approved":
        child["TAOPLAN_EVAL_LIVE_AUTHORIZED"] = "gate-a2-approved"
    return child


def java_command(args, repo, case_path, trial_dir, mode,
                 bootstrap_home, bootstrap_temp, bootstrap_audit) -> list[str]:
    command = ["java", "-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8",
               "-Dsun.stderr.encoding=UTF-8", f"-Duser.home={bootstrap_home}",
               f"-Djava.io.tmpdir={bootstrap_temp}", f"-Dpaicli.audit.dir={bootstrap_audit}"]
    if args.backend == "live":
        # No appenders: even provider exceptions must not be persisted or trigger log cleanup.
        config = bootstrap_home.parent / "logback-no-appender.xml"
        config.write_text(LIVE_LOGBACK_CONFIG, encoding="utf-8")
        command.append(f"-Dlogback.configurationFile={config}")
    command += ["-cp", args.classpath, "com.paicli.eval.EvalMain",
                "--case", str(case_path), "--repo", str(repo),
                "--trial-dir", str(trial_dir), "--mode", mode,
                "--backend", args.backend]
    if args.backend == "live":
        command.extend(["--provider", args.provider, "--model", args.model])
        if args.base_url:
            command.extend(["--base-url", args.base_url])
    return command


def terminate_tree(process: subprocess.Popen) -> None:
    if process.poll() is not None:
        return
    if os.name == "nt":
        subprocess.run(["taskkill", "/PID", str(process.pid), "/T", "/F"],
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=False)
    else:
        process.kill()
    try:
        process.wait(timeout=10)
    except subprocess.TimeoutExpired:
        process.kill()


def number(value):
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value) and value >= 0


def metric(values):
    """Linear interpolated percentiles; incomplete totals stay unknown."""
    known = sorted(v for v in values if number(v))
    def percentile(q):
        if not known:
            return None
        position = (len(known) - 1) * q
        low = int(position)
        return known[low] + (known[min(low + 1, len(known) - 1)] - known[low]) * (position - low)
    return {"samples": len(known), "missing": len(values) - len(known),
            "total": sum(known) if known and len(known) == len(values) else None,
            "p50": percentile(.5), "p95": percentile(.95)}


def failure_class(row):
    if row.get("processStatus") in ("not_applicable", "not_started", "timeout", "error"):
        return row["processStatus"]
    if row.get("evalVerdict") == "pass":
        return "none"  # expected ERROR/PASS remains a successful evaluation
    return row.get("errorCategory") or ("grader_fail" if row.get("evalVerdict") == "fail" else "unclassified")


def fingerprint(path):
    path = pathlib.Path(path)
    if not path.exists() or path.is_symlink():
        raise ValueError("identity input missing or symbolic link")
    files = [path] if path.is_file() else sorted(path.rglob("*"))
    digest = hashlib.sha256()
    for file in files:
        if file.is_symlink():
            raise ValueError("identity input contains symbolic link")
        if file.is_file():
            name = file.name if path.is_file() else file.relative_to(path).as_posix()
            digest.update(name.encode("utf-8") + b"\0")
            digest.update(hashlib.sha256(file.read_bytes()).digest())
    return digest.hexdigest()


def java_version_identity(output):
    return "\n".join(line for line in output.splitlines()
                     if not line.startswith(("Picked up JAVA_TOOL_OPTIONS:", "Picked up _JAVA_OPTIONS:", "NOTE: Picked up JDK_JAVA_OPTIONS:")))


def build_identity(args, repo, cases):
    def capture(command):
        result = subprocess.run(command, cwd=repo, capture_output=True, text=True, encoding="utf-8", errors="replace", check=False)
        if result.returncode:
            raise ValueError("cannot establish execution identity")
        return (result.stdout + result.stderr).strip()
    identities = []
    for path, data in cases:
        fixture = (repo / data["fixture"]).resolve()
        fixture.relative_to(repo)
        grader = data["grader"]
        grader_path = (repo / grader).resolve() if grader.startswith("evaluation/") else repo / "src/main/java/com/paicli/eval/EvalGraderRegistry.java"
        grader_path.relative_to(repo)
        case_identity = {"taskId": data["taskId"], "datasetVersion": data["datasetVersion"],
                           "caseSha256": fingerprint(path), "fixtureSha256": fingerprint(fixture),
                           "grader": grader, "graderSha256": fingerprint(grader_path),
                           "graderHarnessSha256": fingerprint(repo / "src/main/java/com/paicli/eval/FixtureGrader.java"),
                           "budget": data.get("budget", {"maxLlmCalls": 16, "maxTotalTokens": 50000, "maxToolCalls": 20, "maxElapsedMillis": 120000}),
                           "modes": data.get("modes", CODING_MODES)}
        if args.backend == "mock" and data.get("mockScenario") == "coverage-script":
            script = (repo / CODING_MANIFEST.parent / "mock-scripts" / (data["taskId"] + ".json")).resolve()
            script.relative_to(repo)
            case_identity["mockScriptSha256"] = fingerprint(script)
        if grader == "coverage-runtime":
            case_identity["graderImplementationSha256"] = fingerprint(
                repo / "src/main/java/com/paicli/eval/CoverageRuntimeGrader.java")
        identities.append(case_identity)
    return {"backend": args.backend, "provider": args.provider if args.backend == "live" else "mock",
            "model": args.model if args.backend == "live" else "deterministic-eval-mock-v2",
            "endpointSha256": hashlib.sha256((args.base_url or "provider-default").encode()).hexdigest(),
            "graderRegistrySha256": fingerprint(repo / "src/main/java/com/paicli/eval/EvalGraderRegistry.java"),
            "runnerSha256": fingerprint(pathlib.Path(__file__)),
            "cases": identities, "modes": args.modes, "repetitions": args.repetitions,
            "budgets": {"timeoutSeconds": args.timeout_seconds, "maxTotalLlmCalls": args.max_total_llm_calls,
                        "maxTotalTokens": args.max_total_tokens, "maxTotalElapsedSeconds": args.max_total_elapsed_seconds},
            "environment": {"os": platform.platform(), "machine": platform.machine(), "cpuCount": os.cpu_count(),
                            "hostSha256": hashlib.sha256(platform.node().encode()).hexdigest(),
                            "python": platform.python_version(), "java": redact(java_version_identity(capture(["java", "-version"]))),
                            "childEnvironmentPolicy": "allowlist-v1", "timing": "monotonic-process-wall-v1"},
            "liveEvidencePolicy": ({"version": "no-payload-v1",
                                    "logbackConfigurationSha256": hashlib.sha256(LIVE_LOGBACK_CONFIG.encode()).hexdigest()}
                                   if args.backend == "live" else None),
            "code": {"revision": capture(["git", "rev-parse", "HEAD"]),
                     "sourceSha256": fingerprint(repo / "src/main"),
                     "classpathSha256": [fingerprint((repo / item).resolve()) for item in args.classpath.split(os.pathsep)]}}


def read_result(path, task_id, mode, trial_id, expected_backend=None):
    try:
        result = json.loads(path.read_text(encoding="utf-8"))
        if not isinstance(result, dict) or any(result.get(k) != v for k, v in
                (("taskId", task_id), ("mode", mode), ("trialId", trial_id))):
            raise ValueError("mismatched identity")
        if expected_backend is not None:
            backends = [item.get("summary") for item in result.get("evidence", [])
                        if isinstance(item, dict) and item.get("type") == "backend"]
            if backends != [expected_backend]:
                raise ValueError("mismatched backend evidence")
        if result.get("evalVerdict") not in ("pass", "fail", "not_evaluated"):
            raise ValueError("invalid verdict")
        if result.get("runStatus") not in ("not_started", "completed", "error", "timeout", "budget_exceeded", "cancelled"):
            raise ValueError("invalid run status")
        if result.get("errorCategory") in ("infra_error", "operator_cancelled") and result["evalVerdict"] != "not_evaluated":
            raise ValueError("invalid error verdict")
        if result["runStatus"] == "not_started" and result["evalVerdict"] != "not_evaluated":
            raise ValueError("invalid not-started verdict")
        return result
    except (OSError, TypeError, ValueError):
        return {"evalVerdict": "not_evaluated", "errorCategory": "infra_error", "reason": "missing, invalid or mismatched result"}


def summarize_rows(results: list[dict]) -> dict:
    def summarize(rows: list[dict]) -> dict:
        applicable = [item for item in rows if item["processStatus"] != "not_applicable"]
        started = [item for item in applicable if item["processStatus"] != "not_started"]
        valid = [item for item in applicable if item.get("evalVerdict") in ("pass", "fail")]
        infra = [item for item in applicable if item.get("errorCategory") == "infra_error"]
        cancelled_or_unclassified = [item for item in started
                                     if item.get("evalVerdict") == "not_evaluated"
                                     and item.get("errorCategory") != "infra_error"]
        excluded = len(applicable) - len(valid)
        return {"applicable": len(applicable), "started": len(started), "valid": len(valid),
                "passed": sum(item.get("evalVerdict") == "pass" for item in valid),
                "failed": sum(item.get("evalVerdict") == "fail" for item in valid),
                "infraError": len(infra),
                "cancelledOrUnclassified": len(cancelled_or_unclassified),
                "notStarted": sum(item["processStatus"] == "not_started" for item in applicable),
                "notApplicable": sum(item["processStatus"] == "not_applicable" for item in rows),
                "excluded": excluded,
                "exclusionRate": None if not applicable else excluded / len(applicable),
                "successRate": None if not valid else sum(item.get("evalVerdict") == "pass" for item in valid) / len(valid),
                "failureClasses": dict(Counter(failure_class(item) for item in rows)),
                "elapsedMillis": metric([item.get("elapsedMillis") for item in started]),
                "tokenStats": metric([item.get("tokens") for item in started]),
                "llmCalls": metric([item.get("llmCalls") for item in started])["total"],
                "tokens": metric([item.get("tokens") for item in started])["total"],
                "cost": None, "costStatus": "unknown"}
    modes_to_include = ["react", "plan", "team"]
    if any(item.get("mode") == "review" for item in results):
        modes_to_include.append("review")
    return {"overall": summarize(results),
            "byMode": {mode: summarize([item for item in results if item["mode"] == mode])
                       for mode in modes_to_include}}


def batch_succeeded(results: list[dict]) -> bool:
    """Return true only when every applicable trial completed and passed its grader."""
    applicable = [item for item in results if item.get("processStatus") != "not_applicable"]
    return bool(applicable) and all(
        item.get("processStatus") == "completed" and item.get("evalVerdict") == "pass"
        for item in applicable
    )


def write_markdown(path: pathlib.Path, results: list[dict], summary: dict, backend: str) -> None:
    description = ("Mock-only deterministic comparison; this is not a live-model capability report."
                   if backend == "mock" else
                   "Read-only live calibration; local budgets are stop thresholds, not a hard billing cap.")
    lines = [f"# TaoPlan Evaluation ({backend})", "", description, "",
             "| Mode | Applicable | Started | Valid | Pass | Fail | Infra | Cancel/unclassified | Not started | N/A | Excluded | Exclusion | LLM calls | Tokens |",
             "| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |"]
    for mode in summary["byMode"]:
        row = summary["byMode"][mode]
        exclusion = "n/a" if row["exclusionRate"] is None else f"{row['exclusionRate']:.1%}"
        lines.append(f"| {mode} | {row['applicable']} | {row['started']} | {row['valid']} | "
                     f"{row['passed']} | {row['failed']} | {row['infraError']} | "
                     f"{row['cancelledOrUnclassified']} | {row['notStarted']} | "
                     f"{row['notApplicable']} | {row['excluded']} | {exclusion} | "
                     f"{row['llmCalls']} | {row['tokens']} |")
    lines.extend(["", "Percentiles use linear interpolation over started trials; missing metrics remain unknown.",
                  "Cost: unknown. Mock tokens do not establish real fees.", "",
                  "| Mode | Success (pass / pass+fail) | P50 ms | P95 ms | Missing time | Token P50 | Token P95 | Missing tokens |",
                  "| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |"])
    for mode, row in summary["byMode"].items():
        elapsed, tokens = row["elapsedMillis"], row["tokenStats"]
        lines.append(f"| {mode} | {row['successRate']} | {elapsed['p50']} | {elapsed['p95']} | {elapsed['missing']} | {tokens['p50']} | {tokens['p95']} | {tokens['missing']} |")
    lines.extend(["", "## Trials", "",
                  "| Trial | Task | Mode | Repeat | Process | Verdict | Run status | Reason |",
                  "| --- | --- | --- | ---: | --- | --- | --- | --- |"])
    for item in results:
        reason = str(item.get("reason", "")).replace("|", "\\|").replace("\n", " ")
        lines.append("| {trialId} | {taskId} | {mode} | {repeat} | {processStatus} | {evalVerdict} | {runStatus} | {reason} |".format(
            trialId=item.get("trialId") or "n/a", taskId=item["taskId"],
            mode=item["mode"], repeat=item["repeat"],
            processStatus=item["processStatus"], evalVerdict=item.get("evalVerdict", "n/a"),
            runStatus=item.get("runStatus", "n/a"), reason=reason))
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--repo", required=True, type=pathlib.Path)
    parser.add_argument("--output-root", required=True, type=pathlib.Path)
    parser.add_argument("--classpath", required=True)
    parser.add_argument("--timeout-seconds", type=int, default=60)
    parser.add_argument("--modes", nargs="+", choices=("react", "plan", "team", "review"),
                        default=["react"])
    parser.add_argument("--repetitions", type=int, default=1)
    parser.add_argument("--backend", choices=("mock", "live"), default="mock")
    parser.add_argument("--provider")
    parser.add_argument("--model")
    parser.add_argument("--base-url")
    parser.add_argument("--confirm-live-readonly", action="store_true")
    parser.add_argument("--max-total-llm-calls", type=int, default=1000000)
    parser.add_argument("--max-total-tokens", type=int, default=1000000000)
    parser.add_argument("--max-total-elapsed-seconds", type=int, default=3600)
    parser.add_argument("--coding-manifest", action="store_true")
    parser.add_argument("cases", nargs="*")
    args = parser.parse_args()
    repo = args.repo.resolve()
    output = args.output_root.resolve()
    if output.drive.upper() != "D:":
        parser.error("output-root must be on D: for this project's Windows evaluation runner")
    if args.repetitions <= 0:
        parser.error("repetitions must be positive")
    if len(set(args.modes)) != len(args.modes) or min(args.timeout_seconds, args.max_total_llm_calls, args.max_total_tokens, args.max_total_elapsed_seconds) <= 0:
        parser.error("modes must be unique and budgets positive")
    if args.coding_manifest:
        if args.cases or args.backend != "mock" or args.modes != CODING_MODES or args.repetitions != 1:
            parser.error("--coding-manifest requires mock, react plan team, one repeat and no explicit case paths")
        try:
            manifest, cases = load_coding_manifest(repo)
        except (OSError, TypeError, ValueError, AttributeError) as error:
            parser.error("cannot validate coding manifest: " + str(error))
    elif not args.cases:
        parser.error("supply case paths or --coding-manifest")
    if args.backend == "live":
        if not args.confirm_live_readonly:
            parser.error("live backend requires --confirm-live-readonly")
        if not args.provider or not args.model:
            parser.error("live backend requires --provider and --model")
        if not os.environ.get("TAOPLAN_EVAL_API_KEY"):
            parser.error("live backend requires TAOPLAN_EVAL_API_KEY")
        if os.environ.get("TAOPLAN_EVAL_LIVE_AUTHORIZED") != "gate-a2-approved":
            parser.error("live execution remains blocked until Gate A2 approval")
    if not args.coding_manifest:
        cases = [((repo / name).resolve(), json.loads((repo / name).read_text(encoding="utf-8"))) for name in args.cases]
    if len({data["taskId"] for _, data in cases}) != len(cases):
        parser.error("duplicate task identity")
    identity = build_identity(args, repo, cases)
    if args.coding_manifest:
        identity["codingManifest"] = {"datasetVersion": manifest["datasetVersion"],
                                      "sha256": fingerprint(repo / CODING_MANIFEST)}
    started_at = time.monotonic()
    total_calls = 0
    total_tokens = 0
    output.mkdir(parents=True, exist_ok=True)
    results = []
    for case_path, case_data in cases:
        applicable = case_data.get("modes", ["react", "plan", "team"])
        for mode in args.modes:
            if mode not in applicable:
                for repeat in range(1, args.repetitions + 1):
                    results.append({"trialId": "", "taskId": case_data["taskId"], "mode": mode,
                                    "repeat": repeat, "processStatus": "not_applicable", "exitCode": None,
                                    "trialDir": "", "evalVerdict": "not_evaluated",
                                    "runStatus": "not_started", "errorCategory": None,
                                    "reason": "case does not apply to mode", "stdout": "", "stderr": ""})
                continue
            for repeat in range(1, args.repetitions + 1):
                if (total_calls >= args.max_total_llm_calls
                        or total_tokens >= args.max_total_tokens
                        or time.monotonic() - started_at >= args.max_total_elapsed_seconds):
                    results.append({"trialId": "", "taskId": case_data["taskId"], "mode": mode,
                                    "repeat": repeat, "processStatus": "not_started", "exitCode": None,
                                    "trialDir": "", "evalVerdict": "not_evaluated",
                                    "runStatus": "budget_exceeded", "errorCategory": None,
                                    "reason": "outer aggregate stop threshold reached",
                                    "llmCalls": 0, "tokens": 0, "stdout": "", "stderr": ""})
                    continue
                trial_id = f"{case_data['taskId']}-{mode}-r{repeat}-{int(time.time())}-{uuid.uuid4().hex[:8]}"
                trial_dir = output / trial_id
                bootstrap = output / ".bootstrap" / trial_id
                bootstrap_home = bootstrap / "home"
                bootstrap_temp = bootstrap / "temp"
                bootstrap_audit = bootstrap / "audit"
                bootstrap_home.mkdir(parents=True)
                bootstrap_temp.mkdir(parents=True)
                bootstrap_audit.mkdir(parents=True)
                command = java_command(args, repo, case_path, trial_dir, mode,
                                       bootstrap_home, bootstrap_temp, bootstrap_audit)
                child_env = child_environment(os.environ, bootstrap_home, bootstrap_temp,
                                              bootstrap_audit, args.backend == "live")
                trial_started = time.monotonic()
                try:
                    process = subprocess.Popen(command, cwd=repo, stdout=subprocess.PIPE,
                                               stderr=subprocess.PIPE, text=True, encoding="utf-8",
                                               errors="replace", env=child_env)
                except OSError as error:
                    results.append({"trialId": trial_id, "taskId": case_data["taskId"],
                                    "mode": mode, "repeat": repeat, "processStatus": "not_started",
                                    "exitCode": None, "trialDir": str(trial_dir),
                                    "evalVerdict": "not_evaluated", "runStatus": "not_started",
                                    "errorCategory": None, "reason": "live process launch failed" if args.backend == "live" else redact(str(error)),
                                    "llmCalls": 0, "tokens": 0, "stdout": "",
                                    "stderr": "[live stderr capture disabled]" if args.backend == "live" else redact(str(error))})
                    continue
                try:
                    stdout, stderr = process.communicate(timeout=args.timeout_seconds)
                    status = "completed" if process.returncode == 0 else "error"
                except subprocess.TimeoutExpired:
                    terminate_tree(process)
                    stdout, stderr, status = "", "outer timeout terminated process tree", "timeout"
                result_path = trial_dir / "results" / "result.json"
                trial_result = read_result(result_path, case_data["taskId"], mode, trial_id,
                                           expected_backend="mock" if args.coding_manifest else None)
                if status == "timeout":
                    trial_result.update({"evalVerdict": "not_evaluated", "runStatus": "timeout",
                                         "errorCategory": None,
                                         "reason": "outer timeout terminated process tree"})
                llm_calls = trial_result.get("llmCalls")
                valid_usage = isinstance(llm_calls, list) and all(isinstance(call, dict) and all(number(call.get(key)) for key in ("inputTokens", "outputTokens")) for call in llm_calls)
                trial_calls = len(llm_calls) if valid_usage else None
                trial_tokens = sum(call["inputTokens"] + call["outputTokens"] for call in llm_calls) if valid_usage else None
                # Unknown usage stops subsequent calls rather than silently granting budget.
                total_calls += trial_calls if trial_calls is not None else args.max_total_llm_calls
                total_tokens += trial_tokens if trial_tokens is not None else args.max_total_tokens
                safe_stdout, safe_stderr = captured_streams(args.backend, stdout, stderr)
                results.append({"trialId": trial_id, "taskId": case_data["taskId"],
                                "mode": mode, "repeat": repeat, "processStatus": status,
                                "exitCode": process.returncode, "trialDir": str(trial_dir),
                                "evalVerdict": trial_result.get("evalVerdict", "not_evaluated"),
                                "runStatus": trial_result.get("runStatus", status),
                                "errorCategory": trial_result.get("errorCategory"),
                                "reason": reported_reason(args.backend, trial_result, stderr),
                                "llmCalls": trial_calls, "tokens": trial_tokens,
                                "elapsedMillis": (time.monotonic() - trial_started) * 1000,
                                "stdout": safe_stdout, "stderr": safe_stderr})
    timestamp = int(time.time())
    summary = output / f"process-summary-{timestamp}.json"
    counts = summarize_rows(results)
    for row in results:
        row.setdefault("elapsedMillis", None)
        row.setdefault("tokens", None)
        row.setdefault("llmCalls", None)
        row["failureClass"] = failure_class(row)
        row["cost"] = None
    payload = {"schemaVersion": "3.0", "identity": identity, "generatedAt": timestamp,
               "backend": args.backend, "provider": args.provider if args.backend == "live" else "mock",
               "model": args.model if args.backend == "live" else "deterministic-eval-mock-v2",
               "billingLimit": "provider hard cap required; local limits are stop thresholds",
               "summary": counts, "trials": results}
    summary.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    write_markdown(output / f"comparison-{timestamp}.md", results, counts, args.backend)
    print(summary)
    return 0 if batch_succeeded(results) else 1


if __name__ == "__main__":
    sys.exit(main())
