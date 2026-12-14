<#
.SYNOPSIS
    T7 acceptance: prove a Shiori portable package still runs after being moved, keeps its
    shelf/progress, keeps every writable path inside the package, and needs no system JDK.

.DESCRIPTION
    Steps (each asserted, report written at the end):

      1. Structure check: Shiori.exe, runtime/, app/host/, data/, README.txt.
      2. Baseline: snapshot %LOCALAPPDATA%\Tachidesk (files/bytes/latest mtime).
      3. Optional data seed with the packaged runtime + packaged jars (real chain E2E):
         runs `app.shiori.desktop.e2e.RealChainE2EKt` from inside the package so the shelf and
         reading position are written into `<pkg>/data` by the same code the UI uses.
      4. Move the whole folder to a different path (Move-Item).
      5. Start `Shiori.exe` with JAVA_HOME/PATH stripped of any JDK, wait for the window,
         capture a screenshot and the process/WindowTitle.
      6. Assert: window title "Shiori"; data/shiori.db exists in the *moved* folder; host files
         are under data/host; %LOCALAPPDATA%\Tachidesk did not change.
      7. Stop the app and write the report.

.PARAMETER PkgDir
    The assembled package folder (e.g. build/portable/Shiori).

.PARAMETER NewLocation
    Where to move the package for the move test (default: sibling `<pkg>-moved`).

.PARAMETER Report
    Report path (default: docs/evidence/t7/package-verify-report.txt).

.PARAMETER SkipSeed
    Do not seed library data (asserts startup only).

.PARAMETER Screenshot
    PNG path for the shelf screenshot after the move.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$PkgDir,
    [string]$NewLocation,
    [string]$Report = 'docs/evidence/t7/package-verify-report.txt',
    [switch]$SkipSeed,
    [string]$Screenshot = 'docs/evidence/t7/package-shelf-after-move.png'
)

$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
Set-Location $repo

function Full([string]$p) {
    if ([System.IO.Path]::IsPathRooted($p)) { return [System.IO.Path]::GetFullPath($p) }
    return [System.IO.Path]::GetFullPath((Join-Path $repo $p))
}

$pkg = Full $PkgDir
if (-not (Test-Path $pkg)) { throw "package not found: $pkg" }
if (-not $NewLocation) { $NewLocation = "$pkg-moved" }
$moved = Full $NewLocation
$reportPath = Full $Report
$shotPath = Full $Screenshot

$log = New-Object System.Collections.Generic.List[string]
$failures = 0
function Line([string]$s) { $log.Add($s); Write-Host $s }
function Check([string]$name, [bool]$ok, [string]$detail) {
    if ($ok) { Line("PASS  $name  $detail") } else { Line("FAIL  $name  $detail"); $script:failures++ }
}

function Snapshot-Dir([string]$root) {
    if (-not (Test-Path $root)) { return @{ exists = $false; files = 0; bytes = 0; latest = '' } }
    $files = Get-ChildItem -Path $root -Recurse -File -ErrorAction SilentlyContinue
    $sum = ($files | Measure-Object -Property Length -Sum)
    $latest = ($files | Sort-Object LastWriteTime -Descending | Select-Object -First 1)
    return @{
        exists = $true
        files  = $sum.Count
        bytes  = $sum.Sum
        latest = if ($latest) { $latest.FullName + '@' + $latest.LastWriteTime.ToString('o') } else { '' }
    }
}

function Snapshot-Tachidesk { Snapshot-Dir (Join-Path $env:LOCALAPPDATA 'Tachidesk') }

Line "T7 package verification"
Line "timestamp=$((Get-Date).ToString('o'))"
Line "package=$pkg"
Line "movedTo=$moved"
Line ''

