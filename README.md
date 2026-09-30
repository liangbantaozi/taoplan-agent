# TaoPlanAgent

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

- Java 17 or later
- Maven
- Internet access for the initial Maven dependency download
- At least one supported LLM API key
- Optional: `ripgrep` for faster code search; TaoPlanAgent falls back to its Java scanner when unavailable
- Optional: Node.js and `npx` for the default Chrome DevTools MCP integration

Supported providers include GLM, DeepSeek, StepFun, Kimi/Moonshot, FreeLLMAPI-compatible gateways, XFYun MaaS, and Agnes AI. See [`.env.example`](.env.example) for the current configuration fields.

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

```bash
mvn clean package
```

The default package command skips tests and creates:

```text
target/tao-plan-agent-1.0-SNAPSHOT.jar
```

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
mvn clean compile exec:java -Dexec.mainClass="com.paicli.cli.Main"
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

The default Chrome DevTools MCP integration requires Node.js and `npx`. Check its status with:

```text
/mcp
/mcp logs chrome-devtools
/browser status
```

MCP OAuth and `sampling/createMessage` are not implemented yet. Authenticated remote servers currently use headers populated from environment variables.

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
mvn test -Pquick

# Terminal and renderer smoke tests
mvn test -Pphase16-smoke

# Complete test suite
mvn test -DskipTests=false
```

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

Phase 2b Gate A1 adds offline-only scaffolding for a future three-trial read-only live calibration. Mock remains the default. Live mode is fail-closed, accepts only the read-only location case, exposes and executes only `read_file`, passes an allowlisted child environment, and does not persist raw live requests, responses, or full traces. Gate A2 network calls are not authorized. Local call/token/time limits are stop thresholds and must not be represented as a hard billing cap; a verified provider-side spending limit is still required.

Planned work and known boundaries are tracked in [ROADMAP.md](ROADMAP.md). The comprehensive implementation history and advanced configuration examples remain available in the [Chinese README](README.zh-CN.md).

## Security and secrets

- Never commit `.env`, API keys, bearer tokens, local histories, audit logs, or runtime databases.
- Project file tools are restricted to the selected project root, but command execution is not an operating-system sandbox.
- Review MCP server permissions before enabling tools with external side effects.
- Enable HITL when working in repositories or environments that require explicit approval.

## Contributing

Issues and pull requests are welcome. Please keep behavior changes focused, add or update tests, and synchronize user-facing command changes with the documentation.

## License

TaoPlanAgent is released under the [Apache License 2.0](LICENSE).
