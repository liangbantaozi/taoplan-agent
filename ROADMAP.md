# TaoPlanAgent Roadmap

This document tracks planned work for TaoPlanAgent. It intentionally focuses on what comes next; completed implementation details and the full development history remain in [README.zh-CN.md](README.zh-CN.md).

Roadmap items describe direction, not delivered functionality. Priorities may change as evaluation data and user feedback improve.

## Current baseline

TaoPlanAgent currently provides ReAct, Plan-and-Execute with DAG validation, Multi-Agent Team execution, memory and context compaction, repository search and RAG, MCP integrations, role-based Skills, HITL and policy controls, Side-Git snapshots, LSP diagnostics, image input, a local Runtime API, and lightweight run traces.

## 1. Reproducible development setup

Planned work:

- Add Maven Wrapper files (`mvnw`, `mvnw.cmd`, and `.mvn/wrapper/`) so contributors do not need a preinstalled Maven version.
- Add GitHub Actions for Java 17 builds and the quick regression suite.
- Keep Maven, Java, and test configuration consistent between local runs and CI.
- Pin optional integration versions where practical, including Chrome DevTools MCP, instead of relying indefinitely on `@latest`.
- Document a minimal clean-machine verification path for Windows, macOS, and Linux.

Success criteria:

- A clean clone can be built with the wrapper and a Java 17+ runtime.
- CI runs automatically for pull requests and pushes to the main branch.
- No API key is required for deterministic unit and regression tests.

## 2. Automated evaluation MVP

The first evaluation milestone will establish a repeatable comparison framework for ReAct, Plan-and-Execute, Team, and later optimization versions.

Delivered phase 2a: the deterministic contract now has one-process-per-trial adapters for ReAct, Plan-and-Execute, and Team; a common evaluation-level LLM/tool/token/time budget; an independent role-aware usage ledger; frozen verifier copies; and a thin runner with repetitions, mode applicability, outer timeout, and JSON/Markdown reconciliation. Thirteen mock-only tasks cover functional changes, safety denials, recovery, role boundaries, and dependency-aware DAG execution. Live-model calibration, cost-backed comparisons, Harbor/Docker, and an OS security sandbox remain planned work and must not be inferred from phase 2a results.

Phase 2b Gate A1 is implemented as offline-only, fail-closed scaffolding for a future read-only live calibration. It adds explicit backend selection, a read-only definition/execution policy, allowlisted credential injection, aggregate stop thresholds, and redacted usage artifacts. Gate A2 network execution, provider/model selection, official price verification, provider-side hard spending limits, and any write/command live task remain pending and separately authorized work.

### Versioned task set

Start with 10–15 tasks, then expand to 30–50 after the runner is stable. The dataset should cover:

- read-only code location and analysis;
- single-file and cross-file changes;
- bug diagnosis and test repair;
- dependency-aware multi-step tasks and Plan DAG execution;
- Multi-Agent collaboration and reviewer behavior;
- HITL, dangerous-command rejection, and path-boundary enforcement;
- read-only and side-effecting MCP permissions;
- long-context compaction and state recovery.

Each task should record its dataset version, repository commit, prompt, recommended mode, allowed tools, expected files or behavior, verification command, time and resource budgets, and safety expectations.

### Isolated runner

The runner should:

1. read the frozen task set;
2. create an isolated Git Worktree for each run;
3. select ReAct, Plan, or Team under the same model and budgets;
4. collect run traces, tool calls, policy events, token usage, and timing;
5. execute deterministic verification;
6. persist JSON results and a Markdown summary.

Evaluation workspaces must not share code changes, conversation state, or memory with earlier runs.

### Deterministic scoring first

Prefer executable checks over an LLM-only reviewer:

- unit and integration test results;
- expected file and behavior checks;
- diff boundary violations;
- forbidden tool calls;
- Plan DAG validity and dependency completion;
- correct HITL and policy outcomes;
- final-answer claims grounded in actual repository facts.

### Core metrics

Report at least:

- task success rate, test pass rate, and Patch Pass@1;
- correct-file and out-of-scope modification rates;
- Plan validity and dependency execution success;
- reviewer first-pass approval rate;
- LLM calls, tool calls, tokens, retries, and repeated-tool rate;
- P50/P95 elapsed time and stalled-run termination rate;
- dangerous-operation rejection, safe-operation false rejection, role-boundary enforcement, HITL accuracy, and path-escape blocking.

Comparisons must use the same task-set version, repository commit, model settings, tool permissions, machine environment, and budgets. Core tasks should run at least three times so reports show averages and success counts instead of treating one successful run as stable capability.

## 3. Evaluation-driven CI regression

Partially delivered in stage 3a: pull requests and pushes to `main` run the existing frozen 13-case deterministic mock matrix without secrets. The gate fails when any applicable trial does not complete with `evalVerdict=pass`, and it retains only redacted summaries and minimal result JSON. This does not include model-backed evaluation or claim model quality.

Stage 3b batch 1 expanded that deterministic gate to 20 cases (57 applicable mock trials plus three not-applicable rows), adding four single-file functional fixes and three exact safety-denial scenarios.

Stage 3c defines 30 frozen project-owned mock cases (71 applicable trials, 19 not-applicable rows): automatic compaction/failure preservation and isolation, in-process MCP failure/fallback, Reviewer retry, and stage-specific budget exhaustion. The exposed retry-exhausted production defect is fixed: three rejections now fail the step, preserve its last result and rejection reason, block dependents, and produce a failed trace. The dedicated grader accepts the expected error only with complete evidence. A separate Java SWE-bench Multilingual plumbing pilot now runs the pinned `google__gson-2479` gold control and a separately mounted mock-candidate control offline in Docker, rejects zero-test false passes, records timeout/disk evidence, and makes no model calls. It validates one local verifier environment and candidate-patch boundary only; the Java 17 Agent execution image, five-instance subset, Agent-produced candidates, public scores, and live calibration remain future work.

Remaining work:

- expand the frozen task set to 30–50 representative tasks;
- add failure categories and version-to-version comparison reports;
- refine the deterministic pull-request subset as the task set grows;
- run broader model-backed evaluations on an explicit schedule or release candidate;
- define regression thresholds for success rate, safety, latency, tokens, and tool usage;
- retain artifacts needed to inspect failed runs without publishing secrets or user data.

## 4. MCP reliability and protocol coverage

Planned MCP work:

- OAuth-based authentication flows;
- `sampling/createMessage` support;
- server recovery, restart, and clearer degraded-state reporting;
- stronger permission metadata for read, write, browser-sensitive, and external-side-effect tools;
- regression tasks for resources, prompts, notifications, authentication, and policy enforcement.

## 5. Release and contributor workflow

Planned project maintenance:

- introduce semantic version tags and release notes;
- publish reproducible release JARs after CI verification;
- add concise contribution and security-reporting guidance;
- keep the English README as the GitHub landing page and the Chinese README as the detailed Chinese reference;
- keep examples free of real credentials, user history, audit records, local databases, and machine-specific paths.

## Known boundaries

The following are not currently delivered:

- a container or VM sandbox;
- complete MCP OAuth, sampling, and automatic recovery;
- a full automated evaluation platform beyond the existing lightweight run trace;
- guaranteed deterministic behavior from external LLM or MCP services.

These boundaries should remain explicit in documentation and release notes.

## Updating this roadmap

Add an item only when it has a clear objective and acceptance criteria. Move implementation details into focused documents under `docs/` once work begins, and update the README only when user-visible behavior is actually available.