# 1 --- structure ------------------------------------------------------------------------
foreach ($rel in @('Shiori.exe', 'runtime', 'app', 'app\host\classpath.txt', 'data', 'data\extensions', 'README.txt')) {
    Check "structure:$rel" (Test-Path (Join-Path $pkg $rel)) ''
}
$hostCp = Get-Content (Join-Path $pkg 'app\host\classpath.txt') | Where-Object { $_.Trim() -ne '' }
Check 'host-classpath:suwayomi-last' ($hostCp[-1] -match 'suwayomi') "last=$($hostCp[-1])"
Check 'host-classpath:shiori-first' ($hostCp[0] -match 'source-api|core-common|source-host') "first=$($hostCp[0])"
$uiCfg = Get-Content (Join-Path $pkg 'app\Shiori.cfg')
Check 'ui-cfg:no-android-jars' (-not ($uiCfg | Where-Object { $_ -match 'suwayomi|androidcompat' })) ''

# 2 --- baseline -------------------------------------------------------------------------
$before = Snapshot-Tachidesk
$appdataRoot = Join-Path $env:APPDATA 'Shiori'
$appdataBefore = Snapshot-Dir $appdataRoot
Line "tachideskBefore files=$($before.files) bytes=$($before.bytes) latest=$($before.latest)"
Line "appdataBefore exists=$($appdataBefore.exists) files=$($appdataBefore.files) bytes=$($appdataBefore.bytes)"

# 3 --- seed library data with the packaged runtime --------------------------------------
$dataDir = Join-Path $pkg 'data'
if (-not $SkipSeed) {
    $javaExe = Join-Path $pkg 'runtime\bin\java.exe'
    Check 'seed:java-exe' (Test-Path $javaExe) $javaExe
    $uiClasspath = (Get-Content (Join-Path $pkg 'app\Shiori.cfg') |
        Where-Object { $_ -match '^app\.classpath=' } |
        ForEach-Object { ($_ -replace '^app\.classpath=\$APPDIR\\', '') } |
        Where-Object { $_.Trim() -ne '' } |
        ForEach-Object { Join-Path (Join-Path $pkg 'app') $_ }) -join ';'
    $seedReport = Join-Path $dataDir 'e2e-seed-report.txt'
    Line 'seed: running packaged RealChainE2E (real network, real extensions, real SQLite)'
    $seedArgs = @(
        "-Dfile.encoding=UTF-8",
        "-Dshiori.e2e.dataDir=$dataDir",
        "-Dshiori.e2e.report=$seedReport",
        "-Djpackage.app-path=$(Join-Path $pkg 'Shiori.exe')",
        "-cp", $uiClasspath,
        'app.shiori.desktop.e2e.RealChainE2EKt'
    )
    $seedProc = Start-Process -FilePath $javaExe -ArgumentList $seedArgs -NoNewWindow -Wait -PassThru -WorkingDirectory $pkg
    Check 'seed:exit-code' ($seedProc.ExitCode -eq 0) "exit=$($seedProc.ExitCode) report=$seedReport"
    if (Test-Path $seedReport) {
        Get-Content $seedReport | Select-Object -Last 12 | ForEach-Object { Line "  seed| $_" }
        # RealChainE2E runs in a timestamped profile so "restart" is honest; the product opens
        # <data>/shiori.db directly. Promote the newest profile so the shelf the UI reads is the
        # one the packaged runtime just wrote.
        $profileDir = Get-ChildItem -LiteralPath $dataDir -Directory -Filter 'run-*' -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending |
            Select-Object -First 1
        if ($profileDir) {
            Line "seed: promoting $($profileDir.FullName) -> $dataDir"
            Get-ChildItem -LiteralPath $profileDir.FullName -Force | ForEach-Object {
                Copy-Item -LiteralPath $_.FullName -Destination $dataDir -Recurse -Force
            }
            Check 'seed:promoted-db' (Test-Path (Join-Path $dataDir 'databases\shiori.db')) 'data\databases\shiori.db'
        } else {
            Check 'seed:promoted-db' $false 'no run-* profile directory found'
        }
    }
}

# 4 --- move -----------------------------------------------------------------------------
if (Test-Path $moved) {
    throw "move target already exists: $moved — delete that directory first."
}
$movedParent = Split-Path $moved -Parent
if ($movedParent -and -not (Test-Path $movedParent)) { New-Item -ItemType Directory -Force -Path $movedParent | Out-Null }
Move-Item -LiteralPath $pkg -Destination $moved
Check 'move:executable-exists' (Test-Path (Join-Path $moved 'Shiori.exe')) $moved
Check 'move:data-followed' (Test-Path (Join-Path $moved 'data\databases\shiori.db')) 'data\shiori.db moved with the folder'

