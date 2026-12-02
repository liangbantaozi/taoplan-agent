# Public benchmark subset preparation

公开材料说明：原始证据本地保留、未附发布。`<local-evidence-root>` 为历史证据位置占位符，不是可运行命令；历史批次未在本次重新执行。见[发布范围](evaluation-publication.md)。

Status: the model-free `google__gson-2479` verifier plumbing pilot is integrated. Its gold control
and a separately mounted gold-equivalent mock-candidate control pass offline. A Java 17 execution
image and a deterministic mock-only Agent-to-collector-to-verifier smoke now exercise the real
ReAct assembly without a provider call. Stage 1G replaced host Git collection with a trusted-image
baseline plus host-side file comparison, and added named-container stop/inspect confirmation. Stage 1H
adds opt-in real-Docker timeout acceptance and limited in-container hidden-material probes. The
latest smoke executed all 3 selected tests; the retained Maven log shows 1 pass and 2 failures for
the explicit non-solution marker. This is not a live/model-backed public trial, a general untrusted-
Agent sandbox, or a public benchmark capability or cost result. Stage 1J pins local image IDs and
bounds host collection; stage 1K below delivers the finite threat scope and operator provenance
policy as documentation only, without new enforcement or execution evidence.

Current status (2026-10-06): the four additional tasks, JavaParser/Lombok/RxJava/Druid, have
completed separately authorized offline preparation, three independent controls and three-mode mock
trials (dated checkpoints below). Control PASS means the expected baseline or positive control held;
their mock pipelines completed with candidate FAIL for non-solution markers. Provenance gaps remain.
Historical statements about unprepared environments describe their own checkpoint, not current status.
Stage 9's JavaParser coverage fix changes its spec fingerprint: historical control/results remain
intact, but their bindings are rejected by the new Agent gate. Three fresh controls have since
passed and a new task copy is accepted; see [fresh control acceptance](#stage-9-fresh-control-acceptance-2026-10-06).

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

Public tasks must not be copied into the existing `evaluation/suites/` tree or counted among the 30 project-owned mock cases. Add a separate public-dataset adapter/manifest only after the instance list is frozen.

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
- mounts the hidden patches read-only into a uniquely named Docker container that is stopped,
  inspected as `Running=false`, and retained for audit rather than automatically removed;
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
  <local-evidence-root>\pilot\google__gson-2479-archive-fallback
```

Then run the verifier adapter:

```powershell
java -cp target/tao-plan-agent-1.0-SNAPSHOT.jar com.paicli.eval.PublicBenchmarkMain `
  --task-dir <local-evidence-root>\pilot\google__gson-2479-archive-fallback `
  --work-dir <local-evidence-root> `
  --mode gold --timeout-seconds 600 --disk-warning-gb 15
```

The verified local run completed with `evalVerdict=pass`, all 3 selected tests executed, networking
disabled, no model calls, and no 15 GiB disk warning. Its evidence remains under the external D-drive
work directory and is not committed.

The candidate-path control is run separately:

```powershell
java -cp target/tao-plan-agent-1.0-SNAPSHOT.jar com.paicli.eval.PublicBenchmarkMain `
  --task-dir <local-evidence-root>\pilot\google__gson-2479-archive-fallback `
  --work-dir <local-evidence-root> `
  --mode mock-candidate `
  --candidate-patch <local-evidence-root>\mock-candidates\google__gson-2479.mock.patch
```

The local mock-candidate control also completed with 3/3 selected tests passing and zero model calls.
Its first run after Docker Desktop was stopped recorded about 1.02 GiB of D-drive free-space change;
that measurement includes Docker engine/VHD startup activity and stayed below the 15 GiB warning.

## Mock Agent pipeline checkpoint (1G)

`PublicBenchmarkMain --mode agent-pipeline-mock` now has a deliberately non-score path for the
pinned Gson task. It creates a sanitized, exact-field task input; runs the real ReAct, Plan, or Team
assembly with `ScriptedEvalLlm`; copies the pinned repository into a dedicated writable workspace;
collects a production-source-only candidate patch after Agent exit; and passes that patch to the
existing offline verifier. The Agent container is non-root, read-only apart from dedicated workspace,
output, and tmp mounts, has networking disabled, drops Linux capabilities, enables
`no-new-privileges`, and receives only an allowlisted locale/time-zone environment. Agent artifacts
explicitly record `backend=mock`, `scoreEligible=false`, and `realProviderCalls=0`.

Candidate collection no longer invokes host Git against Agent-controlled metadata. A separate
resource-limited collector container uses the operator-supplied trusted verifier image, verifies the
pinned commit `4dfae77af3d543bea2782f85a154cc070290f086`, and exports a clean baseline without `.git`.
The host then walks the baseline and candidate trees as files, uses `SKIP_SUBTREE` for `.git`, rejects
adds/deletes, links, non-regular files, unsupported paths, oversized changed files, and changes outside
Gson production Java sources, and emits a bounded full-file diff. The collector evidence records the
baseline image/commit/tree hash and `candidateGitMetadataConsulted=false`.

Agent, collector, and verifier runs receive unique container names. After the Docker client exits,
the normal lifecycle checks `docker inspect`; a still-running container is stopped and inspected
again, while a timeout stops first and then inspects. Successful confirmation means `Running=false`, not that
the container was deleted: containers are intentionally retained for audit and no `docker rm` is run.

The latest retained D-drive evidence is:

- pipeline summary: `<local-evidence-root>\stage1g-e2e-final-20261004-0315\agent-pipeline-results\google__gson-2479-mock-20261003-191415-299-3e25e0c6\pipeline-summary.json`;
- collector evidence and candidate: the sibling `collector-evidence.json` and `candidate.patch`;
- Agent evidence: the sibling `agent-output\agent-result.json`, `usage.json`, and `trace.json`;
- verifier result/log: `verifier-work\results\google__gson-2479-mock-candidate-20261003-191611-510\result.json` and `verifier.log`.

That run made 3 deterministic mock LLM calls and 0 real-provider calls. The Agent exited normally;
the collector produced an 80,753-byte full-file diff changing only
`gson/src/main/java/com/google/gson/GsonBuilder.java`; and the verifier completed with
`evalVerdict=fail`. All 3 selected tests ran. The retained Maven log contains two failed class-level
summaries and one successful class-level summary, so the actual result is 1 pass and 2 failures. The
historical `pipeline-summary.json` / `result.json` say `successfulSelectedTests=2` because the old
parser counted both Maven's class-level and aggregate success lines; those immutable historical
artifacts are not rewritten. The current parser counts only the class-level summary ending in
`-- in com.google.gson.GsonBuilderTest`. A focused unit regression uses synthetic class-level plus
aggregate Maven lines to prevent duplicate counting; a separate read-only check of the retained E2E
log with the corrected matcher gives `executed=3, successful=1`. The earlier 1E verifier log has the
same actual 1-pass/2-failure result despite its old JSON count. The candidate remains an intentional
marker, not a task fix.

### Verified test coverage and remaining isolation work

Current unit/contract tests verify exact secret-free input fields; rejection of live/provider/key
arguments; non-root/offline/read-only/resource-limited Docker argv; separation of read-only input and
writable mounts; rejection of sensitive/broad/overlapping host paths; deterministic mock execution
through ReAct, Plan, and Team; structured artifacts on an Agent budget failure; production-source-only
patch validation; rejection of test/build/traversal/`.git`/verifier paths, symlink patches, binary
patches, and contaminated patch prefixes; and verifier rejection of zero-test false passes. Added
coverage verifies trusted baseline export, `.git` subtree skipping and malicious-config non-execution,
empty/no-change and oversized-source rejection, Agent-failure short circuit, and named-container
stop/inspect fail-closed behavior. Four collector failure artifacts are retained as negative evidence.

Test counts are separate invocations: the earlier public-benchmark suite passed 32 tests; the final
collector-focused run passed 7 tests; and the final Runner-focused run passed 12 tests, including the
Maven duplicate-summary regression. These must not be added together or described as one aggregate
or full-suite result.

The former host-Git execution and unconfirmed-container-stop blockers are closed in implementation
and mock E2E. The following boundaries remain before treating the runner as a general untrusted/live
Agent sandbox:

- stage 1H probes named hidden-patch paths, mount-parent/host paths, Docker sockets, environment-name
  leakage, and a limited reachable-Git-history search under production Agent permissions. This is not
  exhaustive adversarial isolation: arbitrary renamed/encoded content, unreachable Git objects,
  image layers, runtime vulnerabilities, and side channels are not covered;
- trusted-baseline provenance still depends on the operator. Stage 1J pins the inspected local image ID
  for execution; it does not authenticate image origin or validate registry signatures;
- stage 1J bounds combined host tree traversal and checks elapsed time cooperatively; filesystem calls
  may still block, and the baseline container export has its separate timeout rather than a disk quota;
- `agent-pipeline-mock` currently returns process success for an ordinary completed verifier FAIL.
  This is a plumbing-completed exit contract, so callers must inspect `evalVerdict` rather than treating
  process success as candidate success;
- no live provider is authorized, and the remaining four tasks of the proposed five-instance slice
  have not been selected or validated.

## Real Docker acceptance (1H)

`PublicBenchmarkDockerIsolationTest` runs only when the system property
`paicli.public.docker.acceptance=true` is explicitly set. The only production changes are package-level
visibility for the existing two executor classes/methods; execution and lifecycle behavior are unchanged.
The test preserves production Docker user, mounts, resource limits, and permissions, replacing only the
container command for controlled probes. Scripts use base64 transport to survive Windows argument quoting.
No images are built or pulled, no provider is invoked, and containers keep `--network none`.

The accepted 2026-10-04 run is retained at
`<local-evidence-root>/stage1h-20261004-acceptance`:

| Evidence under that root | Result |
| --- | --- |
| `docker-final-test.log`, `docker-final-reports/` | Real Docker batch: 5 tests, 0 failures/errors/skips |
| `regression-test.log`, `target/surefire-reports/` | Separate offline batch: 34 passed, 5 Docker tests skipped |
| `docker-test.log`, `first-attempt-reports/`, `docker/` | Preserved initial attempt: 1 failure and 4 errors from Windows probe/inspect quoting; not accepted isolation evidence |
| `all-owned-containers-inspect.json` | Independent audit of all 16 containers from both attempts: every `Running=false`; retained, not deleted |
| `agent-image-id.txt` / `verifier-image-id.txt` within `docker-final/` | Local image identities observed before execution; recording is not a digest-pinning policy |

Final timeout evidence lives under `docker-final/`:

| Scenario directory | Container | Elapsed time |
| --- | --- | --- |
| `agent-timeout-f08d9c3f` | `taoplan-public-agent-8f859440f6cc4665885ef1032166680c` | 17,341 ms |
| `collector-timeout-0d4e59dc` | `taoplan-public-collector-3445dd08fc514f3893ba1b06be249a50` | 17,322 ms |
| `verifier-timeout-6456d26c` | `taoplan-public-verifier-06af41e590e24b5090c36355cfe4b1ef` | 17,333 ms |

Each scenario records `running-before-timeout.txt`, `container.log`, `timeout.json`,
`elapsed-millis.txt`, and an independent `final-inspect.json`. All observed `Running=true` and the
startup marker before a 12-second outer timeout interrupted a 120-second sleep; no after-sleep marker
appeared. Approximately five additional seconds are the production stop grace period. Agent timeout
blocks collector/verifier; collector timeout blocks patch collection/verifier (its preceding Agent is
a controlled successful stand-in); verifier timeout returns `timeout` / `not_evaluated`.
The existing collector-timeout summary places its reason in `agent.status`, while `agent.timedOut`
still describes the preceding Agent; use `collector-status.json` for collector timeout evidence.
This schema naming was not changed in 1H.

`docker-final/isolation-probe-82cec38d/probe.log` records readable synthetic gold/test marker files
and 13 blocked named paths covering hidden patch locations, mount parents, host task paths, Docker
sockets, and `/proc/1/root`. It checks UID 65532, no-new-privileges, zero effective capabilities,
credential-like environment **names** (never values), and non-forwarding of a host-only synthetic
environment variable. A limited filename scan finds no extra gold/test patch in the scanned roots.
Reachable Git history contains 1,889 commits, no commits beyond the fixed base, no gold/test patch
paths, and no changes matching two known hidden-test identifiers. Git history is still readable;
unreachable objects, arbitrary renamed/encoded content, image layers, kernel/runtime weaknesses,
and side channels were not tested. No real hidden patch is copied to the Agent.

The fresh E2E summary is
`docker-final/mock-e2e-4f66304e/agent-pipeline-results/google__gson-2479-mock-20261004-043338-237-1272a308/pipeline-summary.json`.
It reports completed plumbing with verifier `completed` / `fail`, 3 selected tests executed,
1 successful class summary and 2 failures, zero real-provider calls, and `scoreEligible=false`.
Each of its three containers has independent final-inspect evidence. This is not a model quality score.

Reproduction uses the retained `acceptance-pom.xml` (a copy of the repository POM with absolute source
and resource paths and D-drive Surefire `argLine`/output paths; repository `pom.xml` is unchanged).
Use Java 17, offline Maven, `-Dmaven.repo.local=<local-evidence-root>/m2`, D-drive `TEMP`/`TMP`
and `java.io.tmpdir`, and `-Djunit.jupiter.tempdir.cleanup.mode.default=NEVER`. Set host environment
`STAGE1H_HOST_SENTINEL=synthetic-host-only`; pass `-Dtest=PublicBenchmarkDockerIsolationTest`,
`-DskipTests=false`, the opt-in property, `-Dpaicli.public.docker.output=<fresh-D-drive-output>`, and
`-Dpaicli.public.docker.task=<local-evidence-root>/pilot/google__gson-2479-archive-fallback`.
The two local image tags are `taoplan-eval/sweb-gson-2479:pilot-offline` and
`taoplan-eval/sweb-gson-2479:agent-java17-stage1g-20261004`. Artifacts and containers are deliberately
retained; cleanup requires separate confirmation. Batch counts above must not be combined with the
historical 32/7/12 batches into a purported single run.

## Required approvals before model-backed execution

The following remain intentionally out of scope:

- installing or relocating Docker, WSL, Harbor, Python, `uv`, or benchmark dependencies;
- running autonomous write/command tasks on the Windows host without OS isolation;
- making live model calls or publishing/submitting results.

Before those actions, confirm D-drive locations and disk budget, container/runtime availability, network and data-egress policy, and a numeric live-model cost ceiling. Official leaderboard submission is out of scope; current SWE-bench submission policy must be checked again if publication is later requested.

## Next implementation checkpoint

Stage 1K closed the policy-definition checkpoint under the finite scope below. Stage 1L completed
the 43-instance review and offline adapters; subsequent authorized stages completed preparation and
offline controls/mock for all four added tasks. Stage 8 closes configuration/regression work below.
Stage 9 closes the JavaParser class-selector completeness gap with frozen exact method identities.
Its new fingerprint now has three independently verified fresh controls bound in a new task copy;
offline replay alone did not satisfy that gate. Each later new baseline/control requires independent
validation before Agent trials. Broader adversarial trials require the specific acceptance work below; live
execution additionally requires separate provider/model, key, data-egress and spending approval.
A failed baseline remains infrastructure evidence, not an Agent failure.

## Image identity and collection budgets (1J)

Both standalone `gold` / `mock-candidate` verifier runs and `agent-pipeline-mock` resolve requested
references with local `docker image inspect --format={{.Id}}` before running containers. Only a single
full lowercase `sha256:<64 hex>` identity is accepted. Missing images, inspect errors/timeouts or malformed
IDs fail closed; no image is pulled. Pipeline resolves both images before starting Agent, then reuses
the same verifier identity for collector and verifier without re-resolving the tag. All three `docker run`
commands explicitly use `--pull=never`. `prepare` and command builders remain free of Docker side effects.

Pipeline stores `agent-image-identity.json` / `verifier-image-identity.json` and includes the identities
in its summary. Collector evidence keeps `baselineImage` (requested reference) plus `baselineImageId`.
Standalone verifier stores `image-identity.json`, linked from result evidence. Failed resolutions retain
the requested reference with `resolutionStatus=not_resolved`, alongside failure outcome/reason.
A local image ID prevents tag drift; it is not proof of trustworthy origin, a registry digest policy,
or signature verification. Removal of that image causes execution failure instead of an implicit pull.

Host collection uses one shared budget across baseline and candidate, starting at `collect` entry:

| Limit | Default | Counting / boundary |
| --- | --- | --- |
| Entries | 50,000 | Each visited directory (including both roots and skipped root `.git` directories) and file; skipped descendants are not visited/countable |
| Regular files | 25,000 | Both trees combined, including unchanged files; links/nonregular files still rejected |
| Logical file bytes | 536,870,912 (512 MiB) | Sum of observed regular-file sizes during traversal, counting baseline and candidate separately; sparse logical size counts, not allocated disk space |
| Elapsed | 60,000 ms | Monotonic clock; traversal, comparison and baseline hashing; checked between operations and hash chunks |

Equality at a limit is allowed; exceeding any limit aborts. Limits are internal defaults with package
injection for small deterministic tests, not new CLI flags. Collection checks before retaining each
entry/file, rather than collecting an unlimited list then validating. Root `.git` uses `SKIP_SUBTREE`;
host never invokes Git against candidate metadata. Changed-file and patch limits remain 1 MiB each;
changed-file reads are capped and baseline hashing streams bounded chunks. File-byte totals describe
observed metadata, not a stable filesystem snapshot or cumulative I/O quota. Concurrent host mutation,
blocked OS calls and baseline-export disk consumption are not made safe by these budgets.

Collector failure produces a rejected collector status and null verifier in `pipeline-summary.json`;
no candidate pass is inferred. Existing CLI returns infrastructure/non-evaluated exit 2 and 1I can
retain the failure as unstarted/not-evaluated verification. No entry-script or CLI options changed.

### 1J validation evidence (2026-10-04)

Evidence root: `<local-evidence-root>/stage1j-20261004-165752`.

| Independent batch / check | Actual result and evidence |
| --- | --- |
| Targeted offline JUnit | 35 passed, 5 Docker tests skipped by default; `unit.log`, `build/surefire-reports/`; pipeline 13, Agent runner 7, verifier runner 15 |
| Explicit real Docker | 5 passed, no failures/errors/skips; `docker.log`, `docker-reports/`; includes one mock E2E, not five candidate solutions |
| 1I function compatibility | 4 retained-evidence mappings passed; `wrapper-compatibility.json`; resolution/budget failure → exit 2 and not evaluated, completed candidate fail → exit 1 |
| Independent container audit | 8 newly created containers, all inspected `Running=false`, `network=none`, retained; `owned-container-audit.json` |
| Repository formatting | `git diff --check` passed; `diff-check.log`; existing unrelated changes preserved |

The mock E2E summary is under
`docker/mock-e2e-1ed96744/agent-pipeline-results/google__gson-2479-mock-20261004-090214-307-396d0e7c/pipeline-summary.json`.
It reports completed / fail, 3 tests executed, 1 pass and 2 failures, zero real-provider calls and
`scoreEligible=false`. Only `GsonBuilder.java` changed; patch size is 80,753 bytes. Collector usage is
2,953 entries, 2,578 regular files and 9,639,619 observed logical bytes across both trees.

Resolved local Agent ID: `sha256:c5686d8fd3e84a908e9dfdc5712c416bbd5756f011e954837f94857463e5c07b`.
Resolved local collector/verifier ID: `sha256:9de316ef641840a14543303d099f31f4e5be9d46aa774dc2f0c67aebf6bfa815`.
Container inspections independently matched these identities. The eight containers comprise four Agent,
two collector and two verifier containers, including controlled timeout stand-ins and the isolation probe.
No containers, images or files were deleted; no image build/pull, dependency installation or live call ran.

The unchanged 1I entry was not fully rerun: its existing reporting functions were exercised against
this batch's evidence. The own-case matrix and wider test suite were not rerun. Historical 1H/1I
artifacts remain unchanged, and independent batch counts must not be added together.

## Finite threat scope and image provenance policy (1K)

Status (2026-10-04): documentation delivered. This checkpoint retains
Agent → restricted collector → host file comparison → independent verifier. It changes no code,
schemas, images, Docker permissions or 1J limits. Requirements below are operator review gates and
future acceptance criteria, **not implemented automatic provenance checks**. Historical 1H/1J
evidence is referenced without rerunning it; this stage creates zero containers and makes zero
model calls.

### Scope and trust assumptions

Accepted use is offline, non-score plumbing with deterministic mock Agents, operator-reviewed local
images, a trusted host/Docker runtime, and dedicated work directories with no concurrent writers.
Hidden patches remain outside Agent input and mounts. Agent files and metadata remain untrusted:
the host does not execute candidate Git, and the verifier receives only a validated source patch.
Collector/verifier images and build materials are trusted inputs; checking baseline HEAD alone
does not prove their worktree or tools are uncontaminated.

Malicious image publishers, hostile host processes, runtime/kernel exploits, side channels and
arbitrary concealed answers are outside this accepted scope. Exclusion is not evidence of protection.
A complete provenance record still does not establish a general untrusted-Agent/live sandbox or
authorize capability scoring.

### Evidence, gaps and bounded follow-up

| Threat | Existing evidence | Remaining gap | Current disposition | Future acceptance before expanding scope |
| --- | --- | --- | --- | --- |
| Renamed/encoded material | 1H readable synthetic controls, 13 blocked named paths, limited filename scan and two hidden-test identifiers in reachable history | Arbitrary renamed files, archives or encodings were not checked; named-path absence is not answer absence | Trust reviewed build inputs only; exclude concealed-material resistance from claims; known contamination blocks use | Declare a finite fixture set of synthetic renamed/encoded markers, retain readable positive controls and demonstrate exclusion from Agent-readable artifacts; record forms and search limits, reject/rebuild contaminated inputs without claiming exhaustive detection |
| Unreachable Git objects | 1H inspected 1,889 reachable commits; 1G exports a baseline without `.git` and skips candidate root `.git` on host | Agent image still exposes history; unreachable loose/packed objects were not checked; host skipping does not prevent Agent reads | Accept recorded history exposure only for non-score mock plumbing; fixed HEAD is not clean-history proof | Inventory reachable/unreachable objects in reviewed image materials, or construct reviewed source-only Agent input; seed an unreachable synthetic object as a positive control and demonstrate exclusion under production Agent permissions |
| Image layers/build residue | Agent Dockerfile uses limited final-stage copies and selected patch-path checks; 1J fixes executed local ID | No lower-layer/deleted-file audit or proof that caches, copied Git objects and binaries lack hidden material | Trust operator-reviewed construction with missing evidence marked; labels/path scans are not provenance | Review final-image ancestry, build contexts, copy inputs and caches; use synthetic lower-layer/deleted markers to verify the declared exposure boundary; require a clean reviewed rebuild where materials cannot be explained |
| File races/concurrent mutation | Agent and collector stop/inspect confirmation precedes comparison; 1J rejects observed links/nonregular files, bounds reads/budgets; patch creation uses atomic rename | Paths may change between traversal, size/mismatch, read and hash; atomic patch creation does not snapshot inputs; deadlines cannot interrupt blocked OS calls | Require exclusive operator-controlled work directories and no concurrent writers; suspected mutation invalidates run acceptance | If hostile writers enter scope, implement a stable collection boundary and test replacement/link-swap races plus post-collection patch mutation; no outside-tree read or unverified patch may reach verifier; this protection is not delivered |

These follow-ups are triggered by scope expansion or contamination evidence, not an unbounded
prerequisite to selecting four more tasks. Runtime escape resistance and exhaustive encoding or
side-channel coverage need a separate objective; they are not 1K completion criteria.

### Operator provenance record

Before accepting a new task image pair, retain this review record in a separately authorized
D-drive evidence area. This is a documentary contract, not a new runner manifest/schema. Hidden
patch contents and secrets must not enter Agent-visible records.

| Required record | Minimum evidence and interpretation |
| --- | --- |
| Origin/custody | Repository/registry or local artifact source, acquisition/build date, responsible operator, requested reference and route into the local engine; mark unknowns |
| Revisions | Dataset/task-environment revisions, instance ID, repository base commit, TaoPlanAgent source revision and uncommitted build inputs; mutable tags/labels alone are insufficient |
| Build materials | Dockerfiles/scripts and hashes, build arguments, reviewed context/copy-input inventory, Agent JAR hash, base-image identities, dependency/cache origin, build log and resulting image mapping; mark missing historical materials without reconstructing certainty |
| Hidden-material separation | Account for history, caches and layers; identify gold/test storage and exclusion from Agent build inputs/mounts under the declared scope; link bounded probes and exceptions |
| Execution identity | Requested references and full local `sha256:<64hex>` IDs for Agent and collector/verifier; link 1J identity JSON, collector evidence and independent container inspections matching actual IDs; collector/verifier share one resolved identity |
| Decision | Operator/reviewer, date, scope, evidence links, gaps and disposition: accepted for offline mock plumbing, deferred pending evidence, or rejected for known contamination |

Local image ID is not a registry manifest digest, publisher identity or signature. Record registry
digests when available without substituting them for local execution IDs. The selected policy is
operator-reviewed provenance plus local-ID pinning for this finite offline scope. Signature
verification is neither implemented nor required to close 1K; later adoption requires an explicit
trust-root/identity policy, tooling and rejection tests. A signature alone would not prove absence
of hidden material.

Incomplete provenance never permits promotion to model-backed or score-eligible use. An operator
may retain or repeat existing bounded mock plumbing with an explicit missing-evidence decision,
`scoreEligible=false` and zero real-provider calls, only while accepting the trusted-host/image
assumption. This does not permit arbitrary unknown or known-contaminated images: defer/reject those
until reviewed or rebuilt under separate authorization. Historical evidence remains valid only for
its recorded limited claims; 1K does not retroactively certify image origin.

### Closure and handoff

1K ends when this document and ROADMAP agree on the unchanged pipeline/1J controls, each threat's
evidence/gap/disposition/future check, the provenance record and missing-evidence rule, and the
distinction between policy and enforced checks. Document consistency review and `git diff --check`
are sufficient validation for this documentation-only delivery. No new isolation implementation,
Docker run, image build/pull, test batch or provenance certification is required to close 1K.

At 1K closure the next unit was **remaining-four-task selection review**, now recorded in 1L below: a candidate/exclusion table with exact
IDs, licenses, revisions, selectors, offline feasibility, resource estimates and per-image provenance
gaps. Review can proceed with gaps recorded; freezing/execution still require the selection gates,
accepted image disposition, explicit file/image/resource authorization and independent baseline/control
evidence before Agent trials. Reuse 1J controls. Defer tasks needing broader threat scope or scope
them separately rather than expanding 1K indefinitely. Live calibration and public capability/cost
reports remain separate, unapproved stages.

## Public task selection review (1L, 2026-10-05)

The local task-environment checkout at
`<local-evidence-root>/swe-bench-multilingual-tasks` was inspected at revision
`6e08cbcd763c869abd7aae4bcb9e1b3991180777`. This is a selection review, not a frozen
five-task dataset or baseline acceptance. Gold/test patch contents were not used to select tasks.
F/P counts below are declared F2P/P2P **selectors**, not executed test counts; some selectors
identify classes or parameterized cases rather than individual test methods.

| Instance | F/P | First-slice disposition |
| --- | ---: | --- |
| apache__druid-13704 | 1/2 | Preferred: processing arithmetic aggregation |
| apache__druid-14092 | 1/1 | Reserve: leader client and cloud-related build modules |
| apache__druid-14136 | 3/2 | Druid alternative: processing interval overlap |
| apache__druid-15402 | 1/2 | Reserve: group-by cache |
| apache__druid-16875 | 1/2 | Reserve: server monitoring |
| apache__lucene-11760 | 1/11 | Reserve: Gradle/JDK17 |
| apache__lucene-12022 | 1/23 | Defer: broader geometry selection |
| apache__lucene-12196 | 1/11 | Preferred Lucene alternative: Gradle/JDK17 |
| apache__lucene-12212 | 1/10 | Defer: facet tests |
| apache__lucene-12626 | 1/106 | Defer: JDK21 and broader regression selection |
| apache__lucene-13170 | 1/8 | Exclude first slice: local changelog identifies flakiness |
| apache__lucene-13301 | 1/0 | Defer: no declared P2P and JDK21 |
| apache__lucene-13494 | 1/8 | Defer: JDK21 and short-class-name mapping |
| apache__lucene-13704 | 1/39 | Defer: JDK21 and broader selection |
| google__gson-1014 | 2/0 | Defer: no declared P2P |
| google__gson-1093 | 1/4 | Reserve: older Gson revision |
| google__gson-1100 | 1/2 | Reserve: older Gson revision |
| google__gson-2024 | 3/0 | Defer: no declared P2P |
| google__gson-2061 | 2/4 | Reserve: two test classes |
| google__gson-2134 | 2/1 | Gson alternative: date parsing |
| google__gson-2158 | 6/4 | Reserve: larger selector set |
| google__gson-2311 | 1/2 | Lower-complexity fallback; duplicates Gson repository |
| google__gson-2479 | 2/1 | Retain existing pilot |
| javaparser__javaparser-4538 | 1/1 | Preferred: core-testing, Maven/JDK17 |
| javaparser__javaparser-4561 | 1/1 | JavaParser alternative: symbol-solver-testing |
| projectlombok__lombok-2792 | 1/300 | Defer: broad declared regression selection |
| projectlombok__lombok-3009 | 1/322 | Defer: broad selection, JDK17 |
| projectlombok__lombok-3042 | 1/301 | Defer: broad selection |
| projectlombok__lombok-3052 | 2/302 | Defer: broad selection |
| projectlombok__lombok-3215 | 1/311 | Defer: broad selection |
| projectlombok__lombok-3312 | 1/8 | Reserve: Ant/JDK11 |
| projectlombok__lombok-3326 | 1/4 | Lombok alternative: UtilityClass |
| projectlombok__lombok-3350 | 1/2 | Reserve: JDK17 |
| projectlombok__lombok-3371 | 1/2 | Reserve: JDK17 |
| projectlombok__lombok-3422 | 1/1 | Preferred: Helper, Ant/JDK11 |
| projectlombok__lombok-3479 | 1/2 | Reserve: JDK17 |
| projectlombok__lombok-3486 | 1/328 | Defer: broad selection |
| projectlombok__lombok-3571 | 2/2 | Reserve: JDK17 |
| projectlombok__lombok-3594 | 1/2 | Reserve: JDK11 |
| projectlombok__lombok-3602 | 2/0 | Defer: no declared P2P |
| projectlombok__lombok-3674 | 2/1 | Reserve: JDK11 |
| projectlombok__lombok-3697 | 1/34 | Defer: broader regression selection |
| reactivex__rxjava-7597 | 1/56 | Conditional preference: Gradle coverage; race stability unverified |

Deferral reflects this engineering sample, not invalidity of the instance. Candidate preference
does not authorize substituting selectors or silently dropping a P2P set. If RxJava fails offline
or stability acceptance, Gson-2311 is a proposed fallback with explicitly reduced repository diversity.

| Preferred new instance | Pinned base commit | Local environment metadata |
| --- | --- | --- |
| javaparser__javaparser-4538 | `e0eb16b8870fc05c03ab794e502dd76f97422e26` | JDK17, Maven, `javaparser-core-testing`; F `NodeTest`, P `NodePositionTest` |
| projectlombok__lombok-3422 | `dbd6ad41df78e1c1491be60ec0166ceb3bd8bb05` | JDK11, Ant; F `javac-HelperInMethod.java(lombok.transform.TestWithDelombok)`, P `javac-HelperInInitializationBlock.java(lombok.transform.TestWithDelombok)` |
| apache__druid-13704 | `51dfde02840017092486fb75be2b16566aff6a19` | JDK11, Maven `processing`; `ArithmeticPostAggregatorTest` methods `testPow` (F), `testDiv` and `testQuotient` (P) |
| reactivex__rxjava-7597 | `13a8d83656940dce0c18e8e0a2a17ac157dd1ddb` | JDK11, Gradle; `ObservableSwitchTest`, F `innerOnSubscribeOuterCancelRace` and all 56 declared P selectors |

### Preparation gates still open

- Dataset revision and issue links need independent evidence; task-environment revision alone is
  not the dataset revision. The inspected environment checkout has no discovered LICENSE file;
  per-revision source and dataset/environment/patch/test redistribution terms remain unverified.
- A separate read-only local image inventory found Gson evaluation images and Maven JDK11/17
  bases, but none of the four new task images. This inventory is not provenance certification.
- Offline wrapper distributions, test providers, Maven/Gradle/Ant/Ivy caches and build-script
  adaptations must be prepared and reviewed under a separately approved download/build scope.
  `install -DskipTests` or `test.compile` alone does not prove an offline verifier can execute tests.
- Druid and Lombok/RxJava environments modify build files. Agent and collector must share the
  reviewed resulting baseline; removing clean-worktree checks without accounting for those
  changes is not acceptance. The Java17 Agent runtime must remain separate from task JDK needs.
- New-task baseline, gold control and gold-equivalent candidate control have not run. CPU,
  memory, disk growth and elapsed time have no measured new-task evidence. Selector count does
  not estimate build cost. The historical 15 GiB disk warning is not a storage hard limit.

Freeze each task only after the above gates and 1K provenance disposition are recorded. New
Agent trials follow independent baseline/control acceptance; three-mode mock runs remain
non-score plumbing even when their execution and infrastructure assertions succeed.

### 1L implemented adapter and pending runtime acceptance

The five catalog identities are now implemented in `PublicBenchmarkTaskSpec`, with fixed
repository/commit/build/JDK metadata. This is an allowlist of candidates, not evidence that five
tasks are ready. Host preparation validates `task.yaml` identity and uses the task's `tests.json`;
external `eval.sh` is not executed. Unknown tasks and missing new-task preparation are rejected.

New tasks require operator-owned `public-task-preparation.json` with exactly these fields:

| Field | Meaning |
| --- | --- |
| `schemaVersion` | `public-task-preparation-v1` |
| `instanceId`, `repo`, `baseCommit` | Exact catalog identity |
| `disposition` | `accepted-offline-mock`; operator declaration, not provenance certification |
| `productionRoots`, `smokeSource` | Reviewed production directories and an existing Java marker file; no guessed upstream paths |
| `testsSha256` | SHA-256 of the exact `tests.json` bytes; F2P and P2P sets must both be nonempty |
| `baselineResult`, `goldResult`, `candidateControlResult` | Control-result paths, resolved from the task directory; empty only while preparing independent controls |

`PublicBenchmarkMain --mode baseline` applies hidden tests without a solution patch. Baseline
acceptance requires declared F2P selectors to fail and P2P selectors to pass; its grader PASS
means the expected baseline was reproduced, not that the task was solved. `gold` and
`mock-candidate --candidate-patch ...` require all selected tests to pass. Before a new-task Agent
run, all three completed control results must match the task-spec fingerprint and the locally
resolved verifier image ID, with no LLM calls. Changing test metadata or reviewed source scope
invalidates old control evidence. The existing Gson pilot retains its legacy preparation fallback;
that compatibility path does not retroactively certify its provenance.

Maven/Maven-wrapper, Gradle and Ant adapters emit fresh JUnit XML. The host rejects missing,
skipped, malformed or duplicate test evidence and does not count console aggregate summaries.
Gradle runs offline without its daemon; build adapters require already prepared dependencies.
XML parsing disables external entities. Counts describe selected identities: a class selector can
cover multiple test cases, so these counts must not be presented as raw method counts.
The three build adapters have synthetic offline contract tests; new upstream environments have
not yet been exercised. Only the Gson path has historical real-Docker evidence, from before 1L.

Sanitized Agent input carries public task identity and the reviewed write scope, not hidden
selectors or control artifacts. Candidate collection reuses 1J limits and the selected fixed commit;
additions/deletions remain forbidden. Pipeline summary v2 adds `instanceId` and `mode` for exact
wrapper reconciliation. The default Gson scope still emits the exact seven-field legacy input so
retained v1 Agent images can read it; new tasks or changed Gson scopes emit explicit scope fields.
Non-Gson CLI execution requires explicit images.

`evaluation/public/Dockerfile.agent` and `Dockerfile.verifier-offline` are unbuilt validation
templates. They require reviewed local bases, fixed commit/tree identity and JAR/JDK checks.
They retain reviewed upstream build-file changes rather than silently demanding a clean worktree.
They do not prepare dependencies or establish provenance, and no image build/pull was performed.

### 1L and R1 validation checkpoint (2026-10-05)

| Independent batch | Evidence/result |
| --- | --- |
| Public Java regression | `<local-evidence-root>/stage1l-20261005-code/test-pass.log`, `reports-pass/`: 51 passed, no skips; earlier `test-1.log` and `test-final.log` retain the old-fixture/assertion failures |
| Python report tests | 17 passed across `test_run_trials` and `test_compare_results` |
| Actual repeated report smoke | `<local-evidence-root>/reporting-20261005-integration-003131/process-summary-1791131528.json`: 9 mock passes, three modes × three repeats of read-only locate, using the retained 1I JAR; self-comparison exits 0, not a version-improvement measurement |
| Fresh complete own-case entry | `<local-evidence-root>/stage1i-20261005-004051-492-9f7f6d56/report.json`: exit 0; newly assembled sources, 90 rows / 71 grader passes / 19 N/A; public and Docker scopes not selected |
| Wrapper reconciliation | `stage1l-20261005-code/wrapper-mapping.json`: 7 pure-function checks pass, including two public tasks, failure, missing/duplicate/unstarted rows, expected ERROR/PASS and the fresh own report |
| Final Gson-input compatibility fix | `stage1l-20261005-code/gson-compat.log`, `reports-gson-compat/`: 16 related input/pipeline tests pass after preserving the legacy seven-field payload; full own matrix was not repeated for this public-only serialization fix |

These batches are separate and must not be summed. No Docker container was created, no real
provider was called, and no installation/download, deletion, commit or push occurred in this
checkpoint. The remaining-four-task source/license/image preparation and real baseline/control
acceptance, live calibration and capability/cost evidence remain open.


### JavaParser-4538 preparation checkpoint (2026-10-05 13:02 CST)

Evidence root: `<local-evidence-root>/stage1l-javaparser-20261005`.
This separately authorized stage covers only JavaParser-4538, with a cumulative 15 GiB growth
threshold and two hours of active work (quota waits excluded). It does not authorize the other
three new tasks or any live provider. No deletion, commit or push was performed.

- Official shallow Git source is pinned to `e0eb16b8870fc05c03ab794e502dd76f97422e26`.
  Its LICENSE offers Apache-2.0 or LGPL; this local experiment records the Apache-2.0 choice.
  The official dataset API/card pins `846e647b9f33c0b51b739d005d13d85493c9af09` and declares MIT.
  Independent extraction of this row from that dataset revision remains unverified (row API timeout).
  The task files are instead bound to environment revision `6e08cbcd763c869abd7aae4bcb9e1b3991180777`;
  no separate environment license was found. `provenance/operator-review.json` explicitly records
  these gaps and acceptance for local non-score mock plumbing, not provenance certification or redistribution.
- Maven 3.9.9 was downloaded from Maven Central and checked against its official SHA-512.
  Preseeding the wrapper avoids its temporary-directory deletion path. Dependencies were prepared
  in a named container and copied separately into a clean-source image; no hidden patches enter
  either build context. Source scope is `javaparser-core/src/main/java/`; the mock marker is the
  existing `com/github/javaparser/Position.java` under that root.
- Both generic templates were actually built for this task. Tree hashing now fixes `LC_ALL=C`;
  a long-path-safe host inventory and image agree on 2,573 files / 33,795,096 logical bytes and
  tree hash `ce5cc03f752cc53d7686798177180830ad7ada76fb542be82086cd3f01e6e86a`.
  Failed Windows checkout, CRLF preparation script and first hash-check artifacts remain retained.
- The first offline baseline ran tests but returned `ERROR/NOT_EVALUATED/INFRA_ERROR`, because
  Surefire did not honor `-Dsurefire.reportsDirectory` as a user property. Console observations
  (NodeTest nested cases: 18 tests, one error; NodePositionTest: 7 passes) are diagnostic only;
  they do not replace the missing XML acceptance evidence.
- The adapter now rebuilds JavaParser's dependent core artifact with offline `install -DskipTests -am`
  after patch application, without `clean`; exports standard Surefire XML only when newer than a
  unique per-invocation marker; and includes nested JUnit classes under class selectors.
  Independent latest batch: `adapter-nested-xml.log` / `reports-nested-xml/`, 27 PASS, zero skips,
  at 13:01:59 CST. Earlier 23/26 batches are separate and must not be added to this count.
- At 13:01 CST, elevated checks found no stage processes, a stopped `com.docker.service` and no
  `dockerDesktopLinuxEngine` pipe. Docker configuration was not changed. Repaired baseline,
  gold, gold-equivalent candidate control and ReAct/Plan/Team mock trials remain **unexecuted**.
  The prepared Agent image contains an older JAR; reconcile its hash/rebuild it before Agent trials.
  Control paths in the preparation record remain empty. This task is not frozen or runtime-accepted.

Resume from `checkpoint-latest.json`; retain all failed evidence and use new work directories.
Once the existing Docker engine is available, rerun baseline, gold and candidate controls against
one resolved verifier ID and current spec fingerprint, then rebuild the Agent image with the current
JAR and execute three mock modes. Independently inspect and retain all stage containers; build
containers were retained, but a complete fresh inventory is unavailable while the engine is stopped.
Real provider calls remain zero; no public capability or cost result has been established.

#### JavaParser-4538 control acceptance (2026-10-05 14:07 CST)

The existing Docker Desktop engine was available again (server 29.6.1, storage unchanged). Using
host JAR `7572697e…ae24f` (unchanged source since the 27-PASS batch), three controls ran in new work
directories against verifier `sha256:748a775293d6a41904628c7cecc1e4a6ba62378c9dc047bc7b5b6ee585c93fa3`
and spec fingerprint `9a179c99eaafe7646855334d9d79f6268315a6b5b96a6d4f991dcd5456576dbd`:

| Control | Work dir | Verdict | NodeTest (F2P) | NodePositionTest (P2P) |
|---|---|---|---|---|
| baseline | `control-baseline-v2/` | completed / pass (expected baseline) | 18 cases, 1 error (`PostOrderIteratorTest#rootHasNoChild`) | 7/7 pass |
| gold | `control-gold-v2/` | completed / pass | 18/18 pass | 7/7 pass |
| gold-equivalent candidate | `control-candidate-v2/` (independent copy, same SHA-256 as `gold.patch`) | completed / pass | 18/18 pass | 7/7 pass |

An independent decoder (`verify_junit.py`) confirmed for each run: four fresh XML blocks from this
invocation, 25 unique test identities, no duplicates, no zero-test selector. The case counts match
the Maven console. Preseeded image reports are excluded by the per-invocation marker. All three
verifier containers are retained with `Running=false`. Result paths are bound in
`task/public-task-preparation.json`, and production `requireAgentControls` accepts them for
this verifier ID. The earlier `control-baseline/` INFRA_ERROR remains retained, not accepted.
Agent image reconciliation and the ReAct/Plan/Team mock trials are still unexecuted.

#### JavaParser-4538 Agent image and three-mode mock (2026-10-05 14:44 CST)

The first rebuilt Agent image (`agent-stage2l`, `sha256:29e38378…`, in-image JAR `7572697e…`) reached
the collector in ReAct, which rejected the run: the upstream tree contains the unchanged resource
`javaparser-symbol-solver-testing/src/test/resources/issue2489/ObjectContextDecorator .java`, and the
collector refused every path containing a space. This evidence is retained in `mock-react-stage2/`
(Agent completed, collector rejected, verifier not started). `PublicBenchmarkCandidateCollector` now
tolerates spaces in unchanged paths only; changed paths still pass the strict
`validateCandidatePath` allow-list, so a changed spaced path is rejected before patch creation. Targeted
batch `PublicBenchmarkAgentPipelineRunnerTest`: 14 PASS (13 existing + 1 new), separate from earlier
batches. The change does not touch baseline/gold/mock-candidate verifier paths, so the 14:07 controls stay
valid; the spec fingerprint and `requireAgentControls` were rechecked with the new JAR.

New host JAR `1cee648e…76ea` (`build-stage2/`); Agent image `agent-stage2l-r2`
`sha256:a86582b987ed970ec245e0f4e69400981a7e5e134841a6474f636b58d79fa463`, in-image JAR extracted and
hashed equal. Older images (`agent-stage1l` = `agent-stage1l-old-jar5ab25c28`, `agent-stage2l`) are retained.

| Mode | process/run | infrastructure/control | candidate evalVerdict |
|---|---|---|---|
| ReAct (`mock-react-stage2-r2/`) | pipeline exit 0, Agent completed, collector changed only `Position.java` | Agent `a86582b9…`, verifier `748a7752…`, spec `9a179c99…`; 3 containers Running=false, retained | **fail**: NodeTest 17/18 (`PostOrderIteratorTest#rootHasNoChild` error), NodePositionTest 7/7 |
| Plan (`mock-plan-stage2-r2/`) | same | same | **fail**, identical test identities |
| Team (`mock-team-stage2-r2/`) | same | same | **fail**, identical test identities |

Each verifier log was decoded independently (`stage2-junit-decode.json`): four fresh XML blocks, 25 unique
cases, no duplicates/zero-test selectors. The deterministic mock writes a non-solution marker, so the
failure is the expected outcome; completed pipelines are not solutions. Real provider calls 0,
`scoreEligible=false`. Evidence root: `<local-evidence-root>/stage1l-javaparser-20261005`.

#### JavaParser-4538 final verification (2026-10-05 14:50 CST)

The main conversation re-checked stage 2 independently (`stage2-main-verify.json`):
- **Test identities.** All three verifier logs decode to the same 25 identities.
- **Result fields.** `result.json` fields match the spec fingerprint, the tests hash and the verifier ID, and confirm the container stopped.
- **Candidate patches.** All three patches add only the `TAOPLAN_PUBLIC_AGENT_PLUMBING_SMOKE` marker line to `Position.java`.
- **JAR differences.** An entry-by-entry comparison of JAR `7572697e…` and JAR `1cee648e…` shows two kinds of difference:
  - the `PublicBenchmarkCandidateCollector*` classes;
  - the embedded POM, which differs only in its build directory.

  Runner, verifier and task-spec classes are byte-identical, so the 14:07 controls remain valid for the
  final JAR. The in-image JAR differs from the `7572697e…` hash in the stage-2 instruction. This
  deviation is accepted: the plan requires the latest host JAR, and that JAR is `1cee648e…` after the
  collector fix. The `7572697e…` image is also retained.
- **Containers.** All 13 stage-2 containers and the three stage-1 control containers exist with
  `Running=false`; none are running.

Update 15:11 CST: after the collector change, `PublicBenchmarkDockerIsolationTest` was rerun with
explicit Docker opt-in and the local Gson images (only inspected, never pulled):
- **Result.** 5 tests, 0 failures, 0 errors, 0 skipped, from the fresh report in `stage4-docker/build/surefire-reports/`. This is a separate batch and is not added to the 27- or 14-test batches.
- **Embedded mock E2E.** The marker candidate stayed completed/fail, as the test expects.
- **Containers.** All 8 new containers have `Running=false`, network `none`, and are retained. The exit code 137 values come from the deliberate timeout stops.

The isolation probes remain limited.

Residual gap: the provenance gaps listed in `operator-review.json` remain.

This checkpoint delivers offline evaluation-platform plumbing for one public task. It is not a solution,
real-model capability, cost result or general sandbox. The other public tasks and any live or real-model
evaluation still require separate authorization.

Note (2026-10-05): the own-case Gate A2 read-only calibration (`read-only-locate-live.json`, n=1,
3/3 pass) does not touch public tasks. No live provider was used for any public task, and the
`PublicBenchmark*` classes were not changed by it.

### Lombok-3422 preparation, controls and three-mode mock (stage 7a, 2026-10-05)

Evidence root: `<local-evidence-root>/stage1l-lombok-20261005`. Authorized by the user
for this task only, under the shared 14,400 s active-work and 30 GiB growth caps (see that
directory's `stage7a-checkpoint.json`). The user also approved projectlombok.org and
repo.eclipse.org as dependency sources in this session. No deletion or push was performed, and
real-provider calls stay at 119 (none in this stage).

- **Source and provenance.** An official shallow Git fetch pins the source to
  `dbd6ad41df78e1c1491be60ec0166ceb3bd8bb05`, under the MIT license.
  - Task files are exported as exact Git blobs from environment revision `6e08cbcd…`. The Windows
    worktree copies are CRLF, and the first offline probe failed on the CRLF `test.patch`; those
    copies are retained.
  - `tests.json` SHA-256: `ba367ff1…c1f1`.
  - `provenance/operator-review.json` records the remaining gaps: dataset-row binding, issue link
    and environment license.
- **Offline dependencies.**
  - Apache Ant 1.10.15 comes from archive.apache.org; its SHA-512 was verified.
  - The upstream `ant test.compile test.formatter.compile` ran once in a named preparation
    container (394 s; limits 2 CPU / 4 GiB). It resolved 184 modules from Maven Central and 10 from
    projectlombok.org descriptors, plus `<get>` jars from projectlombok.org. repo.eclipse.org was
    only queried; no module was resolved from it.
  - The upstream `ivy:retrieve` creates symlinks in `lib/`; the 108 symlinks were replaced by
    regular copies.
  - Only the Git-ignored `lib/`, `ivyCache/` and `build/` were added to the clean source image. No
    tracked upstream file changed. The upstream `eval.sh` edit to `tests.ant.xml` is not
    reproduced, because the adapter imports `build.xml` instead.
  - Under `--network none`, Ivy `refresh="true"` resolves from the cache, and
    `TestWithDelombok` executes 391 cases.
- **Images and scope.**
  - Verifier: `sha256:896934b2…d661` (JDK 11; tree of 3,796 files, hash `7d5a1664…0729`).
  - Scope: `src/core/lombok/`; mock marker in `src/core/lombok/core/Version.java`.
  - Spec fingerprint: `d6faa726…1d03`.
- **Adapter fix.** The first baseline (`control-baseline/`) was `INFRA_ERROR`.
  - Cause: on a Windows host, docker.exe argv quoting stripped the Ant `verify.xml` double quotes,
    so bash received a broken script.
  - Fix: `PublicBenchmarkTaskSpec` now passes that XML base64-encoded. Only the Ant branch changed.
  - The spec fingerprint is unchanged, and the Maven/Gradle scripts are unaffected.
  - Targeted batch `PublicBenchmarkTaskSpecTest` + `PublicBenchmarkRunnerTest`: 24 PASS.
  - Host and in-image JAR: `7548895d…0d78`.

| Control | Work dir | Verdict | Fresh XML (1 block) | F2P `javac-HelperInMethod.java` | P2P `javac-HelperInInitializationBlock.java` |
|---|---|---|---|---|---|
| baseline | `control-baseline-2/` | completed / pass (expected baseline) | 391 cases: 320 pass, 1 failure, 70 version-gated skips | failure | pass |
| gold | `control-gold/` | completed / pass | 391: 321 pass, 70 skips | pass | pass |
| gold-equivalent candidate | `control-candidate/` (independent copy; same SHA-256 as `gold.patch`) | completed / pass | 391: 321 pass, 70 skips | pass | pass |

The skipped cases are not selected. The independent decoder (`controls-junit-decode.json`) found no
duplicates, no missing selectors and no stale XML. Each run took about 30 s. The Agent image
`sha256:f8e4c27b…f37a` was built on JDK 17.

| Mode | process/run | infrastructure/control | candidate evalVerdict |
|---|---|---|---|
| ReAct (`mock-react/`) | pipeline exit 0; Agent completed (agent phase 290 s); collector changed only `Version.java` (appended marker line) | Agent `f8e4c27b…`, verifier `896934b2…`, spec `d6faa726…`; containers Running=false, retained | **fail**: F2P failure, P2P pass (391 cases, 1 failure) |
| Plan (`mock-plan/`) | same (agent phase 280 s); patch byte-identical to ReAct | same | **fail**, identical identities |
| Team (`mock-team-3/`, third attempt) | pipeline exit 0; Agent completed (agent phase 313 s, `--agent-timeout-seconds 600`); patch byte-identical to ReAct | same | **fail**, identical identities |

The Team mock needed three attempts:
1. `mock-team/`: the Agent finished (299 s), but the user paused the session and the host process was
   interrupted. The collector and verifier never started, so this run is incomplete.
2. `mock-team-2/`: the Agent hit the 300 s timeout, so the collector and verifier did not start.
   This was an infrastructure timeout, not a candidate verdict.
3. `mock-team-3/`: the Agent timeout was raised to 600 s, and the run completed.

Both incomplete attempts are retained. For this task the agent phase takes 280–313 s, close to the
300 s limit, mostly for copying the 3,796-file workspace. The collector emits whole-file hunks, as for
JavaParser, and the only content change is the appended marker comment. Decoded results:
`mocks-junit-decode-react-plan.json` and `mocks-junit-decode-team-3.json`.

All 22 stage-7a containers are retained with `Running=false` (`container-audit-stage7a.json`).
Verifier, Agent, collector and probe containers ran with network `none`; preparation and JAR-extraction
containers used `bridge`. Resource use was measured only as elapsed time under 2 CPU / 4 GiB limits;
actual CPU and memory were not sampled. D: free space was 79.67 GB at stage start and 75.78 GB at the
end (about 3.9 GB of growth, including images).

These runs are non-score plumbing. The marker patch is expected to fail, and a completed pipeline is
not a solution. No public capability, cost or general-sandbox claim follows from them.

### RxJava-7597 preparation, controls and three-mode mock (stage 7b, 2026-10-05)

Evidence root: `<local-evidence-root>/stage1l-rxjava-20261005`. Authorized by the user
for this task only, under the shared active-work cap (raised to 28,800 s) and the 30 GiB growth cap
(see that directory's `stage7b-checkpoint.json`). In this session the user also approved the Gradle
Plugin Portal (plugins.gradle.org) as a dependency source for the one-time preparation container.
No deletion of retained evidence, containers or images and no push was performed; real-provider
calls stay at 119 (none in this stage).

- **Source and provenance.** An official shallow Git fetch pins the source to
  `13a8d83656940dce0c18e8e0a2a17ac157dd1ddb`, under Apache-2.0.
  - The repository's `.gitattributes` (`* text=auto`) made the first Windows checkout CRLF. A second
    official fetch with `core.eol=lf` is used; the CRLF checkout is retained, unused. Host and image
    agree on 1,959 files and tree hash `74eec944…1397`.
  - Task files are exact Git blobs from environment revision `6e08cbcd…`; the CRLF worktree copies
    (whose `tests.json` differs byte-wise) are retained. `tests.json` SHA-256: `5dc6dce1…6fbb4`.
  - `provenance/operator-review.json` records the remaining gaps: dataset-row binding, issue link,
    environment license and unlogged redirect targets behind the plugin portal.
- **Offline dependencies.**
  - Gradle 7.6.2 comes from services.gradle.org (served via a GitHub release asset); its SHA-256
    matches the official checksum, as does the tracked `gradle-wrapper.jar`. The zip is pre-placed in
    the wrapper's distribution directory under `GRADLE_USER_HOME=/opt/gradle-home`, so the wrapper
    never downloads.
  - Four of the six build plugins publish markers only on the Gradle Plugin Portal, so `test` cannot
    even be configured from Maven Central alone.
  - The upstream `./gradlew --no-daemon test --tests …ObservableSwitchTest` ran once on the clean
    source in a named preparation container (186 s; limits 2 CPU / 4 GiB / 512 PIDs). It requested
    204 URLs from plugins.gradle.org and 58 from repo.maven.apache.org and cached 241 module files.
  - Only `/opt/gradle-home` was copied into the task image; `/testbed` is the pristine source. No
    tracked file changed. The environment's `build.gradle` testLogging edit is not reproduced, because
    the adapter reads fresh JUnit XML through its own init script.
- **Images and scope.**
  - Verifier: `sha256:43fc0710…66c3` (JDK 11). Agent: `sha256:22d7b9f2…6ec0` (JDK 17).
  - Scope: `src/main/java/io/reactivex/rxjava3/`; mock marker in
    `src/main/java/io/reactivex/rxjava3/core/BackpressureOverflowStrategy.java`.
  - Spec fingerprint: `4b31b939…2281`.
- **Runner fix.** The first baseline (`control-baseline/`) ended `ERROR/NOT_EVALUATED`: offline
  compilation succeeded, but the forked Gradle test executor failed with `pthread_create failed (EAGAIN)`
  under the verifier's fixed `--pids-limit 256`. Post-fix runs peak at 290–294 sampled PIDs.
  - Fix: `PublicBenchmarkRunner` gives Gradle verifiers 512 PIDs; Maven and Ant keep 256, so the
    other tasks' verifier commands are unchanged. The spec fingerprint is unaffected.
  - Targeted batch `PublicBenchmarkRunnerTest` (16, one new) + `PublicBenchmarkTaskSpecTest` (9): 25 PASS.
  - Host and in-image JAR: `ea8da482…30a0`.

| Control | Work dir | Verdict | Fresh XML (1 block) | F2P `innerOnSubscribeOuterCancelRace` | 56 P2P |
|---|---|---|---|---|---|
| baseline | `control-baseline-2/` | completed / pass (expected baseline) | 58 cases: 56 pass, 1 failure, 1 unselected skip | failure | all pass |
| gold | `control-gold/` | completed / pass | 58: 57 pass, 1 unselected skip | pass | all pass |
| gold-equivalent candidate | `control-candidate/` (independent copy; same SHA-256 as `gold.patch`) | completed / pass | 58: 57 pass, 1 skip | pass | all pass |

The unselected skip is `announce`, inherited from `RxJavaTest`. The independent decoder
(`controls-junit-decode.json`) found no duplicates, no missing selectors and no stale XML. Production
`requireAgentControls` accepts the bound results for this verifier ID. Each control took 84–96 s
(peak about 1.4 GiB in the 4 GiB container).

**F2P stability.** The selector is named a race test, but its body is single-threaded. Two extra
baselines and two extra golds ran in new directories (`stability-*`, `stability-junit-decode.json`),
each recorded separately. All three post-fix baselines failed only F2P with all 56 P2P passing; all
three golds and the candidate passed all 57. This is n=3 per mode with no inconsistency, not a proof
of stability, and no passing run was selected from a set.

| Mode | process/run | infrastructure/control | candidate evalVerdict |
|---|---|---|---|
| ReAct (`mock-react/`) | pipeline exit 0 (348 s); Agent completed (container 220 s); collector changed only `BackpressureOverflowStrategy.java` (appended marker line) | Agent `22d7b9f2…`, verifier `43fc0710…`, spec `4b31b939…`; containers Running=false, retained | **fail**: F2P failure, 56 P2P pass (58 cases) |
| Plan (`mock-plan/`) | same (310 s; Agent 204 s); patch byte-identical to ReAct | same | **fail**, identical identities |
| Team (`mock-team/`) | same (296 s; Agent 200 s); patch byte-identical to ReAct | same | **fail**, identical identities |

All three ran on the first attempt with `--agent-timeout-seconds 600`; no Agent timeout occurred, and
the Agent phase stayed below the 300 s default. Real provider calls 0, `scoreEligible=false`. The
collector emits a whole-file hunk whose only content change is the appended marker comment. Decoded
results: `mocks-junit-decode.json`.

All 21 stage-7b containers are retained with `Running=false` (`container-audit-stage7b.json`), including
the failed first preparation container (Git Bash rewrote `/prepare.sh` into a Windows path; exit 127,
nothing ran) and the pre-fix baseline verifier. Verifier, Agent, collector, tree and JAR-extraction
containers ran with network `none`; the two preparation containers used `bridge`. Resource figures come
from 8 s `docker stats` samples under 2 CPU / 4 GiB limits: about 200% CPU and ≤1.4 GiB during Gradle
verification, Agent containers ≤75 MiB. D: free space went from 75.78 GB at stage start to 67.41 GB (8.37 GB). Only about 2.8 GB of that is
visible: the evidence directory (0.67 GB), retained container layers (about 1.15 GB) and new image
layers (about 1 GB). The rest is unattributed, most likely Docker Desktop virtual-disk growth (not
verified). Cumulative growth since the reference point is 24.79 GB (23.08 GiB of the 30 GiB cap).

These runs are non-score plumbing. The marker patch is expected to fail, and a completed pipeline is
not a solution. No public capability, cost or general-sandbox claim follows from them.

### Druid-13704 preparation, controls and three-mode mock (stage 7c, 2026-10-05)

Evidence root: `<local-evidence-root>/stage1l-druid-20261005`. The user authorized this task
under the shared active-work cap (28,800 s) and a growth cap raised to 45 GiB.
- In the stage session the user also approved two items:
  - repository.mulesoft.org, for `org.hyperic` (sigar) artifacts only, in the preparation container;
  - a Java-only subset of `gold.patch` as the gold-equivalent candidate. The documentation hunk is
    omitted because candidate patches may only touch Java production paths.
- The stage sub-conversation paused once at the user's request and later stopped at its usage limit.
  Its queued Plan/Team mocks finished unattended. The main conversation then independently decoded the
  results, audited the containers and wrote this section.
- No repository code changed in this stage. Real-provider calls stay at 119 (none in this stage).
- No deletion or push was performed.

- **Source.**
  - An official shallow fetch pins the source to `51dfde02840017092486fb75be2b16566aff6a19`, under
    Apache-2.0.
  - The tree has 9,757 files. The two upstream symlinks are regular placeholder files.
  - The reviewed environment edit bumps `pom.xml` from 1.5-SNAPSHOT to 1.5.
  - Task files are exact LF Git blobs from environment revision `6e08cbcd…`. `tests.json` SHA-256:
    `d2ad86ef…483e`.
- **Dependencies.**
  - Preparation container: bridge network, 2 CPU, 4 GiB, 256 PIDs, 448 s.
  - It ran `install -pl processing -am` (327 s), then an online test and an adapter-shaped offline
    test, both passing.
  - It requested 1,566 URLs from Maven Central and 4 from mulesoft (`org/hyperic` only). Peak usage:
    2.32 GiB, 90 PIDs.
- **Images.**
  - Verifier: `sha256:01e34ccb…8738`. Agent: `sha256:40d79442…c548`.
  - Host and in-image JAR: `8d7f7623…4401`, built from unmodified HEAD `3fd8981`.
  - Spec fingerprint: `1b529a9f…60be`.
  - Scope: `processing/src/main/java/`. Mock marker: `PostAggregatorIds.java`.

| Control | Work dir | Verdict | Fresh XML | F2P `ArithmeticPostAggregatorTest#testPow` | P2P `testDiv`, `testQuotient` |
|---|---|---|---|---|---|
| baseline | `control-baseline/` | completed / pass (expected baseline) | 3 blocks, 3 cases | error (`Unknown operation[pow]`) | pass |
| gold | `control-gold/` | completed / pass | 3 blocks, 3 cases | pass | pass |
| gold-equivalent candidate | `control-candidate/` (Java-only gold subset) | completed / pass | 3 blocks, 3 cases | pass | pass |

Each selector runs as its own Maven invocation, which is why every run has three single-case XML blocks.
- The main conversation's decoder (`main-verify-7c.json`) found no duplicates, missing selectors or
  stale XML.
- Each control took 214–252 s, with a peak of about 1.6 GiB.
- `requireAgentControls` accepts the bound results for this verifier ID.

| Mode | process/run | infrastructure/control | candidate evalVerdict |
|---|---|---|---|
| ReAct (`mock-react/`) | pipeline exit 0 (1,450 s); Agent completed in 1,139 s (timeout 1,500 s); collector changed only `PostAggregatorIds.java` (marker line) | Agent `40d79442…`, verifier `01e34ccb…`, spec `1b529a9f…`; containers Running=false, retained | **fail**: testPow error, P2P pass |
| Plan (`mock-plan/`) | pipeline exit 0 (1,290 s); Agent 1,021 s (timeout 2,400 s) | same | **fail**, identical identities |
| Team (`mock-team/`) | pipeline exit 0 (1,240 s); Agent 987 s (timeout 2,400 s) | same | **fail**, identical identities |

- **Agent timeout.** Druid's Agent phase takes about 1,000–1,150 s, because the 9.8k-file tree is copied
  over the Windows bind mount. Use `--agent-timeout-seconds 2400`; ReAct ran at 1,500 s, close to the
  limit.
- **Collector.** It handled 19,514 files and 205 MB, within its 25,000-file and 512 MiB limits.
- **Containers.** All 17 stage-7c containers are retained with `Running=false`
  (`container-audit-stage7c.json`). The preparation container used `bridge`; all others used `none`.
- **Disk.** Measured stage growth is about 5.4 GB: 3.60 GB before the pause and 1.78 GB after the
  resume. D: free space rose by about 12 GB while the stage was paused because of host-side changes,
  so the cumulative "growth since reference" figure is no longer a reliable measure.

These runs are non-score plumbing. The marker patch is expected to fail, and a completed pipeline is
not a solution. No public capability, cost or general-sandbox claim follows from them.

### Stage 8 configuration and final offline regression (2026-10-06)

All four added tasks have the offline control and three-mode mock evidence recorded above.
This stage changes host timeout selection only: the unified entry defaults to 300 s for
Gson/JavaParser (compatibility), 600 s for Lombok/RxJava and 2400 s for Druid. A positive integer
manifest `agentTimeoutSeconds` overrides that value; direct Java uses its existing 600 s default
except Druid at 2400 s and accepts `--agent-timeout-seconds`. Existing AgentRunner validation still
caps Agent timeouts at 24 hours. Verifier timeouts are unchanged. Windows PowerShell 5.1 manifest
array unwrapping was also corrected after a retained configuration-check failure.

Evidence root: `<local-evidence-root>/stage1l-stage8-20261006`.

| Independent batch | Result and evidence |
| --- | --- |
| All existing PublicBenchmark Java tests, one offline run | 8 XML suites, 61 testcase records: 56 PASS, 5 default Docker skips, 0 failures/errors; `xml-verification.json`, `build/surefire-reports/`, `public-regression.log` |
| Final PowerShell 7 configuration checks | 22 PASS; `wrapper-checks-v2.json` |
| Final Windows PowerShell 5.1 configuration checks | 22 PASS; `wrapper-checks-ps51-v2.json`; defaults, overrides, invalid values/fields, duplicate IDs, two-task array and actual Java-argument forwarding |
| Earlier configuration checks, retained separately | Initial PowerShell 7 20 PASS; PowerShell 5.1 `-File` execution-policy rejection and then manifest-array failure retained in their original logs |

No matrix, real Docker acceptance or live trial was run here. Process/regression execution completed;
historical controls remain PASS under their stated expectations; historical mock candidates remain
FAIL, not solved tasks. This change does not alter selectors, spec fingerprints, verifier commands or
historical evidence. Historical images/JARs were not rebuilt and remain bound to their recorded
versions; they do not claim to include this new host configuration. No historical acceptance is
invalidated by timeout selection alone. New containers: 0. Historical current container state was
not reconfirmed; previous stopped-state assertions apply to the original audits only.

The stage-5 time reconciliation reads immutable process reports: 236.402 s of actual trial time
fell outside the recorded active windows, now charged as 237 s. Attempt 5 was already inside an
active window and is not added twice. Runner setup time outside measured trials remains unknown;
historical margins are retained. See `budget-audit.json` and the stage-8 checkpoint for cumulative
time including this stage and the separately charged 180 s main-chat handoff. Host free-space
changes cannot establish cumulative evaluation disk growth.

Audit scopes are explicit: stage 8 has zero deletions and no commit/push; the full round includes
three approved live-log deletions, the 7b self-reported unconfirmed stats deletion, and known pushes
through `9a2e1c7`. Real provider usage remains 119 calls (110 successful + 9 HTTP 401), 284,616 tokens;
cost is unknown. No original results were rewritten.

Provenance gaps remain. The JavaParser class-selector matcher can accept partial method coverage;
fixing this grading-integrity gap is reserved for stage 9. Stage 8 neither implements that fix nor
starts the next stage, and makes no capability, billing, or general sandbox claim.

## Stage 9: frozen class test identities (2026-10-06)

`PublicBenchmarkTaskSpec` freezes exact fully qualified identities from commit
`e0eb16b8870fc05c03ab794e502dd76f97422e26` and the reviewed 4538 `test.patch`:
12 direct NodeTest methods, 3 PreOrderIteratorTest methods, 3 PostOrderIteratorTest methods and
7 NodePositionTest methods. Local Git blobs match the source files byte-for-byte, and
`git apply --check` accepts the retained patch. The independent read-only review derives the
25-method expectation from those hash-pinned source annotations and patch additions, never from
candidate XML. Source proof and hashes are in `stage1l-stage9-20261006/source-identity-review.json`
and `trusted-input-hashes.json`; upstream/dataset provenance gaps remain.

Class coverage must equal the frozen set. A missing method or nested class, duplicate identity,
skip, wrong package, substituted method, unknown nested class or unrelated identity makes grading
incomplete. A class selector without a trusted inventory also fails closed. Short and fully qualified
NodeTest/NodePositionTest class selectors are covered; exact method selectors retain their behavior.
Runner reports incomplete coverage as ERROR / NOT_EVALUATED / INFRA_ERROR. Existing metrics count
selectors (2), while independently decoded XML counts methods (25); these are different units.

Validation batches are independent:

- Before the fix: the two-real-method counterexample fails its completeness assertion, proving
  the old false-positive gap (`red-regression.log`, original XML in `red-reports/`).
- Final public regression: 8 classes, 67 tests = 62 PASS + 5 default Docker SKIP, zero failures/errors;
  raw XML identities/counts/hashes are independently checked. The first 67-test run had one newly
  written negative-test construction error (replacement attempted on encoded text); its log/XML
  are preserved in `first-regression*`, and corrected final coverage is above.
- Six retained JavaParser logs each contain all 25 identities with no duplicates/skips/unknowns.
  Baseline and the three marker mocks have NodeTest 17 pass/1 failure and NodePositionTest 7 pass;
  gold and gold-equivalent controls have 18+7 pass. Current production grader replay retains those
  results using explicitly inferred command exit codes. Historical JSON does not independently
  record the verifier exit code; replay is not fresh runtime acceptance.
- Read-only entry checks: 8 PASS plus XML/JSON input mode validation. SHA-256 before/after matches
  for 32 historical input/result/preparation/legacy-script files. No legacy writer was executed.

JavaParser's fingerprint changes from `9a179c99eaafe7646855334d9d79f6268315a6b5b96a6d4f991dcd5456576dbd`
to `239770c88db58b0d10d2d868b55646bd56f605a41abad50ecaf682c7b840da6b`.
`requireAgentControls` rejects the old binding; historical preparation and acceptance JSON are
unchanged and have not been relabeled PASS. Lombok/RxJava/Druid fingerprints and control gates
remain accepted; Gson method selectors do not receive the class-contract fingerprint addition.
The 30-case own matrix is unchanged. Known identities claimed in fabricated XML cannot prove
authentic execution; image/operator trust and existing fresh-report collection remain prerequisites.

Evidence root: `<local-evidence-root>/stage1l-stage9-20261006`.
`review_evidence_readonly.py` defaults to reading six retained JavaParser runs, decoding XML in
memory and printing JSON to stdout; `--log`, `--xml` and `--json` accept explicit evidence inputs.
It has no output-file option or historical-write API. See the quickstart for invocation.

This stage adds no Docker containers or live calls, builds no replacement JAR/images, and does
not commit, push or delete. Historical container status is currently unknown. The root checkpoint
was saved byte-for-byte before maintenance. Real usage remains 119 calls / 284,616 tokens, cost unknown.

Next required acceptance is limited to three fresh JavaParser baseline/gold/gold-equivalent verifier
controls in new D-drive directories using the new host grader and the inspected historical verifier
ID; retain all three containers, independently decode 25 identities and bind a new preparation copy.
Historical commands took 88.04/94.04/88.04 s (270.12 s combined); allow roughly 600–900 s including
build and audit, and provisionally at most 1 GiB of D-drive growth (estimate, not a Docker hard cap).
Provider calls would be zero. Agent image rebuilding and three-mode trials are a separate later scope.
No Docker acceptance runs here: report that scope/budget to the main conversation before approval.

### Stage 9 control follow-up: engine approval block (2026-10-06)

The main conversation clarified that the original JavaParser necessary-fix, three-control and
existing-engine recovery authorization remains valid. The earlier pending-authorization wording
was a request for main-chat scope/budget assessment, not a revocation of that original authorization.
The assessed continuation has no download, image pull, live call, deletion or Agent trial scope.

Both ordinary and elevated read-only checks found no engine pipe; `com.docker.service` was Stopped
and no Desktop/backend process was observed. Starting the installed
`<existing-D-drive-Docker-Desktop-executable>` was rejected before execution by automatic approval review.
Its stated reason was that starting a persistent Docker service needs explicit approval for this
startup under trusted user instructions. No alternative startup or workaround was attempted.

Unaffected work completed: offline host JAR built at
`stage1l-stage9-20261006/build-controls/tao-plan-agent-1.0-SNAPSHOT.jar`, SHA-256
`1a7042321221efe1a195a595783a00b176475ee3ee26375f57332d04482c0550` (32,889,642 bytes).
Frozen-grader class entries match the new compilation; the new JAR's offline replay confirms the
new fingerprint and old-binding rejection. No production source changed and the full tests were
not repeated. Images remain unchanged; the prior no-packaged-JAR statement describes the initial
offline phase, before this follow-up build.

`control-task-stage9/` copies task.yaml/tests.json/test.patch/gold.patch byte-for-byte into a new
D-drive task. Its preparation is deliberately unbound; `candidate-control-stage9/candidate.patch`
is an independent byte-identical gold copy. Old task/preparation hashes are unchanged. New
baseline/gold/candidate directories exist but have no control results. Zero controls or containers
started, so no fresh image inspection, runtime XML or new acceptance is claimed.
See `control-preparation-and-blocker.json` and `stage9-control-handoff.md` for the concrete blocker,
JAR/input hashes and continued budget. The original-time/provenance/disk uncertainties remain.

### Stage 9 fresh control acceptance (2026-10-06)

The operator subsequently explicitly approved starting the existing D-drive Desktop
startup and three controls. The same startup action passed approval; no workaround, storage change,
installation or image pull occurred. This supersedes the earlier engine-blocked checkpoint.
`docker-start-confirmation.json` retains that confirmation and `control-verifier-image-identity.json`
records the inspected verifier `sha256:748a775293d6a41904628c7cecc1e4a6ba62378c9dc047bc7b5b6ee585c93fa3`.
The new host JAR is `1a7042321221efe1a195a595783a00b176475ee3ee26375f57332d04482c0550`.

Three controls ran serially in new directories with `--pull=never`, network isolation and a
240 s verifier timeout (historical commands were about 90 s). Independent raw XML review:

| New directory | Run/control | Exact identities | Method outcomes | Elapsed seconds |
| --- | --- | ---: | --- | ---: |
| `control-baseline-stage9` | completed / PASS | 25 | NodeTest 17 pass/1 expected failure; NodePositionTest 7 pass | 88.035 |
| `control-gold-stage9` | completed / PASS | 25 | NodeTest 18 pass; NodePositionTest 7 pass | 86.033 |
| `control-candidate-stage9` | completed / PASS | 25 | NodeTest 18 pass; NodePositionTest 7 pass | 86.031 |

Each control has no missing, duplicate, skipped or unknown identity. These are three independent
controls, not an added 75-case evaluation task or a solution result. Surefire XML lacks a suite
timestamp attribute; independent review reads stopped-container `docker cp` tar streams in memory,
matches exact XML SHA-256 to the exported log blocks, and compares file mtimes with both command
markers and the container window. The recorded container command retains native `-nt` fresh checks;
tar metadata has second precision. Two initial review-script failures (missing timestamp and Windows
argv quote matching) are preserved; they occurred before binding and did not cause control reruns.

Only `control-task-stage9/public-task-preparation.json` is bound to the new fingerprint and the
three new results. `new-control-gate.json` confirms acceptance using the new JAR; old preparation
still fails with its preserved old fingerprint. `new-controls-independent-review.json` retains
raw log/result/XML hashes, method identities and freshness evidence. `control-new-container-audit.json`
independently confirms all three new containers Running=false and retained.

The three commands total 260.099 s. Host free-space delta during controls was 2,733,170,688 bytes,
above the provisional 1 GiB estimate; the baseline write layer was only 37,568,512 bytes and the
gap cannot be independently attributed to evaluation. Keep the 45 GiB whole-round ceiling and
disk-growth uncertainty; do not report host delta as proven task growth. No production source change
or repeated full regression, Agent image rebuild, new Agent/mock trial, live call, deletion, commit
or push occurred. Historical containers outside these three were not re-audited. Stage 9 completes
and stops; budget and final artifact hashes are in `stage9-control-checkpoint.json`.

## Stage 10 local source and freeze audit (2026-10-07)

Evidence: `<local-evidence-root>/stage1l-stage10-20261006/` (`audit-manifest-final.json`,
`audit-check-summary-final.json`, `input-integrity-before-maintenance.json`). This local read-only audit
adds no evaluation, build, Docker call or provider call. It pins the recorded offline scope; it does
not certify official origins or freeze five score-eligible tasks. Historical dated evidence is retained.

| Task | Local identity that can be retained/frozen | Origin evidence checked locally | Remaining gap / disposition |
| --- | --- | --- | --- |
| Gson-2479 | `4dfae77…`; three method selectors and task hashes; 1J verifier `9de316ef…`, Agent `c5686d8f…`; retained gold/candidate controls and ReAct marker mock | Collector source/tree identity and Apache-2.0 texts; current-environment comparison is exact for gold/description and line-ending equivalent for other task files | Legacy fallback has no independent baseline or spec/image-bound three-control preparation. Historical controls predate 1J identities; in-image JAR/custody/dataset row binding incomplete. Earlier mode smokes are separate cohorts. Mock only, not scoring |
| JavaParser-4538 | `e0eb16b…`; critical task hashes; source root `javaparser-core/src/main/java/`; 25 exact methods; spec `239770c8…`, verifier `748a7752…`, fresh three controls with host JAR `1a704232…` | Retained official fetch and dual license (Apache-2.0 choice); local environment blobs; fixed dataset card; exact new-control XML identities | Dataset row/issue/environment license and publisher authentication incomplete. Description differs only by line endings. Historical mock/Agent JAR `1cee648e…` uses old spec `9a179c99…`; no new mock cohort. Non-score |
| Lombok-3422 | `dbd6ad41…`; task hashes, scope `src/core/lombok/`, spec `d6faa726…`; verifier `896934b2…`, Agent `f8e4c27b…`, JAR `7548895d…`; three controls and final three-mode mock | Local fixed environment blobs, source HEAD/MIT license, retained Ant/Ivy origin and material hash records | 391 XML cases include 70 unselected skips; two selected identities satisfy controls. Historical `decode_lombok.py` hash is stale; build/JAR hashes match and audit independently decodes XML. Dataset row/issue/environment license and publisher authentication incomplete. Non-score |
| RxJava-7597 | `13a8d836…`; task hashes, scope `src/main/java/io/reactivex/rxjava3/`, spec `4b31b939…`; verifier `43fc0710…`, Agent `22d7b9f2…`, JAR `ea8da482…`; controls and three-mode mock | Local fixed blobs, source HEAD, Apache-2.0 license text; retained Gradle/wrapper/cache material records | License copy differs from pinned source only by CRLF/LF. 58 XML methods include one unselected skip; 57 selected identities satisfy controls. Portal redirect custody, dataset row/issue/environment license and publisher authentication incomplete. Non-score |
| Druid-13704 | `51dfde02…` plus reviewed POM resource-bundle edit/two symlink placeholders; scope `processing/src/main/java/`, spec `1b529a9f…`; verifier `01e34ccb…`, Agent `40d79442…`, JAR `8d7f7623…`; three controls/three-mode mock | Local fixed blobs, source HEAD/Apache-2.0 license, retained Maven material and restricted `org.hyperic` dependency origin records | Candidate control is approved Java-only gold subset; full gold includes documentation. Dataset row/issue/environment license and publisher authentication incomplete. Non-score |

All four added tasks' selected control identities match expected F2P/P2P behavior. Baseline PASS means
expected failure, and marker mock candidates remain FAIL. Local IDs and hashes are reproducibility
identities, not registry signatures or provenance certification. Dataset revision `846e647b…` and
MIT card are recorded, but independent extraction/binding of the five dataset rows remains unverified.
Environment revision `6e08cbcd…` is a local Git-object binding, with no separate license found.
Complete hidden history/cache/layer and general sandbox evidence remains outside the accepted scope.
The 289 original checks retain two exact-byte differences; two separate line-ending equivalence
checks explain them. All 216 observed inputs were unchanged before authorized root progress maintenance.
No tests were run for this documentation-only stage. No public capability or cost conclusion follows.

## SDD 005 Gson fresh three-control binding (2026-11-30)

Evidence root: `<local-evidence-root>/stage1l-gson-controls-20261130` (`independent-control-audit.json`
`d0468821433958350215162c8a6bdc0041a0e9a2f05b941bda73d480338fa39b`).

`PublicBenchmarkTaskSpec.requireAgentControls` now limits the Gson legacy bypass strictly to the
unprepared `pilot()` fallback (`testsSha256 = "legacy-pilot-selectors"`), so any prepared Gson copy
carrying `public-task-preparation.json` fails closed until all three controls are bound. Offline
regression across all 16 `PublicBenchmark*Test` classes accounted for 196 tests (188 passed, 8 skipped:
6 default Docker cases and 2 Windows symbolic-link permission cases, 0 failures or errors). The packaged host JAR is `e0d817aab6581f0f2f054ceb60fcc20ece88079ce270ab614756bdbcff0b30ea`.

In the separate task copy `stage1l-gson-controls-20261130/task` (the original `pilot` directory is
untouched), `public-task-preparation.json` pins `productionRoots: ["gson/src/main/java/"]`,
`smokeSource: "gson/src/main/java/com/google/gson/GsonBuilder.java"`, `testsSha256`
`9f8877f8591de0828f1501d82075166daad0832ba81d6a86d172287b895fcc2d`, and `specFingerprint`
`3e2db14685573dd36ad6538fdb5900c52fa2cce7397a222469afaabb2439beda`. Against the inspected local
verifier `sha256:9de316ef641840a14543303d099f31f4e5be9d46aa774dc2f0c67aebf6bfa815` (`--pull=never`,
`--network none`, zero provider calls):

| Control mode | Trial ID | Outcome | Decoded JUnit XML identities (3 methods) | Container (`Running=false`, retained) |
| --- | --- | --- | --- | --- |
| `baseline` | `google__gson-2479-baseline-20261130-115212-610` | `completed / pass` | `testModificationAfterCreate` pass; 2 F2P methods fail as expected | `taoplan-public-verifier-dd91d690b4c140b693a3a06a3950514f` |
| `gold` | `google__gson-2479-gold-20261130-115332-810` | `completed / pass` | 3/3 methods pass | `taoplan-public-verifier-f59de8e551e54e439df480dc602f9110` |
| `mock-candidate` | `google__gson-2479-mock-candidate-20261130-115554-852` | `completed / pass` | 3/3 methods pass (Java-only `GsonBuilder.java` subset `986950ea…`; full `gold.patch` with `UserGuide.md` was rejected pre-container with 0 containers started) | `taoplan-public-verifier-d609a1b7513b469eabbaf6a2d3904476` |

After binding the three result paths, production `PublicBenchmarkTaskSpec.load(...).requireAgentControls(...)`
accepted the prepared Gson task copy. Historical Agent images, mock cohorts, provenance gaps and
`scoreEligible=false` boundaries remain unchanged.
