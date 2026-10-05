# Offline evaluation entry (1I)

From Windows PowerShell 5.1+ / PowerShell 7, select one or more scopes explicitly:

```powershell
.\evaluation\runner\run_offline_evaluation.ps1 -OwnCases
.\evaluation\runner\run_offline_evaluation.ps1 -PublicMock
.\evaluation\runner\run_offline_evaluation.ps1 -DockerAcceptance
# Separate scopes in one report:
.\evaluation\runner\run_offline_evaluation.ps1 -OwnCases -PublicMock -DockerAcceptance
```

No selection is an error. `-Backend offline` is the default and only accepted backend.
There is no live/provider/key option. Java defaults to the existing local
`D:\Java\jdk-17.0.20.1+1`; override with `-JavaHome <existing-D-drive-JDK-directory>`
(Java 17+). `mvn.cmd`, `python.exe` (own cases) and `docker` (public/Docker scopes) must
already be available. Missing dependencies/images fail closed; nothing is installed/downloaded.

The own-case read-only live calibration (Gate A2) is not part of this wrapper. It runs `run_trials.py
--backend live --confirm-live-readonly` on `read-only-locate-live.json` only (`2b-gate-a2-r3`; live
tools `read_file`, `list_dir`, `glob_files`; `glm` accepts `--base-url`). Its single 2026-10-05 run
(3/3 pass, n=1) is not a capability or cost result; see README. The frozen 30-case `-OwnCases` list
excludes `*-live.json`, so mock matrix results are unaffected.

## Paths and assembly

Each invocation creates a fresh
`D:\codextest\taoplan-eval-work\stage1i-<timestamp>-<unique-suffix>`.
Maven cache is fixed at `D:\codextest\taoplan-eval-work\m2`.
The checkout and JDK must be on D:; existing path ancestors cannot be junctions/symlinks.
There is no output/cache override that can route writes to C:.

The entry derives `offline-pom.xml` from the current repository POM inside the new output
directory: absolute source/resource paths, D-drive build output, compiler plugin 3.15.0
(must be cached), and explicit D-drive Surefire settings.
`mvn -o package -Dmaven.test.skip=true` assembles current sources. Docker acceptance compiles
only the existing `PublicBenchmarkDockerIsolationTest` and selects it explicitly. Repository
`pom.xml` and historical 1H POM/artifacts remain unchanged. This does not run the full unit suite.

`TEMP`, `TMP`, JVM `java.io.tmpdir`/`user.home`, Maven options, Surefire `argLine` and Python
cache prefix point into the new D-drive directory; Python bytecode writing is disabled.
JUnit temp cleanup is `NEVER`. Environment changes are restored on return. No `clean`, Docker
build/pull/removal or cleanup is performed; artifacts and stopped containers remain for audit.
Cleanup requires separate confirmation. Docker's preconfigured engine storage is not relocated
by this entry and must already satisfy the operator's D-drive storage policy.

## Selected scopes

| Option | Existing implementation | Scope |
| --- | --- | --- |
| `-OwnCases` | `run_trials.py`, `EvalMain` | Frozen CI explicit 30-case list, one repeat in ReAct/Plan/Team: 90 records, 71 applicable, 19 N/A; mock backend; 180-second outer trial timeout |
| `-PublicMock` | `PublicBenchmarkMain --mode agent-pipeline-mock` | Defaults to one ReAct Gson marker; 1L adds explicit task/image mappings and selected modes; 300-second Agent/verifier timeouts |
| `-DockerAcceptance` | `PublicBenchmarkDockerIsolationTest` | Explicit real-Docker opt-in: three timeout checks, limited isolation probe and its own mock E2E; five tests expected, zero skips |

The default task directory is
`D:\codextest\taoplan-eval-work\pilot\google__gson-2479-archive-fallback`.
Docker scopes inspect these existing images before running; never build or pull:

- `taoplan-eval/sweb-gson-2479:pilot-offline`
- `taoplan-eval/sweb-gson-2479:agent-java17-stage1g-20261004`

Existing runners retain `--network none`, unique container names and stop/inspect behavior.
Only their own containers are stopped. Docker acceptance supplies synthetic
`STAGE1H_HOST_SENTINEL=synthetic-host-only` and fresh D-drive output/task properties.
Selecting both Docker scopes runs two distinct mock E2Es: standalone public candidate and
the E2E assertion inside acceptance. Do not add their counts together.

