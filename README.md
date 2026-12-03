# TaoPlanAgent

Evaluation publication: [scope and reproducibility limits](docs/evaluation-publication.md), [current delivery status](docs/evaluation-delivery-status.md). Offline platform first release; public live loop remains `timeout_pending_acceptance`, `scoreEligible=false`, cost unknown.

**English** | [简体中文](README.zh-CN.md)

A Java coding agent CLI with Plan DAG execution, role-based Skills, multi-agent collaboration, MCP governance, and traceable safety controls.

![TaoPlanAgent inline TUI](docs/images/hero-inline-tui.png)

TaoPlanAgent is an independently designed and developed command-line coding agent. It combines ReAct, Plan-and-Execute, and Multi-Agent execution paths with repository-aware tools, memory, RAG, MCP integrations, human approval, and reproducible run traces.

The public project name is **TaoPlanAgent**, the terminal uses the short name **TaoPlan**, and the Maven artifact is `tao-plan-agent`.

## Highlights

- **Three execution modes** — use ReAct for direct tasks, Plan-and-Execute for dependency-aware work, and Team mode for planner/worker/reviewer collaboration.
- **Plan DAGs** — validate dependencies, identify parallel batches, review the plan interactively, and export Mermaid DAGs before execution.
- **Repository-aware coding tools** — locate files with glob and grep, read targeted ranges, edit files, run commands, and use semantic search when exact search is not enough.
- **Role-based Skills** — load built-in, user-level, and project-level operating guides only when they are relevant.
- **MCP governance** — connect stdio or Streamable HTTP servers while keeping role permissions, HITL approval, and audit events in the execution path.
- **Context engineering** — combine project instructions, short- and long-term memory, conversation compaction, token budgets, and prompt-cache visibility.
- **Safety controls** — enforce project-root path boundaries, reject known destructive commands, cap resources, request human approval, and record structured audit logs.
- **Terminal-first UX** — stream reasoning and tool activity through a JLine-based inline interface with plan review, a bottom status dock, image input, and Windows-friendly rendering.

## Execution modes

| Mode | Entry point | Best for |
| --- | --- | --- |
| ReAct | Default | Direct analysis, edits, commands, and iterative tool use |
| Plan-and-Execute | `/plan <task>` | Multi-step tasks with explicit dependencies and reviewable execution plans |
| Multi-Agent Team | `/team <task>` | Planner, worker, and reviewer collaboration with role-level tool permissions |

## Screenshots

### Plan-and-Execute

Plans are validated and presented as dependency-aware DAGs before execution. Press `Ctrl+O` to expand the complete plan.

![Plan-and-Execute DAG review](docs/images/plan-dag.png)

### Multi-Agent Team

Team mode coordinates planning, execution, review, retries, and shared resource budgets.

![Multi-Agent Team collaboration](docs/images/team-collaboration.png)

### Human-in-the-Loop approval

Potentially dangerous tools can require an explicit approve, reject, skip, or parameter-edit decision.

![HITL approval prompt](docs/images/hitl-approval.png)

## Requirements

For model-free evaluation, see the [offline evaluation quickstart](docs/evaluation-offline-quickstart.md).
The 1I PowerShell entry explicitly selects own mock cases, public mock and/or Docker acceptance,
uses existing offline dependencies with D-drive outputs, and reports execution, candidate grading,
infrastructure acceptance and unexecuted work separately. These scopes need no API key.

- Java 17 or later
- Internet access for the initial Maven Wrapper and dependency downloads
- At least one supported LLM API key for interactive model use
- Optional: `ripgrep` for faster code search; TaoPlanAgent falls back to its Java scanner when unavailable
- Optional: Node.js, `npx`, and Chrome for the default Chrome DevTools MCP integration

Supported providers include GLM, DeepSeek, StepFun, Kimi/Moonshot, FreeLLMAPI-compatible gateways, XFYun MaaS, and Agnes AI. See [`.env.example`](.env.example) for the current configuration fields.

