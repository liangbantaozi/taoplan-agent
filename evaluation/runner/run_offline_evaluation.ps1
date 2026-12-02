#requires -Version 5.1
[CmdletBinding()]
param(
    [switch]$OwnCases,
    [switch]$PublicMock,
    [switch]$DockerAcceptance,
    [string]$PublicTaskManifest,
    [ValidateSet('react','plan','team')][string[]]$PublicModes = @('react'),
    [ValidateSet('offline')][string]$Backend = 'offline',
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$OutputBase,
    [string]$MavenCache,
    [string]$PublicTaskDirectory,
    [switch]$PrReview
)

$ErrorActionPreference = 'Stop'
if (-not ($OwnCases -or $PrReview -or $PublicMock -or $DockerAcceptance)) {
    throw 'Select -OwnCases, -PrReview, -PublicMock and/or -DockerAcceptance explicitly.'
}
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
if ([string]::IsNullOrWhiteSpace($OutputBase)) { $OutputBase = Join-Path $repo 'tmp/evaluation' }
$base = [IO.Path]::GetFullPath($OutputBase)
$root = Join-Path $base ('stage1i-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff') + '-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
$m2 = $MavenCache
$task = $PublicTaskDirectory
$agentImage = 'taoplan-eval/sweb-gson-2479:agent-java17-stage1g-20261004'
$verifierImage = 'taoplan-eval/sweb-gson-2479:pilot-offline'