## Read the report

`report.md` shows a table; `report.json` carries structured rows/details and source evidence
paths. Original Python summaries, trial artifacts, pipeline/verifier JSON, logs and Surefire
XML remain the evidence sources. The wrapper does not duplicate graders.

| Field | Meaning |
| --- | --- |
| `processStatus` / `exitCode` | Program completion, error, not started or not selected; trial timeout/N/A preserved |
| `runStatus` | Original execution classification; missing evidence is `unknown` |
| `evalVerdict` | Candidate `pass`, `fail`, `not_evaluated` or `unknown` |
| `acceptanceResult` | Separate infrastructure assertion, never a candidate score |

The public marker intentionally reports `completed` / `fail`: 3 tests executed, 1 passed,
2 failed. Its upstream Java process may exit 0. It remains mock, `realProviderCalls=0`,
`scoreEligible=false`. The Docker test asserting this exact failure can **pass**: it validates
pipeline behavior, not solving Gson. Docker candidate observations stay separate and do not
turn successful infrastructure acceptance into failed acceptance. Own-case expected budget
stops/Reviewer rejection may have non-success run status with grader `pass`; preserve both.

Wrapper exits:

- **0:** requested own-case grading / infrastructure acceptance passed; not proof of a public solution.
- **1:** a standalone candidate grader returned `fail` with usable completed evidence.
- **2:** infrastructure failure, incomplete/missing evidence, unstarted applicable work, timeout,
  skipped Docker acceptance or unknown outcome.

Unselected scopes are explicit `not_selected` rows. N/A modes, unstarted trials, skipped tests
and unknown results remain visible and are not candidate passes. Read the own runner summary
for its pass/fail denominator and excluded counts; never use all 90 records as that denominator.
If a runner fails before producing a summary, its stage is failed/unknown; no trial outcomes
are invented. Docker embedded candidate rows are observations, not additional standalone trials.

## Boundaries

