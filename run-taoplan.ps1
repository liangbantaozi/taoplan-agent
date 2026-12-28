param(
    [Parameter(Position = 0, ValueFromRemainingArguments = $true)]
    [string[]]$AppArgs,

    [ValidateSet('inline', 'lanterna', 'plain')]
    [string]$Renderer = 'inline',

    [switch]$NoColor
)

function Get-JavaMajorVersion {
    param([Parameter(Mandatory = $true)][string]$JavaPath)

    try {
        $versionText = (& $JavaPath -version 2>&1 | Out-String)
    } catch {
        return $null
    }

    $match = [regex]::Match($versionText, 'version\s+"(?<major>\d+)(?:\.(?<minor>\d+))?')
    if (-not $match.Success) {
        return $null
    }

    $major = [int]$match.Groups['major'].Value
    if ($major -eq 1 -and $match.Groups['minor'].Success) {
        return [int]$match.Groups['minor'].Value
    }
    return $major
}

$projectRoot = $PSScriptRoot
[xml]$pom = Get-Content -LiteralPath (Join-Path $projectRoot 'pom.xml') -Raw -Encoding UTF8
$jarFile = Join-Path $projectRoot "target\$($pom.project.artifactId)-$($pom.project.version).jar"
$runtimeHome = Join-Path $projectRoot '.home'
$runtimeTemp = Join-Path $projectRoot 'tmp\runtime'

$javaCandidates = @()
if (-not [string]::IsNullOrWhiteSpace($env:JAVA_HOME)) {
    $javaCandidates += [pscustomobject]@{
        Source = 'JAVA_HOME'
        Home = $env:JAVA_HOME
        Executable = Join-Path $env:JAVA_HOME 'bin\java.exe'
    }
}

$pathJava = Get-Command java.exe -ErrorAction SilentlyContinue
if ($null -ne $pathJava) {
    $pathJavaHome = Split-Path (Split-Path $pathJava.Source -Parent) -Parent
    $javaCandidates += [pscustomobject]@{
        Source = 'PATH'
        Home = $pathJavaHome
        Executable = $pathJava.Source
    }
}

if (-not [string]::IsNullOrWhiteSpace($env:TAOPLAN_JDK_HOME)) {
    $javaCandidates += [pscustomobject]@{
        Source = 'TAOPLAN_JDK_HOME'
        Home = $env:TAOPLAN_JDK_HOME
        Executable = Join-Path $env:TAOPLAN_JDK_HOME 'bin\java.exe'
    }
}

$selectedJava = $null
foreach ($candidate in $javaCandidates) {
    if (-not (Test-Path -LiteralPath $candidate.Executable -PathType Leaf)) {
        continue
    }
    $majorVersion = Get-JavaMajorVersion -JavaPath $candidate.Executable
    if ($null -ne $majorVersion -and $majorVersion -ge 17) {
        $selectedJava = [pscustomobject]@{
            Source = $candidate.Source
            Home = $candidate.Home
            Executable = $candidate.Executable
            MajorVersion = $majorVersion
        }
        break
    }
}

if ($null -eq $selectedJava) {
    throw 'Java 17+ not found. Set JAVA_HOME to a JDK 17+ installation or add java.exe to PATH.'
}
if (-not (Test-Path -LiteralPath $jarFile -PathType Leaf)) {
    throw "Jar not found: $jarFile. Run mvn package first."
}

$jdkHome = $selectedJava.Home
$javaExe = $selectedJava.Executable
Write-Host "Using Java $($selectedJava.MajorVersion) from $($selectedJava.Source): $javaExe"

New-Item -ItemType Directory -Force -Path $runtimeHome, $runtimeTemp | Out-Null

# Keep the terminal and Java process on UTF-8 for CJK and symbol rendering.
chcp 65001 | Out-Null
$utf8 = [System.Text.UTF8Encoding]::new($false)
[Console]::InputEncoding = $utf8
[Console]::OutputEncoding = $utf8
$OutputEncoding = $utf8

$env:JAVA_HOME = $jdkHome
$env:Path = "$jdkHome\bin;$env:Path"
$env:TEMP = $runtimeTemp
$env:TMP = $runtimeTemp

# Keep the standard Windows startup deterministic. Do not let renderer/color
# variables left in the parent PowerShell silently downgrade the interface.
$env:PAICLI_RENDERER = $Renderer
if ($NoColor) {
    $env:NO_COLOR = '1'
} else {
    Remove-Item Env:NO_COLOR -ErrorAction SilentlyContinue
}
if ($Renderer -eq 'inline' -and $env:TERM -eq 'dumb') {
    Remove-Item Env:TERM -ErrorAction SilentlyContinue
}

# Isolate all user-home based TaoPlanAgent state from the original PaiCLI project.
& $javaExe '-Dfile.encoding=UTF-8' "-Duser.home=$runtimeHome" '-jar' $jarFile @AppArgs