function Assert-DPath([string]$Path) {
    $full = [IO.Path]::GetFullPath($Path)
    if ($full -notmatch '^D:\\') { throw "D-drive path required: $full" }
    # Reject junctions/symlinks in existing ancestors before creating output.
    for ($p = $full; $p; $p = [IO.Path]::GetDirectoryName($p)) {
        if ((Test-Path -LiteralPath $p) -and
            ((Get-Item -LiteralPath $p -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw "Reparse point is not allowed: $p"
        }
    }
}

function New-Row([string]$Stage, [string]$Id) {
    [pscustomobject][ordered]@{
        stage = $Stage; id = $Id; processStatus = 'not_started'; exitCode = $null
        runStatus = 'not_started'; evalVerdict = 'not_evaluated'; acceptanceResult = 'not_applicable'
        errorCategory = $null; reason = ''; evidence = ''; details = $null
    }
}

function Read-Field($Object, [string]$Name, $Default) {
    if ($null -ne $Object -and $null -ne $Object.PSObject.Properties[$Name] -and
        $null -ne $Object.$Name -and [string]$Object.$Name -ne '') { return $Object.$Name }
    return $Default
}

function Set-Outcome($Row, $Result) {
    # Missing and unfamiliar values remain visible; no success inferred from exit code.
    $Row.runStatus = Read-Field $Result 'runStatus' 'unknown'
    $Row.evalVerdict = Read-Field $Result 'evalVerdict' 'unknown'
    $Row.errorCategory = Read-Field $Result 'errorCategory' $null
    $Row.reason = Read-Field $Result 'reason' ''
}

function Invoke-Logged([string]$Program, [string[]]$Arguments, [string]$Log) {
    # Foreground invocation; no visible background helper or shell-built argument string.
    $command = Get-Command $Program -ErrorAction Stop
    $ErrorActionPreference = 'Continue' # Windows PowerShell wraps native stderr as ErrorRecord.
    & $command.Source @Arguments > $Log 2>&1
    return $LASTEXITCODE
}

function Get-ReportExit($Rows, $Selections) {
    $selected = @($Rows | Where-Object { $_.id -eq 'stage' -and $Selections[$_.stage] })
    $ownTrials = @($Rows | Where-Object { $_.stage -eq 'own' -and $_.id -ne 'stage' })
    $reviewTrials = @($Rows | Where-Object { $_.stage -eq 'pr-review' -and $_.id -ne 'stage' })
    $publicTrials = @($Rows | Where-Object { $_.stage -eq 'public' -and $_.id -ne 'stage' })
    $infra = @($selected | Where-Object {
        $_.runStatus -eq 'unknown' -or ($_.processStatus -ne 'completed' -and
            -not ($_.stage -eq 'own' -and $_.exitCode -eq 1) -and
            -not ($_.stage -eq 'pr-review' -and $_.exitCode -eq 1))
    }).Count -gt 0
    if ($Selections.own) {
        $ownStage = @($selected | Where-Object stage -eq 'own')
        $applicable = @($ownTrials | Where-Object processStatus -ne 'not_applicable')
        $ownExit = if (@($applicable | Where-Object evalVerdict -eq 'fail').Count -gt 0) { 1 } else { 0 }
        if ($ownStage.Count -ne 1 -or $ownStage[0].exitCode -ne $ownExit -or $applicable.Count -eq 0 -or
            @($applicable | Where-Object {
                $_.processStatus -ne 'completed' -or $null -eq $_.exitCode -or $_.exitCode -ne 0 -or
                $_.runStatus -notin @('completed', 'error', 'budget_exceeded')
            }).Count -gt 0) { $infra = $true }
    }
    if ($Selections['pr-review']) {
        $reviewStage = @($selected | Where-Object stage -eq 'pr-review')
        $reviewExit = if (@($reviewTrials | Where-Object evalVerdict -eq 'fail').Count -gt 0) { 1 } else { 0 }
        if ($reviewStage.Count -ne 1 -or $reviewStage[0].exitCode -ne $reviewExit -or
            $reviewTrials.Count -ne 8 -or
            @($reviewTrials | Where-Object {
                $_.processStatus -ne 'completed' -or $null -eq $_.exitCode -or $_.exitCode -ne 0 -or
                $_.runStatus -notin @('completed', 'budget_exceeded', 'error')
            }).Count -gt 0) { $infra = $true }
    }
    $expectedPublic = if ($Selections.Contains('publicExpected')) { [int]$Selections.publicExpected } else { 1 }
    if ($Selections.public -and $publicTrials.Count -ne $expectedPublic) { $infra = $true }
    if (@($publicTrials | Group-Object id | Where-Object Count -gt 1).Count -gt 0) { $infra = $true }
    if (@($publicTrials | Where-Object processStatus -ne 'completed').Count -gt 0) { $infra = $true }
    $scored = @($ownTrials + $reviewTrials + $publicTrials | Where-Object processStatus -ne 'not_applicable')
    if (@($scored | Where-Object {
        $_.evalVerdict -notin @('pass', 'fail') -or
        $_.runStatus -notin @('completed', 'error', 'budget_exceeded', 'timeout', 'cancelled', 'not_started') -or
        $_.errorCategory -eq 'infra_error'
    }).Count -gt 0) { $infra = $true }
    if ($Selections.docker -and @($selected | Where-Object { $_.stage -eq 'docker' -and $_.acceptanceResult -ne 'pass' }).Count -gt 0) { $infra = $true }
    if ($infra) { return 2 }
    if (@($scored | Where-Object evalVerdict -eq 'fail').Count -gt 0) { return 1 }
    return 0
}

function Get-OwnExpected {
    $manifest = Get-Content -LiteralPath "$repo/evaluation/suites/coding/manifest.json" -Raw -Encoding UTF8 | ConvertFrom-Json
    $expected = [Collections.Generic.Dictionary[string,bool]]::new([StringComparer]::Ordinal)
    foreach ($path in $manifest.cases) {
        if ($path -cnotmatch '^evaluation/suites/coding/cases/[a-z0-9-]+\.json$' -or $path.EndsWith('-live.json')) {
            throw 'Invalid case path in the coding mock manifest.'
        }
        $case = Get-Content -LiteralPath (Join-Path $repo $path) -Raw -Encoding UTF8 | ConvertFrom-Json
        $applicable = if ($null -ne $case.PSObject.Properties['modes']) { $case.modes } else { $manifest.modes }
        foreach ($mode in $manifest.modes) {
            $expected.Add(($case.taskId + '/' + $mode), ($mode -cin $applicable))
        }
    }
    return ,$expected
}

function Assert-OwnSummary($Summary, $Expected) {
    if ($Summary.backend -cne 'mock' -or $Summary.identity.backend -cne 'mock' -or
        $Expected.Count -eq 0 -or @($Summary.trials).Count -ne $Expected.Count) {
        throw 'Coding summary is incomplete or the backend is not mock.'
    }
    $seen = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($trial in $Summary.trials) {
        $id = $trial.taskId + '/' + $trial.mode
        if (-not $Expected.ContainsKey($id) -or -not $seen.Add($id) -or $trial.repeat -ne 1) {
            throw 'Unexpected or duplicate trial identity in the coding summary.'
        }
        if ($Expected[$id] -eq ($trial.processStatus -ceq 'not_applicable') -or
            (-not $Expected[$id] -and ($trial.evalVerdict -cne 'not_evaluated' -or
                $trial.runStatus -cne 'not_started' -or $null -ne $trial.exitCode))) {
            throw "Incorrect trial applicability in the coding summary: $id"
        }
    }
}

function Get-PrReviewCases {
    $manifest = Get-Content -LiteralPath "$repo/evaluation/suites/pr-review/manifest.json" -Raw -Encoding UTF8 | ConvertFrom-Json
    $grader = 'evaluation/suites/pr-review/graders/PrReviewSuiteGrader.java'
    if ($manifest.suiteId -cne 'pr-review' -or -not $manifest.datasetVersion -or
        @($manifest.modes).Count -ne 1 -or $manifest.modes[0] -cne 'review' -or
        $manifest.grader -cne $grader -or @($manifest.cases).Count -ne 8) {
        throw 'Expected the versioned eight-case PR review mock manifest.'
    }
    $taskIds = @{}
    foreach ($path in $manifest.cases) {
        if ($path -cnotmatch '^evaluation/suites/pr-review/cases/[a-z0-9-]+\.json$') {
            throw 'Unexpected path in PR review manifest.'
        }
        $case = Get-Content -LiteralPath (Join-Path $repo $path) -Raw -Encoding UTF8 | ConvertFrom-Json
        if ($case.taskId -cnotmatch '^[a-z0-9-]+$' -or $taskIds.ContainsKey($case.taskId) -or
            @($case.modes).Count -ne 1 -or $case.modes[0] -cne 'review' -or $case.grader -cne $grader) {
            throw 'Unexpected or duplicate PR review case identity, mode or grader.'
        }
        $taskIds[$case.taskId] = $true
        [pscustomobject]@{ path = $path; taskId = $case.taskId }
    }
}

function Assert-PrReviewSummary($Summary, $Cases) {
    if ($Summary.backend -cne 'mock' -or @($Summary.trials).Count -ne $Cases.Count) {
        throw 'PR review summary is incomplete or does not identify the mock backend.'
    }
    $expected = @($Cases | ForEach-Object taskId)
    $seen = @{}
    foreach ($trial in $Summary.trials) {
        if ($trial.taskId -cnotin $expected -or $seen.ContainsKey($trial.taskId) -or
            $trial.mode -cne 'review' -or $trial.repeat -ne 1) {
            throw 'Unexpected or duplicate trial identity in PR review summary.'
        }
        $seen[$trial.taskId] = $true
    }
}

function Add-Element($Parent, [string]$Name, [string]$Value) {
    $node = $Parent.OwnerDocument.CreateElement($Name, $Parent.NamespaceURI)
    $node.InnerText = $Value
    [void]$Parent.AppendChild($node)
    return $node
}

function Write-AssemblyPom {
    [xml]$pom = Get-Content -LiteralPath (Join-Path $repo 'pom.xml') -Raw -Encoding UTF8
    $build = $pom.project.build
    [void](Add-Element $build 'directory' "$root/build")
    [void](Add-Element $build 'sourceDirectory' "$repo/src/main/java")
    [void](Add-Element $build 'testSourceDirectory' "$repo/src/test/java")
    foreach ($kind in @('resources', 'testResources')) {
        $items = Add-Element $build $kind ''
        $itemName = if ($kind -eq 'resources') { 'resource' } else { 'testResource' }
        $relative = if ($kind -eq 'resources') { 'main' } else { 'test' }
        $item = Add-Element $items $itemName ''
        [void](Add-Element $item 'directory' "$repo/src/$relative/resources")
    }
    $compiler = Add-Element $build.plugins 'plugin' ''
    [void](Add-Element $compiler 'groupId' 'org.apache.maven.plugins')
    [void](Add-Element $compiler 'artifactId' 'maven-compiler-plugin')
    [void](Add-Element $compiler 'version' '3.15.0')
    $config = Add-Element $compiler 'configuration' ''
    $includes = Add-Element $config 'testIncludes' ''
    [void](Add-Element $includes 'testInclude' '**/PublicBenchmarkDockerIsolationTest.java')
    # Replace every inherited profile argLine too; do not rely on CLI overriding literal POM values.
    foreach ($node in $pom.SelectNodes("//*[local-name()='argLine']")) {
        $node.InnerText = "-Dfile.encoding=UTF-8 -Djava.io.tmpdir=$root/temp -Duser.home=$root/home -Djunit.jupiter.tempdir.cleanup.mode.default=NEVER"
    }
    $surefire = @($build.plugins.plugin | Where-Object artifactId -eq 'maven-surefire-plugin')[0]
    [void](Add-Element $surefire.configuration 'workingDirectory' $root)
    $pom.Save((Join-Path $root 'offline-pom.xml'))
}

function Add-PipelineRow([string]$Stage, $File, [string]$ProcessStatus, $ExitCode) {
    $row = New-Row $Stage $File.Directory.Name
    $row.processStatus = $ProcessStatus
    $row.exitCode = $ExitCode
    $row.evidence = $File.FullName
    $data = Get-Content -LiteralPath $File.FullName -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($data.backend -ne 'mock' -or $data.scoreEligible -ne $false -or
        $null -eq $data.realProviderCalls -or $data.realProviderCalls -ne 0) {
        throw 'Pipeline evidence must confirm non-score mock execution and zero real-provider calls.'
    }
    Set-Outcome $row $data.verifier
    if ($null -eq $data.verifier) { $row.runStatus = 'not_started'; $row.evalVerdict = 'not_evaluated' }
    $row.details = $data
    $rows.Add($row)
}

function Get-PublicAgentTimeout($Item) {
    if ($null -ne $Item.PSObject.Properties['agentTimeoutSeconds']) {
        $value = $Item.agentTimeoutSeconds
        if (($value -isnot [int] -and $value -isnot [long]) -or $value -le 0) {
            throw 'agentTimeoutSeconds must be a positive JSON integer.'
        }
        return $value
    }
    switch ($Item.instanceId) {
        'google__gson-2479' { return 300 }
        'javaparser__javaparser-4538' { return 300 }
        'projectlombok__lombok-3422' { return 600 }
        'reactivex__rxjava-7597' { return 600 }
        'apache__druid-13704' { return 2400 }
        default { throw 'Unknown public task timeout.' }
    }
}

# Optional operator-owned mapping; it authorizes neither image acquisition nor preparation.
$publicTasks = @([pscustomobject]@{ instanceId = 'google__gson-2479'; taskDir = $task; agentImage = $agentImage; verifierImage = $verifierImage })
if ($PublicTaskManifest) {
    if (-not $PublicMock) { throw '-PublicTaskManifest requires -PublicMock.' }
    Assert-DPath $PublicTaskManifest
    # Windows PowerShell 5.1 emits a JSON array as one pipeline object; unwrap after assignment.
    $publicMapping = Get-Content -LiteralPath $PublicTaskManifest -Raw -Encoding UTF8 | ConvertFrom-Json
    $publicTasks = @($publicMapping)
    $allowedIds = @('google__gson-2479','javaparser__javaparser-4538','projectlombok__lombok-3422','apache__druid-13704','reactivex__rxjava-7597')
    if ($publicTasks.Count -lt 1 -or $publicTasks.Count -gt 5) { throw 'Select 1..5 public tasks explicitly.' }
    $seen = @{}
    foreach ($item in $publicTasks) {
        if ($item.instanceId -notin $allowedIds -or $seen.ContainsKey($item.instanceId)) { throw 'Unknown or duplicate public task.' }
        $seen[$item.instanceId] = $true
        $fields = @($item.PSObject.Properties.Name)
        if (@(@('instanceId','taskDir','agentImage','verifierImage') | Where-Object { $_ -notin $fields }).Count -or
            @($fields | Where-Object { $_ -notin @('instanceId','taskDir','agentImage','verifierImage','agentTimeoutSeconds') }).Count) {
            throw 'Public mapping requires instanceId/taskDir/agentImage/verifierImage and optional agentTimeoutSeconds.'
        }
        [void](Get-PublicAgentTimeout $item)
        Assert-DPath $item.taskDir
        if ([string]::IsNullOrWhiteSpace($item.agentImage) -or [string]::IsNullOrWhiteSpace($item.verifierImage)) { throw 'Explicit local images required.' }
        $yaml = Get-Content -LiteralPath (Join-Path $item.taskDir 'task.yaml')
        if (@($yaml | Where-Object { $_ -eq ('instance_id: ' + $item.instanceId) }).Count -ne 1) { throw 'Task mapping identity mismatch.' }
    }
}
if (@($PublicModes | Select-Object -Unique).Count -ne $PublicModes.Count -or $PublicModes.Count -eq 0) { throw 'Modes must be unique and nonempty.' }

# Validate configuration before creating any output or invoking a child process.
if ([string]::IsNullOrWhiteSpace($JavaHome)) { throw 'Specify -JavaHome or an existing D-drive JAVA_HOME.' }
if ([string]::IsNullOrWhiteSpace($m2)) { throw 'Specify -MavenCache with an existing offline D-drive cache.' }
if (($DockerAcceptance -or ($PublicMock -and -not $PublicTaskManifest)) -and
    [string]::IsNullOrWhiteSpace($task)) { throw 'Specify -PublicTaskDirectory for the Gson task, or -PublicTaskManifest for PublicMock.' }
foreach ($path in @($repo, $root, $m2, $JavaHome)) { Assert-DPath $path }
if ($task) { Assert-DPath $task }
if (-not (Test-Path -LiteralPath $m2 -PathType Container)) { throw 'Configured Maven cache is missing; offline only.' }
if (-not (Test-Path -LiteralPath (Join-Path $JavaHome 'bin/java.exe') -PathType Leaf)) { throw 'Configured Java installation is missing; nothing is installed automatically.' }
New-Item -ItemType Directory -Path $root, "$root/temp", "$root/home", "$root/audit", "$root/python-cache" | Out-Null
$rows = [Collections.Generic.List[object]]::new()
$stages = [ordered]@{ own = [bool]$OwnCases; 'pr-review' = [bool]$PrReview; public = [bool]$PublicMock; docker = [bool]$DockerAcceptance }
foreach ($name in $stages.Keys) {
    $row = New-Row $name 'stage'
    if (-not $stages[$name]) { $row.processStatus = 'not_selected'; $row.reason = 'Not explicitly selected' }
    $rows.Add($row)
}
$saved = @{}
$environment = @{
    TEMP = "$root/temp"; TMP = "$root/temp"; HOME = "$root/home"; USERPROFILE = "$root/home"
    JAVA_HOME = $JavaHome; PATH = "$JavaHome\bin;$env:PATH"
    JAVA_TOOL_OPTIONS = "-Djava.io.tmpdir=$root/temp -Duser.home=$root/home -Dfile.encoding=UTF-8"
    JDK_JAVA_OPTIONS = ''; _JAVA_OPTIONS = ''; MAVEN_ARGS = ''; MAVEN_OPTS = "-Djava.io.tmpdir=$root/temp -Duser.home=$root/home"
    PYTHONDONTWRITEBYTECODE = '1'; PYTHONPYCACHEPREFIX = "$root/python-cache"
    PAICLI_AUDIT_DIR = "$root/audit"; STAGE1H_HOST_SENTINEL = 'synthetic-host-only'
    TAOPLAN_EVAL_LIVE_AUTHORIZED = ''; TAOPLAN_EVAL_API_KEY = ''
}
$wrapperExit = 2
try {
    foreach ($key in $environment.Keys) {
        $saved[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
        [Environment]::SetEnvironmentVariable($key, $environment[$key], 'Process')
    }
    Push-Location $root
    try {
        $java = Join-Path $JavaHome 'bin/java.exe'
        if (-not (Test-Path -LiteralPath $java)) { throw 'Configured Java installation is missing; nothing is installed automatically.' }
        if (-not (Test-Path -LiteralPath $m2)) { throw 'D-drive Maven cache is missing; offline only.' }
        $maven = (Get-Command mvn.cmd -ErrorAction Stop).Source
        $buildRow = New-Row 'assembly' 'offline-package'
        $rows.Add($buildRow)
        Write-AssemblyPom
        $mavenArgs = @('-o', '-B', '-f', "$root/offline-pom.xml", "-Dmaven.repo.local=$m2")
        $buildRow.evidence = "$root/build.log"
        $buildRow.exitCode = Invoke-Logged $maven ($mavenArgs + @('package', '-Dmaven.test.skip=true')) $buildRow.evidence
        $buildRow.processStatus = if ($buildRow.exitCode -eq 0) { 'completed' } else { 'error' }
        $buildRow.runStatus = $buildRow.processStatus
        if ($buildRow.exitCode -ne 0) { throw 'Offline assembly failed; see build.log. No dependencies downloaded.' }
        $jar = "$root/build/tao-plan-agent-1.0-SNAPSHOT.jar"
        foreach ($name in $stages.Keys) {
            if (-not $stages[$name]) { continue }
            $stage = @($rows | Where-Object { $_.stage -eq $name -and $_.id -eq 'stage' })[0]
            try {
                if ($name -in @('own', 'pr-review')) {
                    $python = (Get-Command python.exe -ErrorAction Stop).Source
                    if ($name -eq 'own') {
                        $caseArguments = @('--coding-manifest')
                        $modes = @('react', 'plan', 'team')
                        $timeout = '180'
                    } else {
                        $reviewCases = @(Get-PrReviewCases)
                        $caseArguments = @('--') + @($reviewCases | ForEach-Object path)
                        $modes = @('review')
                        $timeout = '120'
                    }
                    $args = @('-B', "$repo/evaluation/runner/run_trials.py", '--repo', $repo, '--output-root', "$root/$name", '--classpath', $jar,
                        '--backend', 'mock', '--timeout-seconds', $timeout, '--modes') + $modes + @('--repetitions', '1') + $caseArguments
                    $stage.exitCode = Invoke-Logged $python $args "$root/$name.log"
                    $files = @(Get-ChildItem "$root/$name/process-summary-*.json" -ErrorAction SilentlyContinue)
                    if ($files.Count -ne 1) { throw "Missing or ambiguous $name summary." }
                    $stage.evidence = $files[0].FullName
                    $summary = Get-Content -LiteralPath $files[0].FullName -Raw -Encoding UTF8 | ConvertFrom-Json
                    if ($name -eq 'pr-review') {
                        Assert-PrReviewSummary $summary $reviewCases
                    } else {
                        Assert-OwnSummary $summary (Get-OwnExpected)
                    }
                    $stage.details = $summary.summary
                    foreach ($trial in $summary.trials) {
                        $row = New-Row $name ($trial.taskId + '/' + $trial.mode)
                        $row.processStatus = Read-Field $trial 'processStatus' 'unknown'
                        $row.exitCode = $trial.exitCode
                        Set-Outcome $row $trial
                        $row.evidence = $trial.trialDir
                        $rows.Add($row)
                    }
                } else {
                    if ($name -eq 'public') {
                        $stage.exitCode = 0
                        foreach ($item in $publicTasks) {
                            foreach ($mode in $PublicModes) {
                                $trialId = $item.instanceId + '/' + $mode
                                $trialRoot = "$root/public/$($item.instanceId)/$mode"
                                $trial = New-Row 'public' $trialId
                                try {
                                    New-Item -ItemType Directory -Path $trialRoot | Out-Null
                                    $trial.exitCode = Invoke-Logged $java @('-cp', $jar, 'com.paicli.eval.PublicBenchmarkMain',
                                        '--task-dir', $item.taskDir, '--work-dir', $trialRoot, '--mode', 'agent-pipeline-mock',
                                        '--agent-mode', $mode, '--agent-image', $item.agentImage, '--image', $item.verifierImage,
                                        '--agent-timeout-seconds', [string](Get-PublicAgentTimeout $item), '--timeout-seconds', '300') "$trialRoot/process.log"
                                    $files = @(Get-ChildItem "$trialRoot/agent-pipeline-results/*/pipeline-summary.json" -ErrorAction SilentlyContinue)
                                    if ($files.Count -ne 1) { throw 'Missing or ambiguous public pipeline summary.' }
                                    $data = Get-Content -LiteralPath $files[0].FullName -Raw -Encoding UTF8 | ConvertFrom-Json
                                    if ($data.instanceId -ne $item.instanceId -or $data.mode -ne $mode) { throw 'Pipeline identity/mode mismatch.' }
                                    Add-PipelineRow 'public' $files[0] $(if ($trial.exitCode -eq 0) { 'completed' } else { 'error' }) $trial.exitCode
                                    $rows[$rows.Count - 1].id = $trialId
                                    if ($trial.exitCode -ne 0) { $stage.exitCode = 2 }
                                } catch {
                                    $trial.processStatus = if ($null -eq $trial.exitCode) { 'not_started' } else { 'error' }
                                    $trial.errorCategory = 'infra_error'; $trial.reason = $_.Exception.Message
                                    $rows.Add($trial); $stage.exitCode = 2
                                }
                            }
                        }
                        $stage.evidence = "$root/public"
                    } else {
                        $stage.exitCode = Invoke-Logged $maven ($mavenArgs + @('test', '-DskipTests=false',
                            '-Dtest=PublicBenchmarkDockerIsolationTest', '-Dpaicli.public.docker.acceptance=true',
                            "-Dpaicli.public.docker.output=$root/docker", "-Dpaicli.public.docker.task=$task")) "$root/docker.log"
                        $report = "$root/build/surefire-reports/TEST-com.paicli.eval.PublicBenchmarkDockerIsolationTest.xml"
                        $stage.evidence = $report
                        if (-not (Test-Path -LiteralPath $report)) { throw 'Docker acceptance report missing.' }
                        [xml]$xml = Get-Content -LiteralPath $report -Raw -Encoding UTF8
                        $suite = $xml.testsuite
                        $stage.details = @{ tests = [int]$suite.tests; failures = [int]$suite.failures; errors = [int]$suite.errors; skipped = [int]$suite.skipped }
                        $stage.acceptanceResult = if ($stage.exitCode -eq 0 -and [int]$suite.tests -eq 5 -and
                            [int]$suite.failures -eq 0 -and [int]$suite.errors -eq 0 -and [int]$suite.skipped -eq 0) { 'pass' } else { 'fail' }
                        foreach ($testcase in $suite.testcase) {
                            $row = New-Row 'docker-test' $testcase.name
                            $row.processStatus = if ($null -ne $testcase.skipped) { 'skipped' } else { 'completed' }
                            $row.runStatus = $row.processStatus
                            $row.acceptanceResult = if ($row.processStatus -eq 'skipped') { 'not_evaluated' }
                                elseif ($null -ne $testcase.failure -or $null -ne $testcase.error) { 'fail' } else { 'pass' }
                            $row.evidence = $report
                            $rows.Add($row)
                        }
                        foreach ($file in @(Get-ChildItem "$root/docker/mock-e2e-*/agent-pipeline-results/*/pipeline-summary.json" -ErrorAction SilentlyContinue)) {
                            Add-PipelineRow 'docker-candidate' $file 'see_docker_test' $null
                        }
                    }
                }
                $stage.processStatus = if ($stage.exitCode -eq 0) { 'completed' } else { 'error' }
                $stage.runStatus = $stage.processStatus
            } catch {
                $stage.processStatus = if ($null -eq $stage.exitCode) { 'not_started' } else { 'error' }
                $stage.runStatus = 'unknown'
                $stage.errorCategory = 'infra_error'
                $stage.reason = $_.Exception.Message
            }
        }
        $reportSelections = [ordered]@{ own = $stages.own; 'pr-review' = $stages['pr-review']; public = $stages.public; docker = $stages.docker; publicExpected = $publicTasks.Count * $PublicModes.Count }
        $wrapperExit = Get-ReportExit $rows $reportSelections
    } finally { Pop-Location }
} catch {
    foreach ($row in @($rows | Where-Object processStatus -eq 'not_started')) {
        $row.reason = $_.Exception.Message
        $row.errorCategory = 'infra_error'
    }
} finally {
    $report = [ordered]@{
        schemaVersion = 'offline-entry-v1'; backend = $Backend; outputRoot = $root; exitCode = $wrapperExit
        scoreEligible = $false; purpose = 'Offline infrastructure and mock grading; no model quality claim'
        rows = @($rows.ToArray())
    }
    $report | ConvertTo-Json -Depth 30 | Set-Content -LiteralPath "$root/report.json" -Encoding UTF8
    $lines = @('# Offline evaluation', '', 'Process status, candidate grading and infrastructure acceptance are separate. Exit 0 is not proof of a solved public task.', '',
        '| Stage | Item | Process | Exit | Run | Candidate verdict | Infrastructure acceptance | Evidence / reason |',
        '| --- | --- | --- | --- | --- | --- | --- | --- |')
    foreach ($row in $rows) {
        $note = ($row.evidence + ' ' + $row.reason) -replace '\|', '\|' -replace '[\r\n]+', ' '
        $lines += "| $($row.stage) | $($row.id) | $($row.processStatus) | $($row.exitCode) | $($row.runStatus) | $($row.evalVerdict) | $($row.acceptanceResult) | $note |"
    }
    $lines += @('', 'Unselected stages, not-started trials, not-applicable modes, skipped tests and unknown outcomes remain explicit above.',
        'Docker candidate rows are observations inside acceptance tests, not extra standalone trials. See JSON details and source evidence for counts.',
        'Limits remain: operator-reviewed images pinned by local ID, readable Git history, bounded cooperative host collection, limited probes, task-specific preparation and controls required; live providers are not authorized.')
    $lines | Set-Content -LiteralPath "$root/report.md" -Encoding UTF8
    foreach ($key in $saved.Keys) { [Environment]::SetEnvironmentVariable($key, $saved[$key], 'Process') }
    Write-Host "Evidence: $root"
    Write-Host "Wrapper exit: $wrapperExit (0=requested acceptance passed; 1=candidate grading failed; 2=infrastructure/incomplete/unknown)"
}
exit $wrapperExit
