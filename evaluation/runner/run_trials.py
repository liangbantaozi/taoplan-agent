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

SECRET = re.compile(r"(?i)(api[_-]?key|token|secret|password)(\s*[:=]\s*)([^\s,;]+)")
BEARER = re.compile(r"(?i)bearer\s+[a-z0-9._~+/-]+=*")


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
                "llmCalls": sum(item.get("llmCalls", 0) for item in started),
                "tokens": sum(item.get("tokens", 0) for item in started)}
    return {"overall": summarize(results),
            "byMode": {mode: summarize([item for item in results if item["mode"] == mode])
                       for mode in ("react", "plan", "team")}}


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
    for mode in ("react", "plan", "team"):
        row = summary["byMode"][mode]
        exclusion = "n/a" if row["exclusionRate"] is None else f"{row['exclusionRate']:.1%}"
        lines.append(f"| {mode} | {row['applicable']} | {row['started']} | {row['valid']} | "
                     f"{row['passed']} | {row['failed']} | {row['infraError']} | "
                     f"{row['cancelledOrUnclassified']} | {row['notStarted']} | "
                     f"{row['notApplicable']} | {row['excluded']} | {exclusion} | "
                     f"{row['llmCalls']} | {row['tokens']} |")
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
    parser.add_argument("--modes", nargs="+", choices=("react", "plan", "team"),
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
    parser.add_argument("cases", nargs="+")
    args = parser.parse_args()
    repo = args.repo.resolve()
    output = args.output_root.resolve()
    if output.drive.upper() != "D:":
        parser.error("output-root must be on D: for this project's Windows evaluation runner")
    if args.repetitions <= 0:
        parser.error("repetitions must be positive")
    if args.backend == "live":
        if not args.confirm_live_readonly:
            parser.error("live backend requires --confirm-live-readonly")
        if not args.provider or not args.model:
            parser.error("live backend requires --provider and --model")
        if not os.environ.get("TAOPLAN_EVAL_API_KEY"):
            parser.error("live backend requires TAOPLAN_EVAL_API_KEY")
        if os.environ.get("TAOPLAN_EVAL_LIVE_AUTHORIZED") != "gate-a2-approved":
            parser.error("live execution remains blocked until Gate A2 approval")
    started_at = time.monotonic()
    total_calls = 0
    total_tokens = 0
    output.mkdir(parents=True, exist_ok=True)
    results = []
    for case_name in args.cases:
        case_path = (repo / case_name).resolve()
        case_data = json.loads(case_path.read_text(encoding="utf-8"))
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
                command = ["java", "-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8",
                           "-Dsun.stderr.encoding=UTF-8", f"-Duser.home={bootstrap_home}",
                           f"-Djava.io.tmpdir={bootstrap_temp}", f"-Dpaicli.audit.dir={bootstrap_audit}",
                           "-cp", args.classpath, "com.paicli.eval.EvalMain",
                           "--case", str(case_path), "--repo", str(repo),
                           "--trial-dir", str(trial_dir), "--mode", mode,
                           "--backend", args.backend]
                if args.backend == "live":
                    command.extend(["--provider", args.provider, "--model", args.model])
                    if args.base_url:
                        command.extend(["--base-url", args.base_url])
                child_env = child_environment(os.environ, bootstrap_home, bootstrap_temp,
                                              bootstrap_audit, args.backend == "live")
                try:
                    process = subprocess.Popen(command, cwd=repo, stdout=subprocess.PIPE,
                                               stderr=subprocess.PIPE, text=True, encoding="utf-8",
                                               errors="replace", env=child_env)
                except OSError as error:
                    results.append({"trialId": trial_id, "taskId": case_data["taskId"],
                                    "mode": mode, "repeat": repeat, "processStatus": "not_started",
                                    "exitCode": None, "trialDir": str(trial_dir),
                                    "evalVerdict": "not_evaluated", "runStatus": "not_started",
                                    "errorCategory": None, "reason": redact(str(error)),
                                    "llmCalls": 0, "tokens": 0, "stdout": "",
                                    "stderr": redact(str(error))})
                    continue
                try:
                    stdout, stderr = process.communicate(timeout=args.timeout_seconds)
                    status = "completed" if process.returncode == 0 else "error"
                except subprocess.TimeoutExpired:
                    terminate_tree(process)
                    stdout, stderr, status = "", "outer timeout terminated process tree", "timeout"
                result_path = trial_dir / "results" / "result.json"
                trial_result = {}
                if result_path.is_file():
                    trial_result = json.loads(result_path.read_text(encoding="utf-8"))
                if status == "timeout":
                    trial_result.update({"evalVerdict": "not_evaluated", "runStatus": "timeout",
                                         "errorCategory": None,
                                         "reason": "outer timeout terminated process tree"})
                llm_calls = trial_result.get("llmCalls", [])
                trial_calls = len(llm_calls)
                trial_tokens = sum(call.get("inputTokens", 0) + call.get("outputTokens", 0)
                                   for call in llm_calls)
                total_calls += trial_calls
                total_tokens += trial_tokens
                results.append({"trialId": trial_id, "taskId": case_data["taskId"],
                                "mode": mode, "repeat": repeat, "processStatus": status,
                                "exitCode": process.returncode, "trialDir": str(trial_dir),
                                "evalVerdict": trial_result.get("evalVerdict", "not_evaluated"),
                                "runStatus": trial_result.get("runStatus", status),
                                "errorCategory": trial_result.get("errorCategory"),
                                "reason": redact(trial_result.get("reason", stderr[-1000:])),
                                "llmCalls": trial_calls, "tokens": trial_tokens,
                                "stdout": redact(stdout[-4000:]), "stderr": redact(stderr[-4000:])})
    timestamp = int(time.time())
    summary = output / f"process-summary-{timestamp}.json"
    counts = summarize_rows(results)
    payload = {"schemaVersion": "2.1", "generatedAt": timestamp,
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
