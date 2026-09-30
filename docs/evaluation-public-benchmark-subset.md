# Public benchmark subset preparation

Status: the model-free `google__gson-2479` plumbing pilot is integrated. Its gold control and a
separately mounted mock-candidate control both pass offline. No Agent/model-backed public trial has
been run, and no public benchmark score is claimed.

## Scope

The first public slice should come from the Java portion of **SWE-bench Multilingual**. It complements the project-owned deterministic cases; its results must be reported separately and must not be presented as an official full-benchmark score.

Official sources reviewed on 2026-09-30:

- Dataset overview and construction: <https://www.swebench.com/multilingual.html>
- Dataset schema and access: <https://github.com/SWE-bench/SWE-bench/blob/main/docs/guides/datasets.md>
- Evaluation quick start: <https://github.com/SWE-bench/SWE-bench/blob/main/docs/guides/quickstart.md>
- Multilingual task environments: <https://github.com/SWE-bench/swe-bench-multilingual-tasks>

The official overview lists 43 Java instances across six repositories: `google/gson` (9), `apache/druid` (5), `projectlombok/lombok` (17), `apache/lucene` (9), `reactivex/rxjava` (1), and `javaparser/javaparser` (2).

## Proposed first slice

Select 5 instances, subject to the reproducibility gates below:

- two small-library tasks from Gson, RxJava, or JavaParser;
- one annotation/compiler-sensitive task from Lombok;
- one larger-build task from Lucene or Druid;
- one additional task chosen to avoid duplicating the same repository and change shape.

This is a stratified engineering sample, not a random or representative estimate of all 43 Java tasks. Instance IDs remain unfrozen until the official metadata and task environments are inspected and the baseline verifier is reproduced.

## Selection and exclusion rules

An instance is eligible only when all of the following are recorded:

1. Exact dataset identity and revision, instance ID, repository, base commit, issue URL, and task-environment revision.
2. Repository and benchmark/task-environment license review. Redistribution terms for source, patches, tests, and generated artifacts are recorded per instance; uncertainty excludes the instance from the first slice.
3. The official environment builds from a clean state and reproduces the declared F2P/P2P baseline without changing the task.
4. The task is text-only, does not require external credentials or services, and can run with network disabled after image preparation.
5. Expected runtime and disk use fit the approved local limits. Known flaky instances are excluded; the task repository currently calls out `apache__lucene-13170` as flaky.
6. The issue statement is sufficiently self-contained for TaoPlanAgent's existing file/search/command tools, without adding benchmark-specific hints.

Prefer diversity in repository, build system, change size, and single-file versus multi-file behavior. Do not select by whether a published agent solved the task, and do not expose the gold patch to the Agent.

## Execution boundary

Public tasks must not be copied into the existing `evaluation/fixtures` tree or counted among the 30 project-owned mock cases. Add a separate public-dataset adapter/manifest only after the instance list is frozen.

Each public trial requires:

- an isolated container or equivalent OS sandbox; Git worktrees and `PathGuard` alone are insufficient;
- a pinned repository snapshot and task environment;
- a clean Agent workspace with the gold patch and hidden verifier unavailable to the Agent;
- patch capture followed by independent F2P/P2P evaluation;
- the existing `runStatus`, `evalVerdict`, `errorCategory`, budget, usage, trace, and redaction contract;
- separate summary tables for project-owned and public results.

The initial comparison should use the same five frozen instances for ReAct, Plan, and Team, with one trial per mode during plumbing validation. Repeated model-backed measurements begin only after the baseline verifier and cost controls are approved.

## Integrated plumbing pilot

The first adapter is deliberately limited to `google__gson-2479` and the `gold` / `mock-candidate`
modes. These are verifier plumbing checks, not Agent capability measurements. `PublicBenchmarkMain`:

- accepts only the pinned task identity and requires `task.yaml`, `gold.patch`, and `test.patch`;
- mounts the hidden patches read-only into an ephemeral Docker container;
- runs with `--network none` after a preparation image has cached Maven test dependencies;
- enforces an outer timeout and records the verifier log separately;
- requires all three selected tests to actually start and pass, so Maven's exit code cannot turn a
  `Tests run: 0` result into a false pass;
- records disk growth and a configurable warning threshold, defaulting to 15 GiB;
- emits the existing result contract with mode `public-gold` and an empty LLM-call ledger.

`mock-candidate` additionally requires `--candidate-patch`. The candidate is mounted as
`/solution.patch`; the command does not reference or mount `gold.patch`. The task's hidden test patch
remains a separate read-only mount. For the deterministic plumbing control only, the local candidate
sample is a clearly labelled copy of the gold patch. It must never be reported as an Agent solution.

The Windows pilot required two compatibility steps in the derived task copy: the task patch files and
the two patched Java test files are normalized to LF before `git apply`, and the runtime uses ordinary
Maven rather than the mvnd daemon so its prepared dependency cache remains usable offline. The official
clone, patches, test selectors, and pinned base commit are otherwise unchanged.

Example after preparing `taoplan-eval/sweb-gson-2479:pilot-offline`:

```powershell
docker build -f evaluation/public/pilot/google__gson-2479/Dockerfile.offline `
  -t taoplan-eval/sweb-gson-2479:pilot-offline `
  D:\codextest\taoplan-eval-work\pilot\google__gson-2479-archive-fallback
```

Then run the verifier adapter:

```powershell
java -cp target/tao-plan-agent-1.0-SNAPSHOT.jar com.paicli.eval.PublicBenchmarkMain `
  --task-dir D:\codextest\taoplan-eval-work\pilot\google__gson-2479-archive-fallback `
  --work-dir D:\codextest\taoplan-eval-work `
  --mode gold --timeout-seconds 600 --disk-warning-gb 15
```

The verified local run completed with `evalVerdict=pass`, all 3 selected tests executed, networking
disabled, no model calls, and no 15 GiB disk warning. Its evidence remains under the external D-drive
work directory and is not committed.

The candidate-path control is run separately:

```powershell
java -cp target/tao-plan-agent-1.0-SNAPSHOT.jar com.paicli.eval.PublicBenchmarkMain `
  --task-dir D:\codextest\taoplan-eval-work\pilot\google__gson-2479-archive-fallback `
  --work-dir D:\codextest\taoplan-eval-work `
  --mode mock-candidate `
  --candidate-patch D:\codextest\taoplan-eval-work\mock-candidates\google__gson-2479.mock.patch
```

The local mock-candidate control also completed with 3/3 selected tests passing and zero model calls.
Its first run after Docker Desktop was stopped recorded about 1.02 GiB of D-drive free-space change;
that measurement includes Docker engine/VHD startup activity and stayed below the 15 GiB warning.

## Required approvals before model-backed execution

The following remain intentionally out of scope:

- installing or relocating Docker, WSL, Harbor, Python, `uv`, or benchmark dependencies;
- running autonomous write/command tasks on the Windows host without OS isolation;
- making live model calls or publishing/submitting results.

Before those actions, confirm D-drive locations and disk budget, container/runtime availability, network and data-egress policy, and a numeric live-model cost ceiling. Official leaderboard submission is out of scope; current SWE-bench submission policy must be checked again if publication is later requested.

## Next implementation checkpoint

The next engineering checkpoint is an Agent execution image with Java 17, so TaoPlanAgent can work
inside the same OS boundary and emit a candidate patch without exposing the hidden test or gold patch.
After that, produce a review table for all 43 Java instances, freeze the remaining four IDs, and
validate each baseline verifier. Enabling a live provider still requires a separate approval and cost
ceiling. A failed baseline remains infrastructure evidence, not an Agent failure.
