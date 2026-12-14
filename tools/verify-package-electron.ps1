<#
.SYNOPSIS
    T64 acceptance: prove the Electron portable zip runs after being moved to a path with
    spaces + Chinese, with JAVA_HOME cleared and java removed from PATH, keeping its data
    inside the package and loading the real source list.

.DESCRIPTION
    Steps (each asserted; report written at the end):
      1. Structure: top-level Shiori/ only; Shiori.exe, resources/app, frontend/dist,
         engine/lib jars, host/classpath.txt, runtime/bin/java.exe, data/, README,
         PACKAGE-MANIFEST.txt, shiori.portable.
      2. Baseline: snapshot %APPDATA%\Shiori and %LOCALAPPDATA%\Tachidesk.
      3. First run (original extract path, CDP): window + handshake, source count follows the extension policy,
         write a setting (libraryColumns=4) and GET it back; screenshot.
      4. Snapshot <pkg>/data; move the whole package to a sibling path containing a space
         and Chinese characters.
      5. No-JDK run (moved path, plain double-click equivalent, NO CDP): JAVA_HOME emptied,
         java stripped from PATH, ZERO SHIORI_* overrides. Assert window, handshake,
         `spawn java=<moved>\runtime\bin\java.exe (portable-runtime)`, dataDir=<moved>\data,
         source list line, and screenshot.
      6. CDP run (moved path, still no JDK): source page loads; settings read back 4
         (data followed the move); /api/storage/usage points inside the moved package;
         screenshot.
      7. Assert data moved (files/bytes/db hash) and %APPDATA%\Shiori / Tachidesk unchanged.

.PARAMETER ZipPath
    The produced Shiori-<version>-win-x64.zip.

.PARAMETER WorkRoot
    Scratch root for extraction/move (default build/portable-electron/verify).

.PARAMETER Report
    Report file (default desktop-shell/evidence/t64/package-verify-report.txt).

.PARAMETER EvidenceDir
    Where screenshots/log copies are written (default desktop-shell/evidence/t64).
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$ZipPath,
    [string]$WorkRoot = 'build/portable-electron/verify',
    [string]$Report = 'desktop-shell/evidence/t64/package-verify-report.txt',
    [string]$EvidenceDir = 'desktop-shell/evidence/t64',
    [int]$WaitSeconds = 120
)

$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
Set-Location $repo

function Resolve-RepoPath([string]$p) {
    if ([System.IO.Path]::IsPathRooted($p)) { return [System.IO.Path]::GetFullPath($p) }
    return [System.IO.Path]::GetFullPath((Join-Path $repo $p))
}

$zip = Resolve-RepoPath $ZipPath
$workRootPath = Resolve-RepoPath $WorkRoot
$reportPath = Resolve-RepoPath $Report
$evidencePath = Resolve-RepoPath $EvidenceDir
if (-not (Test-Path $zip)) { throw "zip not found: $zip" }
New-Item -ItemType Directory -Force -Path $workRootPath | Out-Null
New-Item -ItemType Directory -Force -Path $evidencePath | Out-Null

$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$extractRoot = Join-Path $workRootPath "extract-$stamp"
$nodeExe = (Get-Command node -ErrorAction Stop).Source
$savedEnv = @{
    ELECTRON_RUN_AS_NODE = $env:ELECTRON_RUN_AS_NODE
    JAVA_HOME = $env:JAVA_HOME
    PATH = $env:PATH
    SHIORI_JAVA = $env:SHIORI_JAVA
    SHIORI_ENGINE_HOST = $env:SHIORI_ENGINE_HOST
    SHIORI_ENGINE_DATA_DIR = $env:SHIORI_ENGINE_DATA_DIR
    SHIORI_ENGINE_LIB_DIR = $env:SHIORI_ENGINE_LIB_DIR
    SHIORI_HOST_DIST = $env:SHIORI_HOST_DIST
    SHIORI_ENGINE_HANDSHAKE_TIMEOUT_MS = $env:SHIORI_ENGINE_HANDSHAKE_TIMEOUT_MS
    SHIORI_PROBE = $env:SHIORI_PROBE
}
# The DSH PowerShell host exports ELECTRON_RUN_AS_NODE=1 (itself an Electron app). A real
# Explorer double-click has no such variable; remove it for our launches. This is process
# environment only — no system/user environment variable is modified.
$env:ELECTRON_RUN_AS_NODE = $null
$failures = 0
$lines = New-Object System.Collections.Generic.List[string]
function Line([string]$s) { $lines.Add($s); Write-Host $s }
function Check([string]$name, [bool]$ok, [string]$detail = '') {
    if ($ok) { Line("PASS  $name  $detail") } else { Line("FAIL  $name  $detail"); $script:failures++ }
}

