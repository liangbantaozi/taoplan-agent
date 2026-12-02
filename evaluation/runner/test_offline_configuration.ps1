#requires -Version 5.1
$ErrorActionPreference = 'Stop'
$scriptPath = Join-Path $PSScriptRoot 'run_offline_evaluation.ps1'
$tokens = $null; $errors = $null
$ast = [Management.Automation.Language.Parser]::ParseFile($scriptPath, [ref]$tokens, [ref]$errors)
if ($errors.Count) { throw 'Offline wrapper parse failed.' }
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$parameters = @($ast.ParamBlock.Parameters | ForEach-Object { $_.Name.VariablePath.UserPath })
foreach ($name in @('OutputBase','MavenCache','PublicTaskDirectory','JavaHome','PrReview')) {
    if ($name -notin $parameters) { throw "Missing configuration parameter: $name" }
}
$assertPath = $ast.Find({ param($n) $n -is [Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq 'Assert-DPath' }, $true)
Invoke-Expression $assertPath.Extent.Text
Assert-DPath $repo
foreach ($path in @('C:/forbidden', '\\server\share\forbidden')) {
    $rejected = $false
    try { Assert-DPath $path } catch { $rejected = $true }
    if (-not $rejected) { throw 'Non-D path accepted.' }
}
# Each invocation must reject before creating output or calling Java/Maven/Docker.
$missing = Join-Path $repo ('tmp/absent-cache-' + [guid]::NewGuid().ToString('N'))
$cases = @(
    @{ OwnCases=$true; JavaHome=$repo; MavenCache=$missing },
    @{ OwnCases=$true; JavaHome=$repo; MavenCache=$repo; OutputBase='C:/forbidden' },
    @{ OwnCases=$true; JavaHome=$repo; MavenCache=$repo },
    @{ OwnCases=$true; JavaHome=$repo; MavenCache='' },
    @{ PrReview=$true; JavaHome=$repo; MavenCache=$missing },
    @{ PublicMock=$true; JavaHome=$repo; MavenCache=$repo; PublicTaskDirectory='' },
    @{ DockerAcceptance=$true; JavaHome=$repo; MavenCache=$repo; PublicTaskDirectory='' }
)
foreach ($arguments in $cases) {
    $rejected = $false
    try { & $scriptPath @arguments } catch { $rejected = $true }
    if (-not $rejected) { throw 'Invalid configuration accepted.' }
}

foreach ($name in @('New-Row', 'Get-OwnExpected', 'Assert-OwnSummary', 'Get-PrReviewCases', 'Assert-PrReviewSummary', 'Get-ReportExit')) {
    $definition = $ast.Find({
        param($node)
        $node -is [Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -eq $name
    }, $true)
    Invoke-Expression $definition.Extent.Text
}
$expectedOwn = Get-OwnExpected
$ownSummary = [pscustomobject]@{
    backend = 'mock'; identity = [pscustomobject]@{ backend = 'mock' }
    trials = @(foreach ($id in $expectedOwn.Keys) {
        $taskId, $mode = $id.Split('/')
        $trial = [pscustomobject]@{
            taskId = $taskId; mode = $mode; repeat = 1; exitCode = $null
            processStatus = 'not_applicable'; evalVerdict = 'not_evaluated'; runStatus = 'not_started'
        }
        if ($expectedOwn[$id]) {
            $trial.processStatus = 'completed'; $trial.evalVerdict = 'pass'; $trial.runStatus = 'completed'; $trial.exitCode = 0
        }
        $trial
    })
}
Assert-OwnSummary $ownSummary $expectedOwn
foreach ($kind in @('missing', 'duplicate', 'unknown', 'applicability', 'backend', 'excluded verdict')) {
    $invalid = $ownSummary | ConvertTo-Json -Depth 5 | ConvertFrom-Json
    switch ($kind) {
        'missing' { $invalid.trials = $invalid.trials[1..($invalid.trials.Count - 1)] }
        'duplicate' { $invalid.trials[0] = $invalid.trials[1] }
        'unknown' { $invalid.trials[0].taskId = 'foreign-case' }
        'applicability' { ($invalid.trials | Where-Object processStatus -eq 'completed' | Select-Object -First 1).processStatus = 'not_applicable' }
        'backend' { $invalid.identity.backend = 'live' }
        'excluded verdict' { ($invalid.trials | Where-Object processStatus -eq 'not_applicable' | Select-Object -First 1).evalVerdict = 'pass' }
    }
    $rejected = $false
    try { Assert-OwnSummary $invalid $expectedOwn } catch { $rejected = $true }
    if (-not $rejected) { throw "Invalid coding summary accepted ($kind)." }
}
$ownStage = New-Row 'own' 'stage'
$ownStage.processStatus = 'completed'; $ownStage.runStatus = 'completed'; $ownStage.exitCode = 0
$ownTrials = @(foreach ($trial in $ownSummary.trials) {
    $row = New-Row 'own' ($trial.taskId + '/' + $trial.mode)
    foreach ($field in @('processStatus','runStatus','evalVerdict','exitCode')) { $row.$field = $trial.$field }
    $row
})
$ownRows = @($ownStage) + $ownTrials
if ((Get-ReportExit $ownRows @{ own = $true }) -ne 0) { throw 'Valid coding summary failed.' }
$ownStage.processStatus = 'error'; $ownStage.runStatus = 'error'; $ownStage.exitCode = 1
($ownTrials | Where-Object processStatus -eq 'completed' | Select-Object -First 1).evalVerdict = 'fail'
if ((Get-ReportExit $ownRows @{ own = $true }) -ne 1) { throw 'Coding grader failure was not reported.' }
($ownTrials | Where-Object processStatus -eq 'completed' | Select-Object -First 1).processStatus = 'timeout'
if ((Get-ReportExit $ownRows @{ own = $true }) -ne 2) { throw 'Coding infra failure was not reported.' }
$reviewCases = @(Get-PrReviewCases)
$summary = @{
    backend = 'mock'
    trials = @($reviewCases | ForEach-Object { [pscustomobject]@{ taskId = $_.taskId; mode = 'review'; repeat = 1 } })
}
Assert-PrReviewSummary $summary $reviewCases
foreach ($kind in @('missing trial', 'duplicate trial', 'wrong mode', 'wrong backend')) {
    $invalid = $summary | ConvertTo-Json -Depth 5 | ConvertFrom-Json
    switch ($kind) {
        'missing trial' { $invalid.trials = $invalid.trials[1..7] }
        'duplicate trial' { $invalid.trials[0] = $invalid.trials[1] }
        'wrong mode' { $invalid.trials[0].mode = 'react' }
        'wrong backend' { $invalid.backend = 'live' }
    }
    $rejected = $false
    try { Assert-PrReviewSummary $invalid $reviewCases } catch { $rejected = $true }
    if (-not $rejected) { throw "Invalid PR review summary accepted ($kind)." }
}

$checks = @(
    @{ name = 'all pass with expected budget stop'; expected = 0; runnerExit = 0 },
    @{ name = 'grader fail'; expected = 1; runnerExit = 1; evalVerdict = 'fail' },
    @{ name = 'outer timeout'; expected = 2; runnerExit = 1; processStatus = 'timeout'; runStatus = 'timeout' },
    @{ name = 'inner timeout'; expected = 2; runnerExit = 1; runStatus = 'timeout'; evalVerdict = 'fail' },
    @{ name = 'missing result'; expected = 2; runnerExit = 1; evalVerdict = 'not_evaluated'; errorCategory = 'infra_error' },
    @{ name = 'infra error'; expected = 2; runnerExit = 1; runStatus = 'error'; errorCategory = 'infra_error' },
    @{ name = 'unstarted'; expected = 2; runnerExit = 1; processStatus = 'not_started' },
    @{ name = 'not applicable'; expected = 2; runnerExit = 0; processStatus = 'not_applicable' },
    @{ name = 'missing summary'; expected = 2; runnerExit = 1; missingSummary = $true },
    @{ name = 'unexpected runner exit'; expected = 2; runnerExit = 3 },
    @{ name = 'unexpected trial exit'; expected = 2; runnerExit = 0; exitCode = 1 }
)
foreach ($check in $checks) {
    $stage = New-Row 'pr-review' 'stage'
    $stage.exitCode = $check.runnerExit
    $stage.processStatus = if ($stage.exitCode -eq 0) { 'completed' } else { 'error' }
    $stage.runStatus = $stage.processStatus
    $trials = @(foreach ($case in $reviewCases) {
        $row = New-Row 'pr-review' ($case.taskId + '/review')
        $row.processStatus = 'completed'
        $row.exitCode = 0
        $row.runStatus = if ($case.taskId -eq 'review-budget-exhaustion') { 'budget_exceeded' } else { 'completed' }
        $row.evalVerdict = 'pass'
        $row
    })
    foreach ($field in @('processStatus','runStatus','evalVerdict','errorCategory','exitCode')) {
        if ($check.ContainsKey($field)) { $trials[0].$field = $check[$field] }
    }
    if ($check.missingSummary) { $stage.runStatus = 'unknown'; $trials = @() }
    $actual = Get-ReportExit (@($stage) + $trials) @{ 'pr-review' = $true }
    if ($actual -ne $check.expected) { throw "Wrong wrapper exit for $($check.name) (expected $($check.expected), got $actual)." }
}
Write-Output 'PASS: configuration, six coding summary rejections, three coding exit checks, four PR review summary rejections and eleven PR review exit checks.'
