#!/usr/bin/env python3
"""Thin phase-1b runner: one Java process and one fresh D-drive directory per trial."""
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


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--repo", required=True, type=pathlib.Path)
    parser.add_argument("--output-root", required=True, type=pathlib.Path)
    parser.add_argument("--classpath", required=True)
    parser.add_argument("--timeout-seconds", type=int, default=60)
    parser.add_argument("cases", nargs="+")
    args = parser.parse_args()
    repo = args.repo.resolve()
    output = args.output_root.resolve()
    if output.drive.upper() != "D:":
        parser.error("output-root must be on D: for this project's Windows evaluation runner")
    output.mkdir(parents=True, exist_ok=True)
    results = []
    for case_name in args.cases:
        case_path = (repo / case_name).resolve()
        case_data = json.loads(case_path.read_text(encoding="utf-8"))
        trial_id = f"{case_data['taskId']}-{int(time.time())}-{uuid.uuid4().hex[:8]}"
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
                   "--trial-dir", str(trial_dir)]
        child_env = os.environ.copy()
        child_env.update({"TEMP": str(bootstrap_temp), "TMP": str(bootstrap_temp),
                          "USERPROFILE": str(bootstrap_home), "HOME": str(bootstrap_home),
                          "PAICLI_AUDIT_DIR": str(bootstrap_audit)})
        process = subprocess.Popen(command, cwd=repo, stdout=subprocess.PIPE,
                                   stderr=subprocess.PIPE, text=True, encoding="utf-8",
                                   errors="replace", env=child_env)
        try:
            stdout, stderr = process.communicate(timeout=args.timeout_seconds)
            status = "completed" if process.returncode == 0 else "error"
        except subprocess.TimeoutExpired:
            terminate_tree(process)
            stdout, stderr, status = "", "outer timeout terminated process tree", "timeout"
        results.append({"trialId": trial_id, "taskId": case_data["taskId"],
                        "processStatus": status, "exitCode": process.returncode,
                        "trialDir": str(trial_dir), "stdout": stdout[-4000:],
                        "stderr": stderr[-4000:]})
    summary = output / f"process-summary-{int(time.time())}.json"
    summary.write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding="utf-8")
    print(summary)
    return 0 if all(item["processStatus"] == "completed" for item in results) else 1


if __name__ == "__main__":
    sys.exit(main())