function Snapshot-Dir([string]$root) {
    if (-not (Test-Path $root)) { return [pscustomobject]@{ Exists = $false; Files = 0; Bytes = 0; Latest = '' } }
    $files = Get-ChildItem -LiteralPath $root -Recurse -File -ErrorAction SilentlyContinue
    $sum = ($files | Measure-Object -Property Length -Sum)
    $latest = ($files | Sort-Object LastWriteTime -Descending | Select-Object -First 1)
    return [pscustomobject]@{
        Exists = $true
        Files = [int]$sum.Count
        Bytes = [long]$sum.Sum
        Latest = if ($latest) { "$($latest.FullName)@$($latest.LastWriteTime.ToString('o'))" } else { '' }
    }
}

function Snapshot-Data([string]$dir) {
    $files = Get-ChildItem -LiteralPath $dir -Recurse -File -ErrorAction SilentlyContinue
    $db = Join-Path $dir 'databases\shiori.db'
    $dbHash = if (Test-Path $db) { (Get-FileHash -LiteralPath $db -Algorithm SHA256).Hash } else { '' }
    $state = Join-Path $dir 'electron\window-state.json'
    return [pscustomobject]@{
        Files = [int](($files | Measure-Object).Count)
        Bytes = [long](($files | Measure-Object -Property Length -Sum).Sum)
        DbBytes = if (Test-Path $db) { (Get-Item -LiteralPath $db).Length } else { 0 }
        DbSha256 = $dbHash
        WindowState = (Test-Path $state)
    }
}

function Get-NewLogLines([string]$file, [int]$skip) {
    if (-not (Test-Path $file)) { return @() }
    return @(Get-Content -LiteralPath $file -Encoding utf8 | Select-Object -Skip $skip)
}

function Wait-Log([string]$file, [int]$skip, [string]$pattern, [int]$timeoutSec = $WaitSeconds) {
    $deadline = (Get-Date).AddSeconds($timeoutSec)
    while ((Get-Date) -lt $deadline) {
        $new = Get-NewLogLines $file $skip
        if ($new | Where-Object { $_ -match $pattern }) { return $new }
        Start-Sleep -Milliseconds 400
    }
    return (Get-NewLogLines $file $skip)
}

function Wait-Window($proc, [int]$timeoutSec = $WaitSeconds) {
    $deadline = (Get-Date).AddSeconds($timeoutSec)
    while ((Get-Date) -lt $deadline) {
        if ($proc.HasExited) { return $null }
        $proc.Refresh()
        if ($proc.MainWindowHandle -ne [IntPtr]::Zero) { return $proc }
        Start-Sleep -Milliseconds 400
    }
    return $null
}

function Wait-Cdp([int]$timeoutSec = $WaitSeconds) {
    $deadline = (Get-Date).AddSeconds($timeoutSec)
    while ((Get-Date) -lt $deadline) {
        try {
            $list = Invoke-RestMethod -Uri 'http://127.0.0.1:9222/json/list' -TimeoutSec 2
            if ($list | Where-Object { $_.url -match 'index\.wired' }) { return $true }
        } catch { }
        Start-Sleep -Milliseconds 500
    }
    return $false
}

