#!/usr/bin/env python3
"""Read-only comparison of v3 runner reports. Exit: 0 OK, 1 failed, 2 incompatible, 3 regression."""
import argparse
import json
import pathlib
import re
import sys
try:
    from evaluation.runner.run_trials import number, summarize_rows, batch_succeeded
except ModuleNotFoundError:
    from run_trials import number, summarize_rows, batch_succeeded


def validate(report):
    errors = []
    identity = report.get("identity")
    if report.get("schemaVersion") != "3.0" or not isinstance(identity, dict):
        return ["missing v3 identity"]
    required = ("backend", "provider", "model", "endpointSha256", "graderRegistrySha256", "runnerSha256", "cases", "modes", "repetitions", "budgets", "environment", "code")
    if any(not identity.get(key) for key in required):
        return ["incomplete identity"]
    for field in ("backend", "provider", "model"):
        if field in report and report[field] != identity[field]:
            errors.append("report and identity disagree: " + field)
    backend = identity["backend"]
    live_policy = identity.get("liveEvidencePolicy")
    if backend == "live":
        if (not isinstance(live_policy, dict) or live_policy.get("version") != "no-payload-v1"
                or not valid_sha256(live_policy.get("logbackConfigurationSha256"))
                or not isinstance(identity["provider"], str) or identity["provider"] == "mock"
                or not isinstance(identity["model"], str) or identity["model"].startswith("deterministic-eval-mock")):
            errors.append("invalid live identity or evidence policy")
    elif backend != "mock" or identity["provider"] != "mock" or live_policy is not None:
        errors.append("invalid mock identity or backend")
    if "codingManifest" in identity:
        manifest = identity["codingManifest"]
        if (backend != "mock" or not isinstance(manifest, dict) or not manifest.get("datasetVersion")
                or not valid_sha256(manifest.get("sha256"))):
            errors.append("invalid coding manifest identity")
    for section, keys in {"budgets": ("timeoutSeconds", "maxTotalLlmCalls", "maxTotalTokens", "maxTotalElapsedSeconds"),
                          "environment": ("os", "machine", "cpuCount", "hostSha256", "python", "java", "childEnvironmentPolicy", "timing"),
                          "code": ("revision", "sourceSha256", "classpathSha256")}.items():
        if not isinstance(identity[section], dict) or any(not identity[section].get(k) for k in keys):
            errors.append("incomplete " + section)
    if isinstance(identity["budgets"], dict) and any(not number(v) or v <= 0 for v in identity["budgets"].values()):
        errors.append("invalid budgets")
    repetitions = identity["repetitions"]
    modes = identity["modes"]
    if type(repetitions) is not int or repetitions <= 0 or not isinstance(modes, list) or len(set(modes)) != len(modes) or any(m not in ("react", "plan", "team", "review") for m in modes):
        return errors + ["invalid matrix configuration"]
    cases = identity["cases"]
    if not isinstance(cases, list) or any(not isinstance(c, dict) or any(not c.get(k) for k in ("taskId", "datasetVersion", "caseSha256", "fixtureSha256", "grader", "graderSha256", "graderHarnessSha256", "budget", "modes")) for c in cases):
        return errors + ["incomplete case identity"]
    if len({c["taskId"] for c in cases}) != len(cases):
        errors.append("duplicate case identity")
    for case in cases:
        for field in ("mockScriptSha256", "graderImplementationSha256"):
            if field in case and not valid_sha256(case[field]):
                errors.append("invalid " + field)
        if (backend == "mock" and isinstance(case["taskId"], str) and case["taskId"].startswith("coverage-")
                and not valid_sha256(case.get("mockScriptSha256"))):
            errors.append("missing coverage mock script identity")
        if case["grader"] == "coverage-runtime" and not valid_sha256(case.get("graderImplementationSha256")):
            errors.append("missing coverage runtime grader identity")
    expected = {(c["taskId"], m, r): m in c["modes"] for c in cases for m in modes for r in range(1, repetitions + 1)}
    rows = report.get("trials")
    if not isinstance(rows, list):
        return errors + ["missing trials"]
    seen, trial_ids = set(), set()
    for row in rows:
        if not isinstance(row, dict):
            errors.append("invalid trial")
            continue
        if not isinstance(row.get("taskId"), str) or not isinstance(row.get("mode"), str) or type(row.get("repeat")) is not int:
            errors.append("invalid trial identity")
            continue
        key = (row.get("taskId"), row.get("mode"), row.get("repeat"))
        if key in seen or key not in expected:
            errors.append("duplicate or unexpected trial")
        seen.add(key)
        status, verdict = row.get("processStatus"), row.get("evalVerdict")
        if status not in ("completed", "error", "timeout", "not_started", "not_applicable") or verdict not in ("pass", "fail", "not_evaluated"):
            errors.append("invalid trial status")
        if key in expected and (status != "not_applicable") != expected[key]:
            errors.append("incorrect applicability")
        if status in ("not_started", "not_applicable", "timeout") and verdict != "not_evaluated":
            errors.append("invalid excluded verdict")
        if row.get("errorCategory") in ("infra_error", "operator_cancelled") and verdict != "not_evaluated":
            errors.append("invalid error verdict")
        if status not in ("not_started", "not_applicable"):
            if not row.get("trialId") or row["trialId"] in trial_ids:
                errors.append("missing or duplicate trialId")
            trial_ids.add(row.get("trialId"))
            for name in ("elapsedMillis", "tokens", "llmCalls"):
                if not number(row.get(name)):
                    errors.append("missing or invalid " + name)
        for name in ("tokens", "llmCalls"):
            if row.get(name) is not None and (type(row[name]) is not int or row[name] < 0):
                errors.append("invalid count " + name)
    if seen != set(expected):
        errors.append("missing matrix trials")
    return sorted(set(errors))


