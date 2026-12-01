# TaoPlanAgent Roadmap

This document tracks planned work for TaoPlanAgent. It intentionally focuses on what comes next; completed implementation details and the full development history remain in [README.zh-CN.md](README.zh-CN.md).

Roadmap items describe direction, not delivered functionality. Priorities may change as evaluation data and user feedback improve.

## Current baseline

TaoPlanAgent currently provides ReAct, Plan-and-Execute with DAG validation, Multi-Agent Team execution, memory and context compaction, repository search and RAG, MCP integrations, role-based Skills, HITL and policy controls, Side-Git snapshots, LSP diagnostics, image input, a local Runtime API, and lightweight run traces.

## Evaluation stage map (2026-10-04)

The two numbering tracks are independent. “Delivered” below means the stated offline scope,
not completed real-model capability/cost evaluation. Early 1A–1F labels retain the original
implementation sequence; later hardening supersedes their limitations without rewriting evidence.
Rows for JavaParser and stages 7a/7b retain their dated handoff context; their pending-task statements
were superseded by 7c. All four added tasks now have offline controls and three-mode mock evidence.

| Track / stage | Status and delivered scope | Dependency, acceptance and authorization gate |
| --- | --- | --- |
| Own 2a | Delivered: 13 versioned mock cases, three adapters, budgets, independent ledger and frozen graders | Offline per-trial isolation and reconciliation; no model-quality conclusion |
| Own 2b | Gate A1 delivered (offline fail-closed scaffolding); Gate A2 read-only calibration ran once (glm-4.5-air, case `2b-gate-a2-r3`, 3/3 pass, n=1, not a capability/cost result) | Explicit live authorization, generic eval key, fixed provider/model, data-egress confirmation and spending controls before read-only calibration; write/command trials require separate approval |
| Own 3a | Delivered initial no-secret Windows PR gate | Applicable trials must finish with grader PASS; infra/missing/timeout block; seven-day redacted artifacts |
| Own 3b | Batch 1 delivered: 20 cases, 57 applicable + 3 N/A records | Functional and exact safety-denial evidence; further breadth beyond the frozen set is pending |
| Own 3c | Delivered: 30 cases, 71 applicable + 19 N/A; compaction, in-process MCP, Reviewer and budget robustness | Dedicated graders validate expected errors/stops; real MCP transport, cancellation and model quality remain outside scope |
| Public 1A | Completed read-only Agent/verifier architecture and isolation design | Sanitized input, separate Agent/collector/verifier responsibilities; offline mock only |
| Public 1B | Delivered pure Docker command preparation and isolation contract tests | Non-root, network none, restricted mounts/environment/resources; no Docker execution in prepare |
| Public 1C | Delivered strict sanitized input and noninteractive mock Agent entry | Reuse real three-mode assembly; usage/trace/output contracts, scoreEligible=false; historical 24-test compatibility batch includes the 13 new tests, not 37 |
| Public 1D | Delivered Java 17 image and three-mode offline smoke | Minimal build context, pinned source and limited image checks; historical build permission does not authorize new builds/pulls |
| Public 1E | Delivered mock Agent → candidate patch → independent verifier plumbing | Marker is not a solution; historical successfulSelectedTests=2 was duplicate counting, retained logs show 1 pass / 2 fail |
| Public 1F | Completed isolation-negative review and boundary documentation | Identified host Git trust and Docker-client-only timeout gaps; implementation closure follows in 1G, real checks in 1H |
| Public 1G | Delivered trusted-image baseline file comparison and named-container lifecycle | Skip candidate .git; fixed commit; source-only patch; stop/inspect confirmation; non-score E2E |
| Public 1H | Delivered explicit real-Docker timeout acceptance and limited hidden-material probes | Five Docker checks and separate regression batch; incomplete adversarial coverage; retained evidence is immutable |
| Public 1I | Delivered explicit offline entry and separate outcome reporting | Own/public/Docker selections; fresh D-drive assembly; process success is not candidate PASS |
| Public 1J | Delivered local image-ID pinning and bounded host collection | Resolve once before execution, no pull, shared verifier identity; incremental combined tree budgets; independent unit and Docker evidence in the linked checkpoint |
| Public 1K | Delivered documentation only: finite threat scope, operator provenance record, gap dispositions and closure criteria | Retains 1J/pipeline; no new enforcement, signature verification, Docker/tests or live calls; consistency review and diff check close this stage for remaining-four-task selection review |
| Public 1L (2026-10-05) | Offline code and 43-task selection review delivered: five pinned candidate identities, preparation/control gates, XML selector grading, multi-task/mode mapping and unbuilt image templates | 51 Java tests pass; four new tasks still lack source/license/image preparation and real baseline/gold/candidate acceptance. No new Docker run or frozen five-task score |
| Public 1L JavaParser follow-up | Source/dependencies and local verifier/Agent images built; real baseline exposed XML-report incompatibility; rebuild/fresh-report/nested-class fixes pass 27 targeted tests | First baseline retained as infra_error; repaired baseline/gold/gold-equivalent candidate controls passed 14:07 CST against verifier 748a7752 (bound in preparation record). 14:44 CST: collector fixed for unchanged spaced upstream paths (14 targeted PASS), Agent image rebuilt (a86582b9); ReAct/Plan/Team mock completed with candidate fail (expected marker patch), provider calls 0. 14:50 CST final verification passed (JAR diff limited to collector; all containers stopped/retained); provenance gaps and cumulative budgets retained; other tasks/live pending authorization |
| Public 1L Lombok-3422 (stage 7a) | Source/Ant/Ivy offline dependencies, verifier 896934b2 and Agent f8e4c27b images; Ant adapter fixed for Windows-host argv quoting (24 targeted PASS) | First baseline retained as infra_error; baseline/gold/gold-equivalent controls pass (391 fresh XML cases each, bound in preparation record); ReAct/Plan mock completed with candidate fail (expected); Team completed on third attempt (first interrupted by pause, second 300 s agent timeout; both retained); provider calls unchanged; RxJava/Druid pending |
| Public 1L RxJava-7597 (stage 7b) | Source/Gradle 7.6.2 offline cache (plugins.gradle.org approved for one prep container), verifier 43fc0710 and Agent 22d7b9f2 images; Gradle verifier PID limit 256→512 (Maven/Ant unchanged; 25 targeted PASS) | First baseline retained as infra_error (EAGAIN); baseline/gold/gold-equivalent controls pass (58 fresh XML cases each, bound in preparation record); F2P consistent over 3 baseline + 3 gold runs (n=3, no proof of stability); ReAct/Plan/Team mock completed first attempt with candidate fail (expected); provider calls unchanged; Druid pending |
| Public 1L Druid-13704 (stage 7c) | Source/`processing` Maven offline dependencies (mulesoft `org.hyperic` only, approved), verifier 01e34ccb and Agent 40d79442 images; no code change | Baseline/gold/gold-equivalent (Java-only gold subset, approved) controls pass (3 single-case fresh XML each, bound); ReAct/Plan/Team mock completed with candidate fail (expected); Agent phase about 1,000–1,150 s (2,400 s timeout); 17 containers stopped and retained; provider calls unchanged |
| Reporting R1 (2026-10-05) | Implemented v3 run identity, observed timing/metric coverage, failure classification and read-only version comparison | Compatible case/fixture/grader/runner/configuration/environment required; candidate code may differ. Historical incomplete reports are incompatible; cost remains unknown and live evidence remains pending |