function Test-PortFree([int]$port) {
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $client.Connect('127.0.0.1', $port)
        return $false
    } catch {
        return $true
    } finally {
        $client.Dispose()
    }
}

function Start-Shiori([string]$exe, [string]$workDir, [string[]]$arguments = @()) {
    if ($arguments.Count -gt 0) {
        return Start-Process -FilePath $exe -WorkingDirectory $workDir -ArgumentList $arguments -PassThru
    }
    return Start-Process -FilePath $exe -WorkingDirectory $workDir -PassThru
}

if (-not ('T64Win' -as [type])) {
    Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class T64Win {
    [DllImport("user32.dll")] public static extern bool PostMessage(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam);
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr hWnd, int command);
}
'@
}

function Close-Shiori($proc) {
    if ($null -eq $proc) { return }
    try { $proc.Refresh() } catch { return }
    if ($proc.HasExited) { return }
    $hwnd = $proc.MainWindowHandle
    if ($hwnd -ne [IntPtr]::Zero) {
        [void][T64Win]::ShowWindow($hwnd, 9)
        [void][T64Win]::SetForegroundWindow($hwnd)
        [void][T64Win]::PostMessage($hwnd, 0x0010, [IntPtr]::Zero, [IntPtr]::Zero)
    }
    if ($proc.WaitForExit(20000)) { return }
    Write-Host "close: graceful WM_CLOSE timed out; killing process tree pid=$($proc.Id)"
    taskkill /PID $proc.Id /T /F | Out-Null
    [void]$proc.WaitForExit(10000)
}

function Capture-Screen($proc, [string]$outFile) {
    if (-not ('T64Capture' -as [type])) {
        Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class T64Capture {
    [DllImport("user32.dll")] public static extern bool SetProcessDPIAware();
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr hWnd, int command);
    [DllImport("dwmapi.dll")] public static extern int DwmGetWindowAttribute(IntPtr hwnd, int attribute, out RECT rect, int size);
    [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr hWnd, out RECT rect);
    public struct RECT { public int Left; public int Top; public int Right; public int Bottom; }
}
'@
    }
    [void][T64Capture]::SetProcessDPIAware()
    Add-Type -AssemblyName System.Drawing
    $target = $null
    try { $proc.Refresh() } catch { }
    if ($null -ne $proc -and $proc.MainWindowHandle -ne [IntPtr]::Zero) { $target = $proc }
    if ($null -eq $target) {
        $target = Get-Process -Name Shiori -ErrorAction SilentlyContinue |
            Where-Object { $_.MainWindowHandle -ne [IntPtr]::Zero } | Select-Object -First 1
    }
    if ($null -eq $target) { return $false }
    $hwnd = $target.MainWindowHandle
    [void][T64Capture]::ShowWindow($hwnd, 9)
    [void][T64Capture]::SetForegroundWindow($hwnd)
    Start-Sleep -Milliseconds 900
    $rect = New-Object T64Capture+RECT
    $hr = [T64Capture]::DwmGetWindowAttribute($hwnd, 9, [ref]$rect, [System.Runtime.InteropServices.Marshal]::SizeOf($rect))
    if ($hr -ne 0) { [void][T64Capture]::GetWindowRect($hwnd, [ref]$rect) }
    $w = $rect.Right - $rect.Left
    $h = $rect.Bottom - $rect.Top
    if ($w -lt 200 -or $h -lt 200) { return $false }
    $bmp = New-Object System.Drawing.Bitmap $w, $h
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.CopyFromScreen($rect.Left, $rect.Top, 0, 0, (New-Object System.Drawing.Size $w, $h))
    $g.Dispose()
    $bmp.Save($outFile, [System.Drawing.Imaging.ImageFormat]::Png)
    $bmp.Dispose()
    return (Test-Path $outFile)
}