def valid_sha256(value):
    return isinstance(value, str) and re.fullmatch(r"[a-f0-9]{64}", value) is not None


def compare(before, after, success_drop=0.0, latency_increase=0.1, token_increase=0.1):
    thresholds = {"successDrop": success_drop, "latencyIncrease": latency_increase, "tokenIncrease": token_increase}
    if any(not number(v) for v in thresholds.values()) or success_drop > 1:
        raise ValueError("thresholds must be finite nonnegative; success drop must be <= 1")
    errors = ["baseline: " + e for e in validate(before)] + ["candidate: " + e for e in validate(after)]
    if not errors:
        for key in sorted(before["identity"].keys() | after["identity"].keys()):
            if key != "code" and before["identity"].get(key) != after["identity"].get(key):
                errors.append("identity mismatch: " + key)
    result = {"schemaVersion": "1.0", "status": "incompatible" if errors else "ok", "reasons": errors,
              "thresholds": thresholds, "cost": None, "costStatus": "unknown",
              "note": "Mock timing/token changes are deterministic harness observations, not live capability or billing claims.", "byMode": {}}
    if errors:
        return result
    result["code"] = {"baseline": before["identity"]["code"], "candidate": after["identity"]["code"]}
    old, new = summarize_rows(before["trials"]), summarize_rows(after["trials"])
    regressions = []
    for mode in before["identity"]["modes"]:
        a, b = old["byMode"][mode], new["byMode"][mode]
        changes = {}
        for label, av, bv, threshold in (
                ("successRate", a["successRate"], b["successRate"], success_drop),
                ("p50Millis", a["elapsedMillis"]["p50"], b["elapsedMillis"]["p50"], latency_increase),
                ("p95Millis", a["elapsedMillis"]["p95"], b["elapsedMillis"]["p95"], latency_increase),
                ("tokens", a["tokens"], b["tokens"], token_increase)):
            delta = None if av is None or bv is None else bv - av
            changes[label] = {"baseline": av, "candidate": bv, "delta": delta}
            if delta is not None and ((label == "successRate" and -delta > threshold) or (label != "successRate" and delta > av * threshold)):
                regressions.append(mode + ": " + label)
        result["byMode"][mode] = {"baseline": a, "candidate": b, "changes": changes}
    result["regressions"] = regressions
    # Failure takes precedence; regressions are still reported independently.
    result["status"] = "failed" if not batch_succeeded(after["trials"]) else "regression" if regressions else "ok"
    return result


def markdown(result):
    lines = ["# Evaluation comparison", "", "Status: " + result["status"], "", result["note"], "", "Cost: unknown", ""]
    lines.extend("- " + reason for reason in result["reasons"])
    lines.extend(["", "| Mode | Metric | Baseline | Candidate | Delta |", "| --- | --- | ---: | ---: | ---: |"])
    for mode, entry in result["byMode"].items():
        for name, values in entry["changes"].items():
            lines.append(f"| {mode} | {name} | {values['baseline']} | {values['candidate']} | {values['delta']} |")
    lines.extend("- Regression: " + reason for reason in result.get("regressions", []))
    return "\n".join(lines) + "\n"


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=pathlib.Path)
    parser.add_argument("candidate", type=pathlib.Path)
    parser.add_argument("--format", choices=("json", "markdown"), default="json")
    parser.add_argument("--max-success-drop", type=float, default=0)
    parser.add_argument("--max-latency-increase", type=float, default=.1)
    parser.add_argument("--max-token-increase", type=float, default=.1)
    args = parser.parse_args(argv)
    try:
        reports = [json.loads(p.read_text(encoding="utf-8")) for p in (args.baseline, args.candidate)]
        if any(not isinstance(r, dict) for r in reports):
            raise ValueError("report must be an object")
        result = compare(*reports, args.max_success_drop, args.max_latency_increase, args.max_token_increase)
    except (OSError, ValueError, TypeError, KeyError) as error:
        result = {"status": "incompatible", "reasons": ["invalid input or threshold: " + type(error).__name__], "note": "No performance conclusion.", "byMode": {}, "cost": None}
    print(json.dumps(result, ensure_ascii=False, indent=2) if args.format == "json" else markdown(result))
    return {"ok": 0, "failed": 1, "incompatible": 2, "regression": 3}[result["status"]]


if __name__ == "__main__":
    sys.exit(main())
