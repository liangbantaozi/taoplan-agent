# Evaluation publication scope

The offline evaluation platform first release is available as source. Start with the
[offline entry guide](evaluation-offline-quickstart.md), [delivery status](evaluation-delivery-status.md)
and [public benchmark contract/history](evaluation-public-benchmark-subset.md).

The repository contains the Java evaluation harness (`src/main/java/com/paicli/eval`),
versioned cases, fixtures and independent graders (`evaluation/suites/coding/{cases,fixtures,graders}` and `evaluation/suites/pr-review/{manifest.json,cases,fixtures,graders}`),
Python runners/report comparison, explicit deterministic CI and public Docker templates
(`evaluation/public`). Graders are public for review, but an Agent execution must remain
isolated from grader/test/gold material. Publishing a grader does not authorize mounting it
into the Agent workspace or uploading it to a provider.

Dependency caches, prepared upstream task workspaces/images, raw logs, requests/responses,
local recovery backups, personal `.env` files and runtime artifacts are not release inputs.
They are retained locally, not attached to this publication. Historical evidence locations
are shown as `<local-evidence-root>` placeholders, preserving artifact names and limitations;
these placeholders are not runnable paths or downloadable evidence. Historical summaries
are retained claims, not a fresh independent execution or certification.

On Windows, the offline wrapper requires an existing D-drive JDK (17+) and an explicitly
configured populated `-MavenCache`. It defaults to `<checkout>/tmp/evaluation`; `-OutputBase`
can select another D-drive location. All configured paths reject existing symlink/junction
ancestors. Maven may update the specified cache; use a writable operator-owned copy.
Public mock requires prepared tasks and reviewed local images; supply `-PublicTaskDirectory`
for the legacy Gson mapping or `-PublicTaskManifest` for other tasks. Docker acceptance also
requires the explicit Gson task directory. The wrapper installs/downloads nothing, uses
offline Maven and retains existing `--pull=never`, isolation, identity and control gates.
This is a Windows/D-drive entry, not a portable multi-platform installer.

The public solve live pilot in `PublicBenchmarkMain` no longer hardcodes a machine-specific `.env`
path. After all existing authorization, preflight and running-JAR identity gates pass, it resolves an
explicit operator-supplied absolute dotenv path from the JVM system property
`-Dpaicli.public.solve.env=<absolute-env-file>` and reads exactly one `GLM_API_KEY`. Missing, blank,
relative, symlink or malformed files fail closed with `public_solve_key_rejected`; there is still no
environment-variable fallback and no live authorization supplied by this publication. Do not create a
local dotenv file or copy credentials merely to reproduce an offline result.

Current public live-loop status is `timeout_pending_acceptance`; `scoreEligible=false`,
candidate `not_evaluated`, infrastructure acceptance false and cost unknown. Historical
marker mock `completed/fail` verifies plumbing, not solved-task quality. Baseline control
PASS verifies expected F2P failures/P2P passes, not a successful candidate. Known usage is
a subset; unknown is not zero, cached tokens are not added twice. The five-task provenance,
Gson legacy controls and general untrusted sandbox limitations remain open.

The deterministic CI adds report-comparison tests, configuration checks and an explicit
offline public regression list. Transport tests use synthetic/local test servers; Docker
tests stay opt-in and skip by default. CI is a source configuration, not evidence that a
new GitHub run passed. Local publication checks and history scans also cannot certify that
all past content or credentials are safe. Review the selected diff and scan findings before
publishing; original private evidence and backups must remain excluded.