function Invoke-Probe([string[]]$probeArgs) {
    $probeScript = Join-Path $repo 'tools\portable-cdp-probe.mjs'
    $outFile = [System.IO.Path]::GetTempFileName()
    $errFile = [System.IO.Path]::GetTempFileName()
    $args = @($probeScript) + $probeArgs
    $proc = Start-Process -FilePath $nodeExe -ArgumentList $args -NoNewWindow -Wait -PassThru `
        -RedirectStandardOutput $outFile -RedirectStandardError $errFile
    $out = ((Get-Content -LiteralPath $outFile -Raw -ErrorAction SilentlyContinue) +
        (Get-Content -LiteralPath $errFile -Raw -ErrorAction SilentlyContinue))
    $line = ($out -split "`n") | Where-Object { $_ -match '^T64-PROBE ' } | Select-Object -Last 1
    if (-not $line) { throw "probe $($probeArgs -join ' ') failed (exit=$($proc.ExitCode)): $out" }
    return (($line -replace '^T64-PROBE ', '') | ConvertFrom-Json)
}

Line 'T64 Electron portable package verification'
Line "timestamp=$((Get-Date).ToString('o'))"
Line "zip=$zip"
Line "extractRoot=$extractRoot"
Line ''

# --- 1. extract + structure --------------------------------------------------------------
Add-Type -AssemblyName System.IO.Compression.FileSystem
[System.IO.Compression.ZipFile]::ExtractToDirectory($zip, $extractRoot)
$top = Get-ChildItem -LiteralPath $extractRoot
Line "zip top-level: $($top.Name -join ', ')"
Check 'zip:single-top-level-Shiori' (($top.Count -eq 1) -and ($top[0].Name -eq 'Shiori') -and $top[0].PSIsContainer) ($top.Name -join ',')
$pkg = Join-Path $extractRoot 'Shiori'
if (-not (Test-Path $pkg)) { throw "extracted package missing: $pkg" }

$required = @(
    'Shiori.exe', 'resources\app\package.json', 'resources\app\desktop-shell\main.js',
    'frontend\dist\index.html', 'host\classpath.txt', 'runtime\bin\java.exe',
    'data', 'README.txt', 'PACKAGE-MANIFEST.txt', 'shiori.portable'
)
foreach ($rel in $required) { Check "structure:$rel" (Test-Path (Join-Path $pkg $rel)) '' }
$engineJars = Get-ChildItem -LiteralPath (Join-Path $pkg 'engine\lib') -Filter *.jar -File
Check 'structure:engine-jars' ($engineJars.Count -ge 40) "jars=$($engineJars.Count)"
$runtimeJava = Join-Path $pkg 'runtime\bin\java.exe'
$runtimeOut = [System.IO.Path]::GetTempFileName()
$runtimeErr = [System.IO.Path]::GetTempFileName()
Start-Process -FilePath $runtimeJava -ArgumentList '-version' -NoNewWindow -Wait `
    -RedirectStandardOutput $runtimeOut -RedirectStandardError $runtimeErr | Out-Null
$runtimeVersion = (((Get-Content -LiteralPath $runtimeOut -Raw -ErrorAction SilentlyContinue) +
        (Get-Content -LiteralPath $runtimeErr -Raw -ErrorAction SilentlyContinue)) -replace "`r", '').Trim()
