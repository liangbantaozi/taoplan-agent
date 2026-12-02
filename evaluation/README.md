# Evaluation

| Suite | Inputs and grader | Run |
| --- | --- | --- |
| Coding | [50-case mock manifest](suites/coding/manifest.json), [cases](suites/coding/cases/), [fixtures](suites/coding/fixtures/), [graders](suites/coding/graders/). CI and the wrapper use the same manifest. | Use `-OwnCases` as described in the [offline quickstart](../docs/evaluation-offline-quickstart.md). |
| PR review | [Eight-case manifest](suites/pr-review/manifest.json), [case files](suites/pr-review/cases/), [fixtures](suites/pr-review/fixtures/), [independent grader](suites/pr-review/graders/PrReviewSuiteGrader.java). | Use `-PrReview` as described in the [offline quickstart](../docs/evaluation-offline-quickstart.md). |
| Public benchmark | [Image templates](public/) and [task preparation, controls, and scoring](../docs/evaluation-public-benchmark-subset.md). | Select a public scope in the [offline quickstart](../docs/evaluation-offline-quickstart.md). |

## Run the PR review mock suite

From the repository root, point the unified entry at an existing D-drive JDK and offline Maven cache.

```powershell
$offline = @{ JavaHome = 'D:/tools/jdk-17'; MavenCache = 'D:/eval-cache/m2' }
.\evaluation\runner\run_offline_evaluation.ps1 @offline -PrReview
.\evaluation\runner\run_offline_evaluation.ps1 @offline -OwnCases -PrReview
```

The entry builds a JAR, runs the eight manifest cases once in mock `review` mode and writes the suite's rows under `pr-review` in the report. For a direct runner invocation with a previously built checkout JAR, set `$jar` to its path and `$outputRoot` to a fresh D-drive directory.

```powershell
$cases = (Get-Content evaluation/suites/pr-review/manifest.json -Raw | ConvertFrom-Json).cases
python -B evaluation/runner/run_trials.py --repo . --output-root $outputRoot `
  --classpath $jar --timeout-seconds 120 --modes review --repetitions 1 --backend mock -- @cases
```

## Recount saved results

In `process-summary-*.json`, follow each `trials[].trialDir` to `results/result.json`. Check `processStatus`, `runStatus`, and `evalVerdict` for each trial. Count grader passes and failures separately from timeouts, infrastructure errors, and unstarted or inapplicable trials. A review fixture can pass when the expected outcome is a denied tool call or a budget stop.

For Java regressions, point `$reportsDir` at the Surefire output for one batch. Restrict the file filter to that batch's classes if the directory contains older reports.

```powershell
$totals = @{ classes = 0; tests = 0; failures = 0; errors = 0; skipped = 0 }
Get-ChildItem -LiteralPath $reportsDir -Filter 'TEST-*.xml' | ForEach-Object {
    $suite = ([xml](Get-Content -LiteralPath $_.FullName -Raw)).testsuite
    $totals.classes++
    foreach ($field in 'tests', 'failures', 'errors', 'skipped') {
        $totals[$field] += [int]$suite.$field
    }
}
$totals.passed = $totals.tests - $totals.failures - $totals.errors - $totals.skipped
$totals
```