This is an offline entry/reporting layer, not a new sandbox or live benchmark. Trusted image
provenance, readable Git history, limited probes and only one runtime-accepted public task remain boundaries.
Stage 1J now pins locally inspected image IDs and bounds combined host collection; it does not
provide signature verification or forcibly interrupt blocked filesystem calls. The later 1L candidate
adapters below do not establish four new runtime acceptances or authorize live calls.
See [1H scope and evidence](evaluation-public-benchmark-subset.md#real-docker-acceptance-1h);
historical artifacts are not rewritten or combined with 1I counts.

## 1I validation evidence (2026-10-04)

The combined invocation is retained at
`D:/codextest/taoplan-eval-work/stage1i-20261004-141235-124-5488d301`:

| Independent scope | Result / evidence |
| --- | --- |
| Own-case matrix | 90 records: 71 grader passes, 19 N/A; `own/process-summary-1791094453.json` |
| Standalone public mock | completed / fail, 3 executed, 1 passed, 2 failed; `public/agent-pipeline-results/` |
| Docker acceptance | 5 tests, zero failures/errors/skips; `build/surefire-reports/` |
| Existing Python runner tests | 7 passed; `python-tests.log` |
| Final wrapper mapping/UTF-8 checks | 17 passed in PowerShell 5.1, including reconciliation against this actual report; `wrapper-final-checks.log` |
| Parameter rejection | No selection, live backend, C-drive JDK and unknown provider option all rejected; `parameter-rejections.json` |
| Container audit | All 11 containers named by this invocation's evidence independently inspected stopped and retained; `owned-container-audit.json` |

The combined wrapper exits **1** because the standalone candidate failed grading; Docker
infrastructure acceptance passed. Its embedded E2E separately reports the same expected candidate
failure. No real-provider calls occurred. These scopes are not one summed test total.

Final UTF-8 reads and conservative status guards were checked against the retained artifacts
without rerunning Docker. A separate PowerShell 5.1 missing-JDK check under
`D:/codextest/taoplan-eval-work/stage1i-20261004-142327-043-0b8444fe`
confirmed exit **2**, own scope `not_started`, other scopes `not_selected`, and no build/Docker run.

## 1J behavior through the unchanged 1I entry

The existing switches and result fields remain compatible. Public runs now record requested image
references plus resolved full local IDs, use `--pull=never`, and share one verifier ID between collector
and verifier. Host collection defaults to 50,000 entries / 25,000 files / 512 MiB / 60 seconds across
both trees; the time limit is cooperative. A resolution or collection failure blocks downstream
verification, leaving null verifier evidence for the wrapper's not-started/not-evaluated mapping.
See [exact semantics and 1J evidence](evaluation-public-benchmark-subset.md#image-identity-and-collection-budgets-1j)
and the [stage map](../ROADMAP.md#evaluation-stage-map-2026-10-04). The 1I historical result table above
is not a new 1J run and its counts must not be added to later batches.

1J validation root: `D:/codextest/taoplan-eval-work/stage1j-20261004-165752`.
Independent batches: 35 unit tests passed / 5 default Docker skips; 5 explicit Docker tests passed;
4 mappings through the unchanged entry's reporting functions passed. Eight new containers are
independently confirmed stopped and retained. The embedded mock E2E is completed/fail (3 executed,
1 passed, 2 failed), provider calls 0. The full 1I entry and own-case matrix were not rerun in 1J.

## Repeated-run reports and version comparison

`run_trials.py --repetitions N` retains one process and fresh trial directory per applicable
task/mode/repeat. Its version 3 report preserves the existing `summary` and `trials` fields and
adds execution identity, observed process elapsed time, failure classes and metric coverage.
Identity includes case/fixture/grader content, selected modes and repeat count, budgets,
provider/model/endpoint identity and execution environment. Source revision/content and the
executed classpath identify the tested version. A different tested version is expected in a
version comparison; changing the evaluation runner or task/grader contract is not an equivalent
experiment.

Use two newly generated `process-summary-*.json` files with the standalone read-only CLI:

```powershell
python -B evaluation/runner/compare_results.py D:/eval/before.json D:/eval/after.json
python -B evaluation/runner/compare_results.py D:/eval/before.json D:/eval/after.json --format markdown
```

These are example input paths: substitute retained reports. The command prints the comparison
to stdout and does not run an Agent or overwrite either report. Redirect output only to an
approved D-drive location. Version 2.1 historical reports lack the required identity/timing
contract and are reported incompatible; do not backfill measurements or rewrite old evidence.

| Option/result | Meaning |
| --- | --- |
| `--max-success-drop 0` | Maximum absolute decrease in success rate, on a 0–1 scale; default zero |
| `--max-latency-increase 0.1` | Maximum relative increase in P50/P95 elapsed milliseconds; default 10% |
| `--max-token-increase 0.1` | Maximum relative increase in token total; default 10% |
| Exit 0 | Compatible candidate passes with no threshold exceeded |
| Exit 1 | Compatible candidate batch failed; regression details remain visible |
| Exit 2 | Invalid/missing evidence, configuration mismatch or otherwise incompatible reports |
| Exit 3 | Compatible, passing candidate exceeds a configured regression threshold |

Threshold equality is allowed. Percentiles use linear interpolation. Success rate uses only
`pass + fail`; infrastructure failures, cancellation/unclassified, unstarted and N/A rows remain
separate. Expected Agent errors can retain grader PASS. Unknown metrics remain null with missing
sample counts rather than becoming zero; incomplete evidence cannot support a performance claim.
Costs remain unknown because no verified price schedule or live billing evidence is attached.
Mock token and timing observations measure deterministic harness behavior, not model capability
or provider costs. A self-comparison checks report compatibility only, not version improvement.

## Explicit public task mapping (1L)

After separately approved preparation/control acceptance, `-PublicTaskManifest <D-drive-json>`
can select 1–5 catalog tasks. The JSON array contains exactly `instanceId`, `taskDir`, `agentImage`
and `verifierImage` per item. D-drive task paths, unique known IDs and task.yaml identity are
validated. `-PublicModes react,plan,team` selects unique modes; the default remains `react`.
The manifest requires `-PublicMock` and neither downloads nor prepares images. New tasks also
require the [preparation record and three controls](evaluation-public-benchmark-subset.md#1l-implemented-adapter-and-pending-runtime-acceptance).
No manifest for the four unprepared tasks has been declared ready.

The wrapper expects exactly task-count × mode-count public rows, each identified by
`instanceId/mode`; missing/duplicate rows and mismatched pipeline identity are infrastructure
errors. Candidate FAIL remains exit 1, separately from execution success. Evidence is under
`public/<instanceId>/<mode>/`; `-DockerAcceptance` remains the existing five Gson checks.

Fresh 2026-10-05 `-OwnCases` acceptance:
`D:/codextest/taoplan-eval-work/stage1i-20261005-004051-492-9f7f6d56/report.json`, exit 0,
71 PASS and 19 N/A across 90 records, schema 3.0 own summary. Public/Docker were not selected.
Separate public Java regression: 51 PASS; Python tests: 17 PASS; wrapper function checks: 7 PASS.
These are independent batches, not one summed test count. See the
[1L/R1 evidence checkpoint](evaluation-public-benchmark-subset.md#1l-and-r1-validation-checkpoint-2026-10-05).


Lombok-3422 (stage 7a): offline Ant/Ivy verifier and three controls are accepted for mock plumbing; use `stage1l-lombok-20261005/task` with `taoplan-eval/lombok-3422:verifier-stage7a` and `:agent-stage7a`. Its mock agent phase takes about 280–300 s, so pass `--agent-timeout-seconds 600`. See the [Lombok checkpoint](evaluation-public-benchmark-subset.md#lombok-3422-preparation-controls-and-three-mode-mock-stage-7a-2026-10-05).

RxJava-7597 (stage 7b): offline Gradle verifier and three controls are accepted for mock plumbing; use `stage1l-rxjava-20261005/task` with `taoplan-eval/rxjava-7597:verifier-stage7b` and `:agent-stage7b`. Each Gradle verification takes about 85–115 s and needs the 512-PID verifier limit in the current runner; its mock agent phase took 200–220 s, and `--agent-timeout-seconds 600` was used. See the [RxJava checkpoint](evaluation-public-benchmark-subset.md#rxjava-7597-preparation-controls-and-three-mode-mock-stage-7b-2026-10-05).
Druid-13704 (stage 7c): offline Maven verifier and three controls are accepted for mock plumbing; use `stage1l-druid-20261005/task` with `taoplan-eval/druid-13704:verifier-stage7c` and `:agent-stage7c`. Each verification takes about 200–250 s. The mock Agent phase takes about 1,000–1,150 s, so use `--agent-timeout-seconds 2400`. See the [Druid checkpoint](evaluation-public-benchmark-subset.md#druid-13704-preparation-controls-and-three-mode-mock-stage-7c-2026-10-05).

JavaParser-4538 is in a separately authorized real-preparation stage. Its images exist, but the first
baseline is retained as infrastructure failure and no public manifest is ready for Agent runs.
Latest targeted validation is 27 PASS in `stage1l-javaparser-20261005/reports-nested-xml/`.
The repaired adapter rebuilds dependent modules offline without `clean`, reads only fresh standard
Surefire XML and recognizes nested classes. At the 13:01 CST checkpoint Docker was stopped;
resume with new baseline/gold/candidate work directories after restoring the existing engine,
then reconcile/rebuild the Agent JAR before three-mode mock. Do not reuse the failed baseline as
control evidence or reset the cumulative 15 GiB/two-hour active-work budget. See the
[JavaParser checkpoint](evaluation-public-benchmark-subset.md#javaparser-4538-preparation-checkpoint-2026-10-05-1302-cst).
Update 14:07 CST: with the existing engine restored, the repaired baseline (expected F2P failure, P2P
pass), gold and gold-equivalent candidate controls passed in `control-*-v2/` against a single verifier
ID. They are now bound in the preparation record. The Agent JAR rebuild and the three-mode mock remain
pending.
Update 14:44 CST: Agent image rebuilt (`agent-stage2l-r2`, JAR `1cee648e…` after a collector fix for
unchanged upstream paths containing spaces; 14 targeted PASS). ReAct/Plan/Team mock all completed with
candidate verdict **fail** (marker patch, NodeTest 17/18, NodePositionTest 7/7); provider calls 0.
Update 14:50 CST: final verification passed. The 13:01 statement above that no manifest is ready for
Agent runs is superseded: controls are bound and three-mode mock evidence exists for JavaParser only.
The JAR comparison shows that only collector classes changed, so the controls stay valid. All containers
are stopped and retained. Live/real-model runs and the other public tasks remain unauthorized.
