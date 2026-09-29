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


def write_markdown(path: pathlib.Path, results: list[dict], summary: dict) -> None:
    lines = ["# TaoPlan Evaluation Phase 2a", "",
             "Mock-only deterministic comparison; this is not a live-model capability report.", "",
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
    parser.add_argument("cases", nargs="+")
    args = parser.parse_args()
    repo = args.repo.resolve()
    output = args.output_root.resolve()
    if output.drive.upper() != "D:":
        parser.error("output-root must be on D: for this project's Windows evaluation runner")
    if args.repetitions <= 0:
        parser.error("repetitions must be positive")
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
                           "--trial-dir", str(trial_dir), "--mode", mode]
                child_env = os.environ.copy()
                child_env.update({"TEMP": str(bootstrap_temp), "TMP": str(bootstrap_temp),
                                  "USERPROFILE": str(bootstrap_home), "HOME": str(bootstrap_home),
                                  "PAICLI_AUDIT_DIR": str(bootstrap_audit), "PYTHONDONTWRITEBYTECODE": "1"})
                try:
                    process = subprocess.Popen(command, cwd=repo, stdout=subprocess.PIPE,
                                               stderr=subprocess.PIPE, text=True, encoding="utf-8",
                                               errors="replace", env=child_env)
                except OSError as error:
                    results.append({"trialId": trial_id, "taskId": case_data["taskId"],
                                    "mode": mode, "repeat": repeat, "processStatus": "not_started",
                                    "exitCode": None, "trialDir": str(trial_dir),
                                    "evalVerdict": "not_evaluated", "runStatus": "not_started",
                                    "errorCategory": None, "reason": str(error),
                                    "llmCalls": 0, "tokens": 0, "stdout": "", "stderr": str(error)})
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
                results.append({"trialId": trial_id, "taskId": case_data["taskId"],
                                "mode": mode, "repeat": repeat, "processStatus": status,
                                "exitCode": process.returncode, "trialDir": str(trial_dir),
                                "evalVerdict": trial_result.get("evalVerdict", "not_evaluated"),
                                "runStatus": trial_result.get("runStatus", status),
                                "errorCategory": trial_result.get("errorCategory"),
                                "reason": trial_result.get("reason", stderr[-1000:]),
                                "llmCalls": len(llm_calls),
                                "tokens": sum(call.get("inputTokens", 0) + call.get("outputTokens", 0)
                                              for call in llm_calls),
                                "stdout": stdout[-4000:], "stderr": stderr[-4000:]})
    timestamp = int(time.time())
    summary = output / f"process-summary-{timestamp}.json"
    counts = summarize_rows(results)
    payload = {"schemaVersion": "2.0", "generatedAt": timestamp,
               "summary": counts, "trials": results}
    summary.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    write_markdown(output / f"comparison-{timestamp}.md", results, counts)
    print(summary)
    return 0 if all(item["processStatus"] in ("completed", "not_applicable") for item in results) else 1


if __name__ == "__main__":
    sys.exit(main())