# 5 --- start with no JDK ----------------------------------------------------------------
$savedJavaHome = $env:JAVA_HOME
$savedPath = $env:PATH
$env:JAVA_HOME = ''
$env:PATH = (($savedPath -split ';') | Where-Object { $_ -and ($_ -notmatch 'java|jdk|jre') }) -join ';'
Line "startEnv JAVA_HOME='' PATH-without-java"
$exe = Join-Path $moved 'Shiori.exe'
$proc = Start-Process -FilePath $exe -WorkingDirectory $moved -PassThru
Start-Sleep -Seconds 20

$app = Get-Process -Id $proc.Id -ErrorAction SilentlyContinue
Check 'start:process-alive' ($null -ne $app) "pid=$($proc.Id)"
$windowOwner = Get-Process | Where-Object { $_.MainWindowTitle -eq 'Shiori' } | Select-Object -First 1
Check 'start:window-title' ($null -ne $windowOwner) "pid=$($windowOwner.Id) title=$($windowOwner.MainWindowTitle)"

# screenshot (DPI aware) of the primary screen, app is brought to front first
Add-Type -AssemblyName System.Drawing
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public class T7Win {
    [DllImport("user32.dll")] public static extern bool SetProcessDPIAware();
    [DllImport("user32.dll")] public static extern bool SetWindowPos(IntPtr hWnd, IntPtr after, int x, int y, int cx, int cy, uint flags);
    [DllImport("user32.dll")] public static extern bool BringWindowToTop(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hWnd);
}
'@
[T7Win]::SetProcessDPIAware() | Out-Null
if ($windowOwner) {
    $h = $windowOwner.MainWindowHandle
    [T7Win]::SetWindowPos($h, [IntPtr](-1), 4, 4, 1400, 960, 0x0040) | Out-Null
    [T7Win]::BringWindowToTop($h) | Out-Null
    [T7Win]::SetForegroundWindow($h) | Out-Null
}
Start-Sleep -Seconds 3
$shotDir = [System.IO.Path]::GetDirectoryName($shotPath)
if ($shotDir -and -not (Test-Path $shotDir)) { New-Item -ItemType Directory -Force -Path $shotDir | Out-Null }
$bmp = New-Object System.Drawing.Bitmap 1400, 960
$g = [System.Drawing.Graphics]::FromImage($bmp)
$g.CopyFromScreen(4, 4, 0, 0, (New-Object System.Drawing.Size 1400, 960))
$bmp.Save($shotPath, [System.Drawing.Imaging.ImageFormat]::Png)
$g.Dispose(); $bmp.Dispose()
Line "screenshot=$shotPath"

# 6 --- assertions after move ------------------------------------------------------------
$movedData = Join-Path $moved 'data'
Check 'data:db-in-package' (Test-Path (Join-Path $movedData 'databases\shiori.db')) 'data\databases\shiori.db'
Check 'data:log-in-package' (Test-Path (Join-Path $movedData 'logs\shiori.log')) 'data\logs\shiori.log'
$appdataAfter = Snapshot-Dir $appdataRoot
Check 'data:appdata-untouched' ($appdataAfter.files -eq $appdataBefore.files -and $appdataAfter.bytes -eq $appdataBefore.bytes) "before=$($appdataBefore.files)/$($appdataBefore.bytes) after=$($appdataAfter.files)/$($appdataAfter.bytes)"

$after = Snapshot-Tachidesk
Line "tachideskAfter files=$($after.files) bytes=$($after.bytes) latest=$($after.latest)"
Check 'host:tachidesk-untouched' ($after.files -eq $before.files -and $after.bytes -eq $before.bytes) "before=$($before.files)/$($before.bytes) after=$($after.files)/$($after.bytes)"

# log line proving the resolved data dir (README/About/log consistency)
$logFile = Join-Path $movedData 'logs\shiori.log'
if (Test-Path $logFile) {
    $dataLine = Get-Content $logFile | Where-Object { $_ -match 'dataDir=' } | Select-Object -Last 1
    Line "log:dataDirLine=$dataLine"
    Check 'log:dataDir-matches-package' ($dataLine -and $dataLine.Contains('mode=portable')) "$dataLine"
}