Stage 1J resolves local Agent/verifier references to full image IDs before execution, shares the
verifier identity with the collector, and uses `--pull=never`. Evidence retains both reference and ID;
this prevents tag drift, not untrusted provenance. Combined baseline/candidate collection defaults to
50,000 entries, 25,000 regular files, 512 MiB logical file sizes and 60 seconds, checked incrementally;
overruns block verification. Deadlines are cooperative and cannot interrupt blocked OS calls.
See the [unified stage map](ROADMAP.md#evaluation-stage-map-2026-10-04) and
[1J semantics/evidence](docs/evaluation-public-benchmark-subset.md#image-identity-and-collection-budgets-1j).

The Python runner now emits schema 3.0 identities and observed elapsed/token coverage.
`evaluation/runner/compare_results.py` compares compatible repeated-run reports with success,
latency and token regression thresholds. Incomplete historical reports are incompatible, and costs
remain unknown. See [report comparison](docs/evaluation-offline-quickstart.md#repeated-run-reports-and-version-comparison);
these mock observations are not real-model capability or billing results.

Public stage 1L adds five pinned candidate task identities, operator preparation/control gates,
JUnit XML selector grading and explicit multi-task/mode mappings. As of 2026-10-06, all four new
environments (JavaParser, Lombok, RxJava and Druid) have offline source/dependencies, local images,
accepted baseline/gold/gold-equivalent controls and completed three-mode mock trials. Their marker
candidates all fail as expected; control PASS and pipeline completion are not solution success.
The initial 1L checkpoint had 51 public Java tests, a separate 17 Python tests and an own matrix
of 71 PASS/19 N/A. See the
[1L/R1 checkpoint](docs/evaluation-public-benchmark-subset.md#1l-and-r1-validation-checkpoint-2026-10-05).
Stage 8's separate final public regression passes 56 tests with 5 default Docker skips; 22 wrapper
configuration checks pass separately on PowerShell 7 and 5.1. Agent timeouts are now task-specific and explicitly overridable
([configuration](docs/evaluation-offline-quickstart.md#explicit-public-task-mapping-1l)).
Stage 9 freezes JavaParser's 25 method identities from pinned sources and the reviewed test patch;
missing, duplicate, skipped or unknown class-run identities cannot pass. Its separate public regression
passes 62 tests with 5 default Docker skips. Six retained logs cover all 25 identities and replay their
historical outcomes. The new spec fingerprint rejects the old JavaParser control bindings; new Docker
control acceptance is still pending, and the old preparation/results and images/JARs are preserved.
Lombok/RxJava/Druid bindings remain valid. Provenance gaps remain. See the
[stage 9 contract and read-only review](docs/evaluation-public-benchmark-subset.md#stage-9-frozen-class-test-identities-2026-10-06).
Its control follow-up built a new offline host JAR (`1a704232…`). After an initial automatic approval
block and explicit user confirmation, the existing engine was restored and three fresh controls
passed: baseline 24 pass/1 expected failure, gold/candidate 25 pass each. Their exact XML identities
and artifact freshness were independently verified; a separate task copy now passes the new control
gate. Three new containers are stopped and retained. Original preparation/results remain unchanged.
JavaParser real preparation exposed and fixed dependent-module rebuilding, fresh Surefire XML collection
and nested-class matching (27 targeted tests pass). Its repaired baseline, gold and gold-equivalent
candidate controls have since passed against one verifier ID. Offline ReAct/Plan/Team mock trials completed with candidate verdict fail (deterministic non-solution marker); no solution or capability result is claimed.
This is offline evaluation-platform plumbing only: public real-model/live runs and further tasks still
need separate authorization. See the [JavaParser checkpoint](docs/evaluation-public-benchmark-subset.md#javaparser-4538-preparation-checkpoint-2026-10-05-1302-cst).
Lombok-3422 (stage 7a) now has offline Ant/Ivy dependencies, verifier/Agent images, and baseline/gold/gold-equivalent controls passing against one verifier ID, after a Windows-host Ant adapter quoting fix; three-mode mock candidates fail as expected (marker patch). See the [Lombok checkpoint](docs/evaluation-public-benchmark-subset.md#lombok-3422-preparation-controls-and-three-mode-mock-stage-7a-2026-10-05).
RxJava-7597 (stage 7b) now has an offline Gradle 7.6.2 cache (plugin portal approved for preparation only), verifier/Agent images, and baseline/gold/gold-equivalent controls passing against one verifier ID, after giving Gradle verifiers 512 instead of 256 PIDs; the F2P selector behaved consistently in three baseline and three gold runs. Three-mode mock candidates fail as expected (marker patch). See the [RxJava checkpoint](docs/evaluation-public-benchmark-subset.md#rxjava-7597-preparation-controls-and-three-mode-mock-stage-7b-2026-10-05).
Druid-13704 (stage 7c) now has offline Maven dependencies for the `processing` module (mulesoft approved for `org.hyperic` only), verifier/Agent images, and baseline/gold/gold-equivalent controls passing against one verifier ID, with no code change. Its Agent phase takes about 1,000–1,150 s, so it needs a 2,400 s Agent timeout. Three-mode mock candidates fail as expected (marker patch). All five candidate public tasks now have offline plumbing acceptance; no solution or capability result is claimed. See the [Druid checkpoint](docs/evaluation-public-benchmark-subset.md#druid-13704-preparation-controls-and-three-mode-mock-stage-7c-2026-10-05).

## Quick start

### 1. Clone the repository

```bash
git clone https://github.com/liangbantaozi/taoplan-agent.git
cd taoplan-agent
```

### 2. Configure a model provider

Copy the example environment file and set at least one API key.

macOS/Linux:

```bash
cp .env.example .env
```

Windows PowerShell:

```powershell
Copy-Item .env.example .env
```

Then edit `.env`, for example:

```dotenv
GLM_API_KEY=your_api_key_here
```

You can instead configure `DEEPSEEK_API_KEY`, `STEP_API_KEY`, `KIMI_API_KEY`, `FREELLMAPI_API_KEY`, `XFYUN_MAAS_API_KEY`, or `AGNES_API_KEY`. Do not commit your `.env` file or real credentials.

### 3. Build

The Maven Wrapper uses Apache Maven 3.9.9 and verifies the distribution's SHA-256 on first download. A clean clone needs a JDK 17 and network access for that download and the initial dependencies. The build and quick regression run without provider credentials. On macOS and Linux, have `unzip` available and use `sh` to invoke the Wrapper.

Windows PowerShell:

```powershell
.\mvnw.cmd -v
.\mvnw.cmd -B -Pquick clean package
```

macOS/Linux:

```bash
sh ./mvnw -v
sh ./mvnw -B -Pquick clean package
```

Check that the version output reports Maven 3.9.9 and Java 17, then check that the build creates the JAR below. To build with the default test-skipping behavior, omit `-Pquick`.

```text
target/tao-plan-agent-1.0-SNAPSHOT.jar
```

The [Clean-machine build smoke workflow](.github/workflows/build-smoke.yml) runs these checks on Windows, macOS, and Linux when manually dispatched.

### 4. Run

Windows PowerShell:

```powershell
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass -Force
.\run-taoplan.ps1
```

The PowerShell launcher selects a valid Java 17+ installation, enables UTF-8, uses the inline renderer, and keeps runtime state inside the project-specific `.home` directory.

Portable Java entry point:

```bash
java -jar target/tao-plan-agent-1.0-SNAPSHOT.jar
```

You can also launch the main class directly:

```bash
sh ./mvnw clean compile exec:java -Dexec.mainClass=com.paicli.cli.Main
```

## Basic usage

Start with a direct ReAct task:

```text
Locate the request validation logic, explain how it works, and do not modify files.
```

Create and review a plan:

```text
/plan analyze the Agent, PlanExecuteAgent, and AgentOrchestrator execution paths and produce a dependency-aware implementation plan
```

Run a collaborative task:

```text
/team inspect the authentication module, fix the failing tests, and review the final patch
```

After a plan is generated:

- `Enter` executes the current plan.
- `Ctrl+O` expands the complete plan.
- `Esc` collapses the expanded plan or cancels the pending plan.
- `I` adds instructions and asks the planner to regenerate the plan.

## Core capabilities

### Coding and repository understanding

- Real-time `glob_files`, `grep_code`, and targeted `read_file` exploration
- File editing, project creation, and bounded shell command execution
- JavaParser-based AST relationships and SQLite-backed code indexing
- RAG semantic retrieval for ambiguous or cross-cutting queries
- LSP diagnostic injection for implementation and review tasks
- Side-Git pre-turn snapshots and controlled workspace restoration

### Models and context

- Runtime model switching through `/model`
- Streaming model responses and preserved reasoning traces where supported
- Short-term and explicit long-term memory
- Project context from `PAI.md` and local overrides
- Automatic and manual conversation compaction with `/compact`
- Token, cache, cost, and elapsed-time visibility in the status dock
- Image input through local paths and clipboard references

### MCP and browser access

TaoPlanAgent supports stdio and Streamable HTTP MCP servers. User-level configuration is loaded from `~/.paicli/mcp.json`, and project-level configuration can be placed in `.paicli/mcp.json`.

The built-in launcher uses `npx -y chrome-devtools-mcp@0.23.0 --isolated=true`. Use a supported Node.js release such as Node.js 22.12+ in the 22.x line, `npx`, and current stable Chrome. `/browser connect` uses automatic connection and requires Chrome 144+ with remote debugging enabled. `/browser connect <port>` uses the existing CDP port path. [Chrome DevTools MCP v0.23.0 configuration](https://github.com/ChromeDevTools/chrome-devtools-mcp/blob/chrome-devtools-mcp-v0.23.0/README.md#configuration)

Existing config files keep their contents. The exact old generated `npx -y chrome-devtools-mcp@latest --isolated=true` configuration uses 0.23.0 for the running CLI process. Other explicit package versions and compatible launch options carry through mode changes. Options such as a custom Chrome executable are used only in modes that support them.

Check the integration status with:

```text
/mcp
/mcp logs chrome-devtools
/browser status
```

Configure OAuth per Streamable HTTP server with an `oauth` object containing the registered public `clientId`, optional `scope`, and optional `callbackPort`. Run `/mcp login <name>` and open the displayed URL. Register the loopback URI `http://127.0.0.1:<port>/callback` with the provider. Port `0` selects an available port. The CLI uses an authorization code with S256 PKCE and keeps the bearer token in memory. Log in again after expiration or HTTP 401. This implementation uses same-origin authorization endpoints. Servers that use static headers can continue to populate them from environment variables.

Set `"autoRestart": true` on a stdio server for up to three delayed reconnect attempts. An interrupted call fails, and a successful reconnect rediscovers tools and resources. `/mcp restart <name>` starts a new retry cycle.

Set `"sampling": true` on a stdio server to enable text sampling during an interactive desktop Team run with DeepSeek. The server can request sampling while it has one pending tool call. Confirm the complete request before it goes to DeepSeek and separately confirm the complete text result before it goes back to the server. The CLI uses separate dialogs and shares Team's model call, token, and time budgets. The sampling request carries only the approved text, with a maximum output of 1,024 tokens. HTTP, headless sessions, and other model backends do not advertise sampling. MCP tool annotations can tighten permission requirements.

### Runtime API and background tasks

The local Runtime API requires an explicit key:

```bash
export PAICLI_RUNTIME_API_KEY=replace_with_a_strong_key
java -jar target/tao-plan-agent-1.0-SNAPSHOT.jar serve --http --port 8080
```

Background tasks are persisted in SQLite and can be managed with `/task` commands.

### WeChat iLink channel

The optional Windows entry points support setup, foreground operation, status checks, and daemon management:

```powershell
.\run-taoplan.ps1 wechat setup
.\run-taoplan.ps1 wechat start
.\run-taoplan.ps1 wechat status
.\run-taoplan.ps1 wechat daemon status
```

The non-interactive channel uses a restrictive policy: read-only tools are allowed by default, while commands and MCP tools must match explicit allowlists.

## Safety model

TaoPlanAgent applies layered safeguards:

1. **Role permissions** hide or reject tools that a planner or reviewer should not use.
2. **HITL approval** can require a human decision before dangerous or externally visible actions.
3. **PathGuard** confines file operations to the active project root and rejects traversal or symbolic-link escapes.
4. **CommandGuard** quickly rejects known destructive command patterns.
5. **Resource limits** cap write sizes, command time, output size, model calls, tool calls, tokens, and elapsed time where applicable.
6. **Audit logs and traces** record policy outcomes, approvals, tool activity, and execution summaries.

These controls are not a container or VM sandbox. Run the agent only in repositories and environments where you understand the granted permissions.

Enable and inspect HITL with:

```text
/hitl on
/hitl
/policy
/audit 20
```

## Built-in tools

| Tool | Purpose |
| --- | --- |
| `read_file` | Read a file or selected line range |
| `write_file` | Write project files within policy boundaries |
| `list_dir` | List directory contents |
| `glob_files` | Find files by glob pattern |
| `grep_code` | Search code by text or regular expression |
| `execute_command` | Run bounded shell commands in the project |
| `create_project` | Create Java, Python, or Node project structures |
| `search_code` | Perform semantic code retrieval |
| `web_search` | Search the web through the configured provider |
| `web_fetch` | Fetch a known URL and extract readable Markdown |
| `revert_turn` | Restore a recent pre-turn Side-Git snapshot |
| `mcp__{server}__{tool}` | Invoke dynamically registered MCP tools |

Independent tool calls in one model response can run concurrently. Plan and Team execution also parallelize independent DAG batches while preserving dependency order.

## Frequently used commands

| Command | Description |
| --- | --- |
| `/plan [task]` | Use Plan-and-Execute for the next or supplied task |
| `/team [task]` | Use Multi-Agent Team mode |
| `/review [--staged\|--base <ref>\|<base>...<head>\|--patch <path>] [focus]` | Run strict read-only local PR / diff code review (`PR_REVIEWER`) |
| `/cancel` | Request cancellation of the active task |
| `/hitl on\|off` | Enable or disable human approval |
| `/mcp` | Show MCP server and tool status |
| `/browser status\|connect\|tabs\|disconnect` | Inspect or switch browser access mode |
| `/policy` | Show active path, command, resource, and audit policies |
| `/audit [N]` | Show recent dangerous-tool audit events |
| `/snapshot` | Inspect recent Side-Git snapshots |
| `/restore <N>` | Restore a selected pre-turn snapshot |
| `/memory list\|search\|delete\|clear` | Manage explicit long-term memory |
| `/save [--global] <fact>` | Save a stable project or global fact |
| `/skill list\|show\|on\|off\|reload` | Manage Skills |
| `/init` | Generate a concise project-level `PAI.md` |
| `/trace` | Export the latest ReAct, Plan, or Team debug trace |
| `/export` | Export the current ReAct conversation as Markdown |
| `/index [path]` | Build or update the code index |
| `/search <query>` | Run semantic code search |
| `/graph <class>` | Inspect code relationships |
| `/clear` | Clear the current conversation and short-term context |
| `/exit` | Exit TaoPlanAgent |

## Architecture

The three execution paths share the same tool, memory, snapshot, policy, MCP, and rendering infrastructure:

```text
User input
   |
   +-- ReAct ---------------- Agent
   +-- /plan ---- Plan DAG -- PlanExecuteAgent
   +-- /team -- roles/DAG --- AgentOrchestrator
                                  |
        +-------------------------+-------------------------+
        | ToolRegistry | Memory | Skills | MCP | HITL/Policy |
        +---------------------------------------------------+
                                  |
                         Repository / external tools
```

Main source areas:

```text
src/main/java/com/paicli/
├── agent/       ReAct, Plan-and-Execute, SubAgent, Team orchestration
├── cli/         CLI entry point, parsing, completion, history
├── context/     Context profiles and token accounting
├── hitl/        Approval policies and terminal interaction
├── llm/         Model providers and client abstractions
├── memory/      Short-term, long-term, and conversation compaction
├── mcp/         MCP clients, transports, resources, and mentions
├── plan/        Tasks, execution plans, dependency validation
├── policy/      Path, command, and audit controls
├── rag/         Code indexing, embeddings, and retrieval
├── render/      Inline, plain, and Lanterna renderers
├── runtime/     HTTP API and durable background tasks
├── skill/       Skill discovery, indexing, and context loading
└── tool/        Built-in and dynamic tool registration
```

## Testing

The default package command prioritizes a runnable JAR and skips tests. Run the appropriate suite when changing behavior:

```bash
# Fast regression suite
sh ./mvnw test -Pquick

# Terminal and renderer smoke tests
sh ./mvnw test -Pphase16-smoke

# Complete test suite
sh ./mvnw test -DskipTests=false
```

On Windows PowerShell, use `.\mvnw.cmd` in place of `sh ./mvnw`.

## Project status

Implemented areas include ReAct, Plan DAG execution, Multi-Agent collaboration, memory and compaction, RAG, multi-model clients, web tools, MCP core, browser session reuse, Skills, terminal rendering, LSP diagnostics, Side-Git snapshots, layered prompts, Runtime API tasks, image input, WeChat iLink text integration, role-level tool filtering, and lightweight run traces.

Evaluation phase 2a provides a mock-only offline comparison MVP for ReAct, Plan-and-Execute, and Team. `EvalMain --mode react|plan|team` runs one trial per process with isolated workspace/home/temp/results directories, a shared evaluation-level LLM/tool/token/time budget, an independent usage ledger, the normal HITL/ToolRegistry/policy/audit chain, and frozen trusted/candidate verifier copies. Thirteen versioned tasks cover functional fixes, protected paths, path escape, Planner/Reviewer role denial, tool-failure recovery, and a dependent DAG. The thin Python runner supports modes, repetitions, non-applicable cases, outer timeouts, and auditable JSON/Markdown summaries. This milestone is deterministic and mock-only: live-model calibration, spending claims, Harbor/Docker, and an OS security sandbox remain out of scope.

Evaluation stage 3a runs that frozen 13-case mock matrix in no-secret pull-request CI on Windows. A batch succeeds only when every applicable child process completes and its independent grader returns `pass`; a completed process with `evalVerdict=fail`, an infrastructure error, a timeout, or an unstarted trial now fails the workflow. The workflow retains only redacted summaries and minimal result JSON for seven days. This is a deterministic assembly and regression gate, not a live-model capability or cost result; expansion to 30–50 tasks, public benchmarks, and scheduled model-backed evaluation remain planned.

The workflow uses an explicit list of every `com.paicli.eval` test class before running the full mock matrix. This keeps the CI scope auditable and avoids a broad test-name pattern accidentally selecting unrelated packages. After stage 3b batch 1 the list contains 15 classes and 38 deterministic tests, including independent functional-grader and safety-denial controls.

Evaluation stage 3b batch 1 expanded the no-secret CI matrix from 13 to 20 cases with four functional fixes and three safety-denial cases (57 applicable trials and three non-applicable rows).

Stage 3c adds ten frozen robustness cases: automatic conversation-history compaction with an 8k mock window, retained goals and tool boundaries, summary failure preserving history, in-process MCP invocation failure and unregistered-tool fallback, Reviewer rejection/retry, and budgets exhausted at three execution stages. The 30-case matrix requests 90 rows: 71 applicable trials and 19 non-applicable rows. Graders verify captured requests, ordered tool events, retry feedback, exact call counts, and unchanged files; isolation tests check that compaction markers never enter a fresh trial. Mock-only `exchanges.json` and `compaction.json` retain redacted verification evidence. Live raw capture remains disabled.

Stage 3c also fixes the production defect exposed by `team-review-retry-exhausted`: three Reviewer rejections now mark the step failed, retain the last execution result and rejection reason, block dependent steps, and produce a failed trace. The frozen robustness grader accepts `error` / `agent_error` only with the exact retry sequence and no side effects. Expected budget stops retain `budget_exceeded`; run status and evaluation verdict remain independent. The existing handling of Reviewer I/O failures is unchanged. These are 30 project-owned mock cases; real MCP startup/transport failures, tool timeout/cancellation, OS sandboxing, public benchmarks, and live-model quality/cost evaluation remain outside this batch.

Public-benchmark plumbing now includes a separate model-free `google__gson-2479` gold-control pilot. `PublicBenchmarkMain` runs its prepared verifier image with networking disabled, enforces timeout and disk-growth evidence, and requires three selected tests to actually execute and pass; `Tests run: 0` cannot pass. This validates local container/verifier integration only. It is not an Agent run, full SWE-bench score, or live-model quality/cost result; details are in `docs/evaluation-public-benchmark-subset.md`.

The same pilot also accepts an explicitly supplied patch in `mock-candidate` mode. The candidate patch and hidden test patch are separate read-only mounts, and the verifier command does not mount `gold.patch`. The passing local mock candidate is a labelled gold-equivalent calibration artifact with zero model calls, not an Agent result.

The Java 17 `agent-pipeline-mock` path now runs real ReAct/Plan/Team assembly with the deterministic mock, exports a fixed-commit baseline from a separate restricted verifier-image container, compares host files without consulting candidate `.git`, emits a production-source-only full-file patch, and invokes the independent offline verifier. Agent, collector, and verifier use unique names; normal exit is inspected, while a still-running or timed-out container is stopped and inspected again until `Running=false`. Stopped containers are retained for audit, not removed. The retained 1G ReAct smoke changed only `GsonBuilder.java`, produced an 80,753-byte patch, made zero real-provider calls, and ran 3/3 selected tests. Its immutable JSON says two successes because the old parser double-counted Maven's class-level and aggregate success lines; the log actually shows 1 pass and 2 failures. The current matcher reports one success on that retained log, while a separate synthetic regression guards against duplicate summary counting. It remains `scoreEligible=false`, not a capability or cost result. Empty/oversized patches, malicious `.git`, Agent failure, and stop/inspect behavior now have focused tests. Remaining boundaries include complete adversarial hidden-material probing, operator trust in image provenance, cooperative filesystem deadlines, four unexpanded tasks, and no authorized live provider.

Phase 2b Gate A1 adds offline-only scaffolding for a future three-trial read-only live calibration. Mock remains the default. Live mode is fail-closed, accepts only the read-only location case, passes an allowlisted child environment, and does not persist raw live requests, responses, or full traces. Local call/token/time limits are stop thresholds and must not be represented as a hard billing cap; a verified provider-side spending limit is still required.

Gate A2 (read-only calibration, user-authorized on 2026-10-05, `glm` / `glm-4.5-air` on the general `/api/paas/v4` endpoint) changed the live tool set to three workspace-confined read-only tools (`read_file`, `list_dir`, `glob_files`), normalizes read paths to the workspace, bumps the case to `2b-gate-a2-r3` (per trial: 20 LLM calls, 60,000 tokens, 16 tool calls, 120 s), lets `glm` honor `--base-url`, and keeps Plan-mode streamed answers only inside evaluation (`PlanExecuteAgent.setReturnStreamedTaskOutputs`, off by default in the CLI). The final run passed 3/3 (one trial each for ReAct/Plan/Team). With n=1 this is not a capability or cost result. The stage used 119 real calls (9 were 401s) and 284,616 tokens; cost is whatever the provider bills. The prompt, tools and caps were adjusted after observed failures, so repeated runs on the frozen r3 case are required before drawing conclusions.

Stage 1H adds explicitly enabled real-Docker acceptance (`paicli.public.docker.acceptance=true`). All five tests passed: real Agent/collector/verifier timeouts observe startup, enforce a 12-second limit on a 120-second controlled command, independently confirm stopped containers, and block later stages; a production-permission Agent probe detects synthetic positive controls while checking named hidden-material, host, socket, environment, and reachable-Git-history paths; and a fresh mock E2E distinguishes completed plumbing from verifier `fail` (3 executed, 1 passed, 2 failed). A separate offline regression batch passed 34 tests and skipped the five Docker tests by default. The image still exposes 1,889 reachable Git commits, and these probes are not exhaustive isolation. All 16 containers from the first and corrected acceptance attempts are stopped and retained, with evidence under `<local-evidence-root>/stage1h-20261004-acceptance`; see [scope and reproduction details](docs/evaluation-public-benchmark-subset.md#real-docker-acceptance-1h).

Planned work and known boundaries are tracked in [ROADMAP.md](ROADMAP.md). The comprehensive implementation history and advanced configuration examples remain available in the [Chinese README](README.zh-CN.md).

Stage 10 (2026-10-07) audits the five retained public task identities and provenance gaps.
The [five-task matrix](docs/evaluation-public-benchmark-subset.md#stage-10-local-source-and-freeze-audit-2026-10-07)
separates local offline freezing from source certification and scoring; Gson remains a legacy
exception and JavaParser fresh controls do not refresh its historical Agent/mock cohort. No
evaluation/build/Docker/live run was added. Later live repetition/solutions require specific
provider, scale, egress and spending authorization.

## Security and secrets

- Never commit `.env`, API keys, bearer tokens, local histories, audit logs, or runtime databases.
- Project file tools are restricted to the selected project root, but command execution is not an operating-system sandbox.
- Review MCP server permissions before enabling tools with external side effects.
- Enable HITL when working in repositories or environments that require explicit approval.

## Contributing

See the [contribution guide](CONTRIBUTING.md), [private security reporting instructions](SECURITY.md), and [release procedure and candidate notes](docs/releasing.md). Issues and pull requests are welcome. Please keep behavior changes focused, add or update tests, and synchronize user-facing command changes with the documentation.

## License

TaoPlanAgent is released under the [Apache License 2.0](LICENSE).