Stage 10 (2026-10-07) audits the five retained public task identities and provenance gaps.
The [five-task matrix](docs/evaluation-public-benchmark-subset.md#stage-10-local-source-and-freeze-audit-2026-10-07)
separates local offline freezing from source certification and scoring; Gson remains a legacy
exception and JavaParser fresh controls do not refresh its historical Agent/mock cohort. No
evaluation/build/Docker/live run was added. Later live repetition/solutions require specific
provider, scale, egress and spending authorization.

SDD 005 (2026-11-30) closes the Gson offline control-binding gap in a separate D-drive task copy
(`stage1l-gson-controls-20261130/task`, spec `3e2db146…`, host JAR `e0d817aa…`, pinned verifier
`sha256:9de316ef…`) while preserving the untouched legacy `pilot` directory for backward-compatible
tests. Independent `baseline` (1 pass / 2 expected F2P failures), `gold` (3/3 pass), and Java-only
`mock-candidate` (3/3 pass) controls all completed with fresh XML verification and 3 stopped/retained
containers (`Running=false`, `network=none`, zero provider calls). Provenance and non-score limits remain unchanged.

### Next work and gates (remaining after offline 1L/R1)

Stage 8 (2026-10-06) completed task-specific Agent timeout configuration and one final regression
of all existing PublicBenchmark Java classes: 56 PASS, 5 default Docker skips, no failures/errors.
Separate wrapper batches passed 22 checks each on PowerShell 7 and 5.1. No Docker/live run, image rebuild, commit or push was performed;
historical controls remain evidence for their recorded images/JARs.

Stage 9 (2026-10-06) closes JavaParser class coverage with 25 frozen method identities, including
six nested methods. Independent regression: 62 PASS, 5 default Docker skips, no failures/errors.
Six historical logs have exact coverage and retain their original outcomes under offline replay.
JavaParser's changed spec fingerprint rejects its old control bindings; fresh Docker controls under
the new contract remain pending. Other task bindings are unchanged. Read-only review defaults to
stdout, with 8 entry checks and unchanged hashes for 32 historical files. No Docker/live run or
image/JAR rebuild occurred. Stage 9 stops after handoff; the 30-case own matrix is unchanged.
Control follow-up: after explicit user confirmation resolved an initial automatic startup-approval
block, the existing engine ran three fresh controls with new host JAR `1a704232…` and the pinned
verifier. All three pass their expectations with 25 exact fresh XML identities each. A separate
task copy now passes the new fingerprint gate; old task/results remain intact. Three new containers
are stopped and retained, no Agent images/trials or live runs added. Stage 9 is complete and stops.

| Order | Pending work | Prerequisite and acceptance |
| --- | --- | --- |
| 1 | Use the refreshed JavaParser control copy for later separately requested work | Stage 9's three fresh controls pass under the new fingerprint; use `stage1l-stage9-20261006/control-task-stage9`, preserving the rejected historical binding. Existing Agent images/JARs remain their historical versions; no later stage starts automatically |
| 2 | Task-specific provenance evidence or broader threat acceptance, when triggered | Apply 1K to new image pairs; incomplete provenance stays explicitly non-score/mock-only under operator trust, arbitrary unknown/contaminated images are deferred/rejected. Renamed/encoded material, unreachable objects, layers and races have bounded future checks for approved scope expansion, not an indefinite prerequisite to selection review |
| 3 | Repeat real-model calibration on the frozen `2b-gate-a2-r3` case (repetitions>1), then separately authorized solutions | Explicit model/key/egress/spending approval; start read-only, validate redacted accounting and stop controls; local thresholds are not billing hard caps |
| 4 | Comparable capability/cost evidence using the R1 report tooling | Run frozen task/model/configuration repeatedly with independent graders; verify prices and record costs before claiming live results. R1 implements comparison mechanics, not capability/cost measurements |

Use the [public checkpoint and evidence](docs/evaluation-public-benchmark-subset.md#image-identity-and-collection-budgets-1j)
and [1K scope, provenance and closure policy](docs/evaluation-public-benchmark-subset.md#finite-threat-scope-and-image-provenance-policy-1k),
plus the [offline run guide](docs/evaluation-offline-quickstart.md). Counts from different invocations must
remain separate; no public score or real-model capability evaluation is complete.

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

Phase 2b Gate A1 is implemented as offline-only, fail-closed scaffolding for a future read-only live calibration. It adds explicit backend selection, a read-only definition/execution policy, allowlisted credential injection, aggregate stop thresholds, and redacted usage artifacts. Gate A2 read-only calibration was run once under user authorization on 2026-10-05 (`glm` / `glm-4.5-air`, general endpoint, user-confirmed provider-side spending limit): live tools are now `read_file`, `list_dir` and `glob_files`; the case is `2b-gate-a2-r3` (20 calls / 60,000 tokens / 16 tools / 120 s per trial); `glm` honors `--base-url`; Plan mode keeps streamed answers only in evaluation (off by default in the CLI). The final run passed 3/3 with n=1, using 119 calls and 284,616 tokens across the stage (cost per provider bill). Because the case was tuned after observed failures, repeated runs on the frozen r3 case are required before any conclusion. Official price verification and any write/command live task remain pending and separately authorized work.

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

Stage 1I adds a thin [offline PowerShell entry](docs/evaluation-offline-quickstart.md) with explicit
own-case, public-mock and Docker-acceptance selections. It reuses existing runners/tests, creates
a fresh D-drive assembly POM and reports process status, candidate grading, infrastructure assertions
and unexecuted work separately. It does not expand tasks, enable live models, or close the existing
image-trust, reachable-history and isolation boundaries; 1J subsequently adds bounded host collection.

Partially delivered in stage 3a: pull requests and pushes to `main` run the existing frozen 13-case deterministic mock matrix without secrets. The gate fails when any applicable trial does not complete with `evalVerdict=pass`, and it retains only redacted summaries and minimal result JSON. This does not include model-backed evaluation or claim model quality.

Stage 3b batch 1 expanded that deterministic gate to 20 cases (57 applicable mock trials plus three not-applicable rows), adding four single-file functional fixes and three exact safety-denial scenarios.

Stage 3c defines 30 frozen project-owned mock cases (71 applicable trials, 19 not-applicable rows): automatic compaction/failure preservation and isolation, in-process MCP failure/fallback, Reviewer retry, and stage-specific budget exhaustion. The exposed retry-exhausted production defect is fixed: three rejections now fail the step, preserve its last result and rejection reason, block dependents, and produce a failed trace. The dedicated grader accepts the expected error only with complete evidence. A separate Java SWE-bench Multilingual plumbing pilot runs the pinned `google__gson-2479` controls offline in Docker and rejects zero-test false passes. Stage 1G hardens the Java 17 mock Agent pipeline: a restricted collector exports a fixed-commit baseline from the trusted verifier image, host comparison skips candidate `.git`, and uniquely named Agent/collector/verifier containers are stop/inspect-confirmed `Running=false` and retained for audit. The retained marker run changed only `GsonBuilder.java`, executed 3/3 tests, actually passed 1 and failed 2, and made zero real-provider calls; old JSON saying two successes is preserved historical duplicate-count evidence, while the current Runner counts only class-level Maven summaries. Empty/oversized change, malicious `.git`, Agent failure, and lifecycle tests are delivered. This remains non-score plumbing. Full adversarial hidden-material isolation, per-image provenance evidence and any signature-verification implementation, the other four tasks, real Agent solutions, public scores, and live calibration remain future work; the finite operator policy is documented in 1K below.

Stage 1H delivered opt-in real-Docker acceptance: five tests pass for forced Agent/collector/verifier timeouts, startup and independent stop evidence, downstream blocking, limited production-permission hidden-material probes with synthetic positive controls, and fresh mock E2E completed/fail separation. A separate regression batch passes 34 tests with five Docker tests skipped by default. All 16 containers across the initial Windows quoting failure and corrected batch are stopped and retained. Reachable Git history remains exposed (1,889 commits); these probes do not establish exhaustive isolation or authorize live providers. Image provenance, broader adversarial coverage, and the remaining four tasks remain open; 1J later bounds host collection and fixes execution to locally resolved image IDs.

Stage 1K delivers the finite threat-scope and operator provenance policy as documentation only,
superseding the earlier pending policy-definition item. Provenance collection, triggered adversarial
checks and any signature-verification implementation remain future work; no historical image is
retroactively certified. Stage 1L now supplies the remaining-four-task selection review and offline
adapters; per-task gates still precede preparation/runtime acceptance. Full sandbox claims and live scoring remain
outside the accepted scope.

Remaining work:

- expand the frozen task set to 30–50 representative tasks;
- collect repeated comparable runs using R1 failure categories and version-to-version reports;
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