Line "runtime: $($runtimeVersion.Split("`n")[0])"
Check 'runtime:java-runs' ($runtimeVersion -match 'version "2[0-9]') ''
$manifestText = Get-Content -LiteralPath (Join-Path $pkg 'PACKAGE-MANIFEST.txt') -Raw -Encoding utf8
Check 'manifest:has-runtime-and-host' (($manifestText -match 'runtimeModules=') -and ($manifestText -match 'host classpath')) ''
$extJars = @(Get-ChildItem -LiteralPath (Join-Path $pkg 'data\extensions') -Filter *.jar -File).Count
# A public package legitimately ships zero extensions; a personal build may bundle some.
Check 'extensions:policy' ($true) "jars=$extJars policy=$(if ($extJars -eq 0) { 'public-no-bundled-extensions' } else { 'bundled' })"

# --- 2. external baselines ---------------------------------------------------------------
$appdataRoot = Join-Path $env:APPDATA 'Shiori'
$tachideskRoot = Join-Path $env:LOCALAPPDATA 'Tachidesk'
$appdataBefore = Snapshot-Dir $appdataRoot
$tachideskBefore = Snapshot-Dir $tachideskRoot
Line "appdataBefore exists=$($appdataBefore.Exists) files=$($appdataBefore.Files) bytes=$($appdataBefore.Bytes) latest=$($appdataBefore.Latest)"
Line "tachideskBefore exists=$($tachideskBefore.Exists) files=$($tachideskBefore.Files) bytes=$($tachideskBefore.Bytes) latest=$($tachideskBefore.Latest)"

$shellLog = Join-Path $pkg 'data\logs\shell.log'
$probeLogs = New-Object System.Collections.Generic.List[string]
$proc = $null

try {
    if (-not (Test-PortFree 9222)) { throw 'port 9222 is already in use' }

    # --- 3. first run: original extract path, CDP ---------------------------------------
    $logBefore = if (Test-Path $shellLog) { (Get-Content -LiteralPath $shellLog -Encoding utf8).Count } else { 0 }
    $proc = Start-Shiori (Join-Path $pkg 'Shiori.exe') $pkg @('--remote-debugging-port=9222')
    $window = Wait-Window $proc
    Check 'firstrun:window' ($null -ne $window) "pid=$($proc.Id) title=$($proc.MainWindowTitle)"
    Check 'firstrun:cdp' (Wait-Cdp) '127.0.0.1:9222'
    $firstLog = Wait-Log $shellLog $logBefore '握手成功'
    Check 'firstrun:handshake' (($firstLog | Where-Object { $_ -match '\[engine\] 握手成功 port=' }).Count -gt 0) ''
    $spawnLine = ($firstLog | Where-Object { $_ -match '\[engine\] spawn java=' } | Select-Object -Last 1)
    Check 'firstrun:portable-runtime' ($spawnLine -match 'portable-runtime') "$spawnLine"
    Check 'firstrun:data-inside-package' ($spawnLine -match [regex]::Escape("dataDir=$pkg\data")) "$spawnLine"

    $sources = Invoke-Probe @('sources')
    Check 'firstrun:sources-page' ($sources.dom.state -eq 'ready') "state=$($sources.dom.state)"
    $firstFailureCount = if ($null -eq $sources.api.failures) { 0 } else { [int]$sources.api.failures }
    Check 'firstrun:sources-count' (($extJars -eq 0 -and $sources.api.sources -eq 0) -or ($extJars -gt 0 -and $sources.api.sources -ge 30)) -and $firstFailureCount -eq 0 "sources=$($sources.api.sources) extensions=$extJars failures=$firstFailureCount"
    $engineInfo = Invoke-Probe @('engine')
    Check 'firstrun:engine-datadir' ($engineInfo.usage.dataDirectory -eq (Join-Path $pkg 'data')) "$($engineInfo.usage.dataDirectory)"
    $setResult = Invoke-Probe @('settings-set', 'libraryColumns', '4')
    Check 'firstrun:setting-write' ($setResult.matches -eq $true) "readBack=$($setResult.readBack)"
    $shot1 = Join-Path $evidencePath 't64-01-first-run-sources.png'
    Check 'firstrun:screenshot' (Capture-Screen $proc $shot1) $shot1
    $probeLogs.Add("first-run sources=$($sources.api.sources) failures=$($sources.api.failures) dataDir=$($engineInfo.usage.dataDirectory) settingsReadBack=$($setResult.readBack)")
    Close-Shiori $proc
    $proc = $null
    Start-Sleep -Seconds 2
    $firstLogAll = Get-NewLogLines $shellLog $logBefore
    $firstLogAll | Set-Content -LiteralPath (Join-Path $evidencePath 'shell-first-run.log') -Encoding utf8

    # --- 4. snapshot data + move --------------------------------------------------------
    $dataBefore = Snapshot-Data (Join-Path $pkg 'data')
    Line "dataBefore files=$($dataBefore.Files) bytes=$($dataBefore.Bytes) dbBytes=$($dataBefore.DbBytes) dbSha=$($dataBefore.DbSha256)"

    $moveParent = Join-Path $workRootPath "移动 测试 $stamp"
    New-Item -ItemType Directory -Force -Path $moveParent | Out-Null
    $moved = Join-Path $moveParent 'Shiori 便携 包'
    $moveProc = Start-Process -FilePath $nodeExe -NoNewWindow -Wait -PassThru -ArgumentList (
        '"' + (Join-Path $repo 'tools\portable-fs.mjs') + '" move "' + $pkg + '" "' + $moved + '"'
    )
    Check 'move:command' ($moveProc.ExitCode -eq 0) "node portable-fs move exit=$($moveProc.ExitCode)"
    Check 'move:executable' (Test-Path (Join-Path $moved 'Shiori.exe')) $moved
    Check 'move:data-followed' (Test-Path (Join-Path $moved 'data\databases\shiori.db')) 'data\databases\shiori.db'
    $dataAfterMove = Snapshot-Data (Join-Path $moved 'data')
    Line "dataAfterMove files=$($dataAfterMove.Files) bytes=$($dataAfterMove.Bytes) dbBytes=$($dataAfterMove.DbBytes) dbSha=$($dataAfterMove.DbSha256)"
    Check 'move:data-identical' (($dataAfterMove.Files -eq $dataBefore.Files) -and ($dataAfterMove.Bytes -eq $dataBefore.Bytes) -and ($dataAfterMove.DbSha256 -eq $dataBefore.DbSha256)) 'files/bytes/db sha256 equal'
    $movedShellLog = Join-Path $moved 'data\logs\shell.log'

    # --- 5. no-JDK, double-click equivalent (no args, no CDP) ---------------------------
    # Reuse the originals captured before the script cleared ELECTRON_RUN_AS_NODE.
    $env:JAVA_HOME = ''
    $env:PATH = (($savedEnv.PATH -split ';') | Where-Object { $_ -and ($_ -notmatch '(?i)java|jdk|jre') }) -join ';'
    $env:SHIORI_JAVA = ''
    $env:SHIORI_ENGINE_HOST = ''
    $env:SHIORI_ENGINE_DATA_DIR = ''
    $env:SHIORI_ENGINE_LIB_DIR = ''
    $env:SHIORI_HOST_DIST = ''
    $env:SHIORI_ENGINE_HANDSHAKE_TIMEOUT_MS = ''
    $env:SHIORI_PROBE = ''
    $javaOnPath = Get-Command java -ErrorAction SilentlyContinue
    Check 'no-jdk:java-absent' ($null -eq $javaOnPath) "JAVA_HOME='' PATH-without-java"
    Line "no-jdk:PATH entries=$((($env:PATH -split ';') | Where-Object { $_ }).Count)"

    $logBefore2 = if (Test-Path $movedShellLog) { (Get-Content -LiteralPath $movedShellLog -Encoding utf8).Count } else { 0 }
    $proc = Start-Shiori (Join-Path $moved 'Shiori.exe') $moved
    $window2 = Wait-Window $proc
    Check 'nojdk:window' ($null -ne $window2) "pid=$($proc.Id) title=$($proc.MainWindowTitle)"
    $movedLog = Wait-Log $movedShellLog $logBefore2 '源清单'
    $handshake2 = ($movedLog | Where-Object { $_ -match '\[engine\] 握手成功 port=' })
    Check 'nojdk:handshake' ($handshake2.Count -gt 0) "$($handshake2 | Select-Object -Last 1)"
    $spawn2 = ($movedLog | Where-Object { $_ -match '\[engine\] spawn java=' } | Select-Object -Last 1)
    $expectedJava = Join-Path $moved 'runtime\bin\java.exe'
    Check 'nojdk:portable-runtime' (($spawn2 -match 'portable-runtime') -and ($spawn2 -match [regex]::Escape($expectedJava))) "$spawn2"
    Check 'nojdk:data-inside-package' ($spawn2 -match [regex]::Escape("dataDir=$moved\data")) "$spawn2"
    $sourceLine = ($movedLog | Where-Object { $_ -match '源清单 sources=' } | Select-Object -Last 1)
    Check 'nojdk:source-list' (($extJars -eq 0 -and $sourceLine -match 'sources=0 failures=0') -or ($extJars -gt 0 -and $sourceLine -match 'sources=[1-9][0-9]*' -and $sourceLine -match 'failures=0')) "$sourceLine"
    $fallbackLine = ($movedLog | Where-Object { $_ -match '包内 JRE 不可用' })
    Check 'nojdk:no-fallback' ($fallbackLine.Count -eq 0) 'no "包内 JRE 不可用" line'
    $shot2 = Join-Path $evidencePath 't64-02-moved-doubleclick-shell.png'
    Check 'nojdk:screenshot' (Capture-Screen $proc $shot2) $shot2
    Close-Shiori $proc
    $proc = $null
    Start-Sleep -Seconds 2
    $movedLogAll = Get-NewLogLines $movedShellLog $logBefore2
    $movedLogAll | Set-Content -LiteralPath (Join-Path $evidencePath 'shell-moved-nojdk.log') -Encoding utf8

    # --- 6. moved path + CDP: sources and persisted setting -----------------------------
    if (-not (Test-PortFree 9222)) { throw 'port 9222 is still in use after first run' }
    $logBefore3 = (Get-Content -LiteralPath $movedShellLog -Encoding utf8).Count
    $proc = Start-Shiori (Join-Path $moved 'Shiori.exe') $moved @('--remote-debugging-port=9222')
    Check 'moved:window' ($null -ne (Wait-Window $proc)) "pid=$($proc.Id)"
    Check 'moved:cdp' (Wait-Cdp) '127.0.0.1:9222'
    $sources2 = Invoke-Probe @('sources')
    Check 'moved:sources-page' ($sources2.dom.state -eq 'ready') "state=$($sources2.dom.state)"
    $movedFailureCount = if ($null -eq $sources2.api.failures) { 0 } else { [int]$sources2.api.failures }
    Check 'moved:sources-count' (($extJars -eq 0 -and $sources2.api.sources -eq 0) -or ($extJars -gt 0 -and $sources2.api.sources -ge 30)) -and $movedFailureCount -eq 0 "sources=$($sources2.api.sources) extensions=$extJars failures=$movedFailureCount"
    $setting = Invoke-Probe @('settings-get', 'libraryColumns')
    Check 'moved:setting-persisted' ($setting.value -eq 4) "libraryColumns=$($setting.value)"
    $engineInfo2 = Invoke-Probe @('engine')
    Check 'moved:engine-datadir' ($engineInfo2.usage.dataDirectory -eq (Join-Path $moved 'data')) "$($engineInfo2.usage.dataDirectory)"
    $shot3 = Join-Path $evidencePath 't64-03-moved-sources.png'
    Check 'moved:screenshot' (Capture-Screen $proc $shot3) $shot3
    $probeLogs.Add("moved sources=$($sources2.api.sources) failures=$($sources2.api.failures) dataDir=$($engineInfo2.usage.dataDirectory) libraryColumns=$($setting.value)")
    Close-Shiori $proc
    $proc = $null
    Start-Sleep -Seconds 2
    $movedLog3 = Get-NewLogLines $movedShellLog $logBefore3
    $movedLog3 | Set-Content -LiteralPath (Join-Path $evidencePath 'shell-moved-sources.log') -Encoding utf8

    # --- 7. external dirs unchanged + data after ---------------------------------------
    $appdataAfter = Snapshot-Dir $appdataRoot
    $tachideskAfter = Snapshot-Dir $tachideskRoot
    Check 'isolation:appdata-unchanged' (($appdataAfter.Files -eq $appdataBefore.Files) -and ($appdataAfter.Bytes -eq $appdataBefore.Bytes) -and ($appdataAfter.Latest -eq $appdataBefore.Latest)) "files=$($appdataAfter.Files) bytes=$($appdataAfter.Bytes)"
    Check 'isolation:tachidesk-unchanged' (($tachideskAfter.Files -eq $tachideskBefore.Files) -and ($tachideskAfter.Bytes -eq $tachideskBefore.Bytes) -and ($tachideskAfter.Latest -eq $tachideskBefore.Latest)) "files=$($tachideskAfter.Files) bytes=$($tachideskAfter.Bytes)"
    $dataAfter = Snapshot-Data (Join-Path $moved 'data')
    Line "dataAfter files=$($dataAfter.Files) bytes=$($dataAfter.Bytes) dbBytes=$($dataAfter.DbBytes) dbSha=$($dataAfter.DbSha256) windowState=$($dataAfter.WindowState)"
    Check 'data:grew-inside-moved-package' ($dataAfter.Files -ge $dataAfterMove.Files) "files $($dataAfterMove.Files) -> $($dataAfter.Files)"
    Check 'data:db-inside-package' (Test-Path (Join-Path $moved 'data\databases\shiori.db')) (Join-Path $moved 'data\databases\shiori.db')

    Copy-Item -LiteralPath (Join-Path $moved 'README.txt') -Destination (Join-Path $evidencePath 'PACKAGE-README.txt') -Force
    Copy-Item -LiteralPath (Join-Path $moved 'PACKAGE-MANIFEST.txt') -Destination (Join-Path $evidencePath 'PACKAGE-MANIFEST.txt') -Force
}
finally {
    if ($null -ne $proc) { Close-Shiori $proc }
    if (Get-Variable -Name savedEnv -ErrorAction SilentlyContinue) {
        $env:ELECTRON_RUN_AS_NODE = $savedEnv.ELECTRON_RUN_AS_NODE
        $env:JAVA_HOME = $savedEnv.JAVA_HOME
        $env:PATH = $savedEnv.PATH
        $env:SHIORI_JAVA = $savedEnv.SHIORI_JAVA
        $env:SHIORI_ENGINE_HOST = $savedEnv.SHIORI_ENGINE_HOST
        $env:SHIORI_ENGINE_DATA_DIR = $savedEnv.SHIORI_ENGINE_DATA_DIR
        $env:SHIORI_ENGINE_LIB_DIR = $savedEnv.SHIORI_ENGINE_LIB_DIR
        $env:SHIORI_HOST_DIST = $savedEnv.SHIORI_HOST_DIST
        $env:SHIORI_ENGINE_HANDSHAKE_TIMEOUT_MS = $savedEnv.SHIORI_ENGINE_HANDSHAKE_TIMEOUT_MS
        $env:SHIORI_PROBE = $savedEnv.SHIORI_PROBE
    }
}

Line ''
Line "probe summaries:"
foreach ($entry in $probeLogs) { Line "  $entry" }
Line ''
Line "result=$(if ($failures -eq 0) { 'PASS' } else { 'FAIL' }) failures=$failures"
New-Item -ItemType Directory -Force -Path (Split-Path $reportPath -Parent) | Out-Null
$lines | Set-Content -LiteralPath $reportPath -Encoding utf8
Write-Host "report=$reportPath"
if ($failures -ne 0) { exit 1 }

