# Release procedure

## Version and identity

For a formal release, maintainers select MAJOR.MINOR.PATCH. Increment MAJOR for incompatible supported CLI, configuration or report contract changes, MINOR for backward-compatible features and PATCH for compatible fixes. Document migrations and any changed defaults. The annotated tag vX.Y.Z must point to the verified release commit. The Maven project version must be X.Y.Z and the CLI banner must show vX.Y.Z. Confirm the packaged JAR name, embedded Maven metadata and displayed banner before tagging. A development snapshot may retain its historical banner. The current development coordinates are 1.0-SNAPSHOT and the banner is v16.1.0. A local candidate is identified by base commit, source manifest and JAR SHA-256 until maintainers choose a version.

## Build and acceptance

1. Freeze the reviewed working bytes, including authorized uncommitted inputs, in a path-sorted SHA-256 manifest. Record the base commit, dirty paths, JDK distribution/build, Maven version, dependency-cache identity and platform. Review the source list, embedded resources, public examples and final JAR for secrets, machine paths and private data before sharing.
2. Build twice from separate fresh directories containing the same inputs. Use JDK 17, Maven 3.9.9, the fixed timestamp in the checked-in POM, and the same prepopulated Maven cache. With the Wrapper distribution already cached, run `sh ./mvnw -o -B -Pquick package` or `.\mvnw.cmd -o -B -Pquick package`. When building an archive outside Git, provide the approved reference repository for the Git-backed review regression with `-Dtaoplan.review.test.repo=<repository>`. Record both exit codes, compiler counts, Surefire totals, exclusions and skips. Hash the shaded JAR in each target directory. Stop publication on any difference.
3. Run the PowerShell offline entry point with `-OwnCases -PrReview`, explicit output directory and Maven cache. Reconcile each trial with its result and each N/A with the manifest. Record the JAR used by each runner. If the wrapper-generated POM changes the bytes, evaluate the release JAR separately and retain both identities.
4. Run the supported CI matrix on the exact release source, record job references, and review approvals for outstanding live or desktop checks. Any version or source edit requires a new build and evidence. Publish only after approval for the tag, artifacts and checksums.

## Unreleased candidate notes

- Context compaction and bounded file reads handle longer tool chains. Local PR review uses restricted read tools and verifies references. Coding and PR review evaluations provide separate mock verdicts.
- MCP adds bounded stdio reconnection, Streamable HTTP login using authorization code with PKCE, and opt-in text sampling for interactive desktop Team runs with DeepSeek. Stage-four verification used local fake servers and model responses.
- Hosted Windows and macOS checks cover the earlier draft PR head 698cc76. Later changes require their own hosted verification. Real provider quality and cost, external OAuth interoperability and the human desktop approval flow remain unverified for this candidate.
- For each official release, include the tag and commit, supported platforms, changes and migration notes, manifest and JAR hashes, tests and skips, known limitations and the exact CI runs. Follow the [calibration plan](../specs/010-evaluation-coverage/plan.md) for separately authorized real evaluations.
