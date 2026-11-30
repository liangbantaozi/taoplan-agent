#requires -Version 5.1
$ErrorActionPreference = 'Stop'
$scriptPath = Join-Path $PSScriptRoot 'run_offline_evaluation.ps1'
$tokens = $null; $errors = $null
$ast = [Management.Automation.Language.Parser]::ParseFile($scriptPath, [ref]$tokens, [ref]$errors)
if ($errors.Count) { throw 'Offline wrapper parse failed.' }
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$parameters = @($ast.ParamBlock.Parameters | ForEach-Object { $_.Name.VariablePath.UserPath })
foreach ($name in @('OutputBase','MavenCache','PublicTaskDirectory','JavaHome')) {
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
    @{ PublicMock=$true; JavaHome=$repo; MavenCache=$repo; PublicTaskDirectory='' },
    @{ DockerAcceptance=$true; JavaHome=$repo; MavenCache=$repo; PublicTaskDirectory='' }
)
foreach ($arguments in $cases) {
    $rejected = $false
    try { & $scriptPath @arguments } catch { $rejected = $true }
    if (-not $rejected) { throw 'Invalid configuration accepted.' }
}
Write-Output 'PASS: parse, required parameters, D-path validation and six pre-execution rejection cases.'