# 7 --- stop -----------------------------------------------------------------------------
Get-Process -Id $proc.Id -ErrorAction SilentlyContinue | ForEach-Object { $_.CloseMainWindow() | Out-Null }
Start-Sleep -Seconds 3
Get-Process -Id $proc.Id -ErrorAction SilentlyContinue | Stop-Process -Force
$env:JAVA_HOME = $savedJavaHome
$env:PATH = $savedPath

# 8 --- packaged smoke: exercises the out-of-process host from the MOVED package -------------
# The normal launch shows the shelf but never asks the host for sources, so the host's own data
# directory is only created once something calls listSources(). A smoke run does exactly that and
# then exits by itself; the extra -D options live in a temporary copy of Shiori.cfg.
$cfgPath = Join-Path $moved 'app\Shiori.cfg'
$cfgBackup = Get-Content $cfgPath -Raw
$smokeReport = Join-Path $movedData 'smoke-report.txt'
$cfgLines = New-Object System.Collections.Generic.List[string]
$cfgLines.AddRange([string[]](Get-Content $cfgPath))
$javaOpts = @("-Dshiori.smokeTest=true", "-Dshiori.smokeReport=$smokeReport")
$optIndex = $cfgLines.IndexOf('[JavaOptions]')
if ($optIndex -ge 0) {
    $insertAt = $optIndex + 1
    foreach ($opt in $javaOpts) { $cfgLines.Insert($insertAt, "java-options=$opt"); $insertAt++ }
} else {
    $cfgLines.Add('[JavaOptions]')
    foreach ($opt in $javaOpts) { $cfgLines.Add("java-options=$opt") }
}
$cfgLines | Set-Content -Path $cfgPath -Encoding utf8
Line 'smoke: starting moved Shiori.exe with -Dshiori.smokeTest=true (triggers listSources -> host)'
$smokeProc = Start-Process -FilePath $exe -WorkingDirectory $moved -PassThru
$deadline = (Get-Date).AddSeconds(150)
while ((Get-Date) -lt $deadline -and -not (Test-Path $smokeReport)) { Start-Sleep -Seconds 2 }
Start-Sleep -Seconds 2
Get-Process -Id $smokeProc.Id -ErrorAction SilentlyContinue | Stop-Process -Force
Set-Content -Path $cfgPath -Value $cfgBackup -Encoding utf8
if (Test-Path $smokeReport) {
    Get-Content $smokeReport | ForEach-Object { Line "  smoke| $_" }
    $smokeText = Get-Content $smokeReport -Raw
    $sourcesMatch = [regex]::Match($smokeText, 'sources=(-?\d+)')
    $sources = if ($sourcesMatch.Success) { [int]$sourcesMatch.Groups[1].Value } else { -999 }
    Check 'smoke:source-count-positive' ($sources -gt 0) "sources=$sources"
    Check 'smoke:dataDir-portable' ($smokeText -match 'dataDirMode=portable') ''
    Check 'host:out-of-process' ($smokeText -match 'hostProcess=out-of-process') ''
} else {
    Check 'smoke:report-written' $false "no report at $smokeReport"
}
Check 'data:host-in-package' (Test-Path (Join-Path $movedData 'host')) 'data\host'
$hostFiles = Get-ChildItem (Join-Path $movedData 'host') -Recurse -File -ErrorAction SilentlyContinue
Check 'data:host-has-files' ($hostFiles.Count -gt 0) "hostFiles=$($hostFiles.Count)"

Line ''
Line "result=$(if ($failures -eq 0) { 'PASS' } else { 'FAIL' })"
Line "failures=$failures"
$reportDir = [System.IO.Path]::GetDirectoryName($reportPath)
if ($reportDir -and -not (Test-Path $reportDir)) { New-Item -ItemType Directory -Force -Path $reportDir | Out-Null }
$log | Set-Content -Path $reportPath -Encoding utf8
Line "report=$reportPath"
if ($failures -ne 0) { exit 1 }

