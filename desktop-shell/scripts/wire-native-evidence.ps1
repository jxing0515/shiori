# T52 取证脚本：真实扩展宿主（native）下的扩展源列表 / Komga 源详情+配置界面 / 未配置服务器时的浏览失败。
#
# 为什么是 PowerShell：窗口截图必须用 CopyFromScreen（webContents.capturePage / CDP 会关 LCD text，
# T40 已证）。主进程的 SHIORI_PROBE=wire-* 在关键阶段写 .userdata/wire-probe.json，本脚本轮询它，
# 到达目标阶段后截屏，再等应用自行退出。
#
# 用法（普通终端；DSH 的 pwsh 工具拒绝 -File，用独立 pwsh 进程跑，见 docs/tasks/T52-real-host.md）：
#   cd <repo-root>\desktop-shell
#   . .\scripts\wire-native-evidence.ps1
#
# 前置：
#   - frontend 已构建（npm run build）；
#   - :engine-server:installDist 与 :source-host-native:hostDist 有产物（npm start 会自动补）；
#   - 扩展目录里有已安装 jar（默认 %LOCALAPPDATA%\Tachidesk\extensions；本机 8 个 jar ≈ 36 源）。
#
# 产出：evidence/t52/*.png（CopyFromScreen）、evidence/t52/logs/*.txt（主进程/引擎日志）、
#       evidence/t52/screenshots.txt（每个阶段的读数与断言结果）。

[CmdletBinding()]
param(
  [string]$OutDir = 'evidence\t52',
  [int]$HoldMs = 8000,
  [int]$TimeoutSec = 180
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$OutputEncoding = [System.Text.UTF8Encoding]::new($false)
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
try { [Console]::InputEncoding = [System.Text.UTF8Encoding]::new($false) } catch { }

$shellDir = Split-Path -Parent $PSScriptRoot
$outDir = Join-Path $shellDir $OutDir
$logsDir = Join-Path $outDir 'logs'
$probeFile = Join-Path $shellDir '.userdata\wire-probe.json'
$evidenceDataDir = Join-Path $shellDir '.userdata\t52-engine-data'
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
New-Item -ItemType Directory -Force -Path $logsDir | Out-Null

$results = New-Object System.Collections.Generic.List[string]
$failures = New-Object System.Collections.Generic.List[string]

function Clear-ScenarioEnv {
  $names = @(
    'SHIORI_PROBE', 'SHIORI_PROBE_EXIT', 'SHIORI_PROBE_DELAY', 'SHIORI_PROBE_HOLD_MS',
    'SHIORI_CONTENT_WIDTH', 'SHIORI_CONTENT_HEIGHT', 'SHIORI_FORCE_TOP', 'SHIORI_ZOOM',
    'SHIORI_WIRE_VIEW', 'SHIORI_ENGINE_DATA_DIR', 'SHIORI_ENGINE_LIB_DIR', 'SHIORI_ENGINE_HOST',
    'SHIORI_HOST_DIST', 'SHIORI_SKIP_ENGINE_BUILD', 'SHIORI_JAVA', 'SHIORI_ENGINE_HANDSHAKE_TIMEOUT_MS'
  )
  foreach ($name in $names) {
    Set-Item -Path "Env:$name" -Value '' -ErrorAction SilentlyContinue
  }
}

function Start-ShellScenario {
  param(
    [Parameter(Mandatory = $true)][string]$Probe,
    [Parameter(Mandatory = $true)][string]$LogName,
    [int]$Width = 1280,
    [int]$Height = 840
  )

  Clear-ScenarioEnv
  Set-Content -Path $probeFile -Value '{"stage":"pending"}' -Encoding utf8
  $env:SHIORI_PROBE = $Probe
  $env:SHIORI_PROBE_EXIT = '1'
  $env:SHIORI_PROBE_HOLD_MS = "$HoldMs"
  $env:SHIORI_CONTENT_WIDTH = "$Width"
  $env:SHIORI_CONTENT_HEIGHT = "$Height"
  # 专用数据目录：native 首批启动书架就是空的（没有夹具行），源列表来自 /api/sources。
  $env:SHIORI_ENGINE_DATA_DIR = $evidenceDataDir

  $stdout = Join-Path $logsDir "$LogName.stdout.txt"
  $stderr = Join-Path $logsDir "$LogName.stderr.txt"
  $proc = Start-Process -FilePath 'node' -ArgumentList 'scripts/start.js' `
    -WorkingDirectory $shellDir -WindowStyle Hidden `
    -RedirectStandardOutput $stdout -RedirectStandardError $stderr -PassThru

  Write-Host "=== SCENARIO $Probe (pid=$($proc.Id)) ==="
  return @{ Proc = $proc; Stdout = $stdout; Stderr = $stderr; Probe = $Probe }
}

function Wait-Stage {
  param(
    [Parameter(Mandatory = $true)]$Scenario,
    [Parameter(Mandatory = $true)][string]$Stage
  )

  $deadline = (Get-Date).AddSeconds($TimeoutSec)
  $state = $null
  while ((Get-Date) -lt $deadline) {
    if (Test-Path $probeFile) {
      try {
        $raw = Get-Content $probeFile -Raw -ErrorAction Stop
        $state = $raw | ConvertFrom-Json
        if ($state.stage -eq $Stage) { return $state }
      } catch {
        # writeFileSync 正在写：下一轮再读
      }
    }
    if ($Scenario.Proc.HasExited) { break }
    Start-Sleep -Milliseconds 250
  }

  $tail = if (Test-Path $Scenario.Stdout) { (Get-Content $Scenario.Stdout -Tail 40) -join "`n" } else { '(no stdout)' }
  throw "scenario $($Scenario.Probe) 没有到达阶段 $Stage（processExited=$($Scenario.Proc.HasExited)）。日志尾部：`n$tail"
}

function Save-Shot {
  param(
    [Parameter(Mandatory = $true)][string]$FileName,
    [switch]$KeepOpen
  )
  $shotPath = Join-Path $outDir $FileName
  if ($KeepOpen) {
    . .\scripts\capture-window.ps1 -OutFile $shotPath -KeepOpen -SettleMs 900
  } else {
    . .\scripts\capture-window.ps1 -OutFile $shotPath -SettleMs 900
  }
}

function Wait-AppExit {
  param([Parameter(Mandatory = $true)]$Scenario)
  if (-not $Scenario.Proc.HasExited) {
    [void]$Scenario.Proc.WaitForExit(120000)
  }
  if (-not $Scenario.Proc.HasExited) {
    throw "scenario $($Scenario.Probe) 在 120s 内没有退出（窗口可能没被 WM_CLOSE 关掉）"
  }
}

function Add-Failure([string]$message) {
  $failures.Add($message)
  Write-Output "ASSERT-FAIL $message"
}

# ---------------------------------------------------------------------------
# 场景 1：wire-sources —— 浏览页显示真实扩展源（36 源），引擎日志给出源清单
# ---------------------------------------------------------------------------
$scenario = Start-ShellScenario -Probe 'wire-sources' -LogName 'wire-sources'
$sourcesState = Wait-Stage -Scenario $scenario -Stage 'sources'
Start-Sleep -Milliseconds 500
Save-Shot -FileName 't52-01-extension-sources.png'
Wait-AppExit -Scenario $scenario

$sourceView = $sourcesState.sources
$sourceNames = @($sourceView.names)
$sourceCount = [int]$sourceView.count
$extensionCount = [int]$sourceView.extensionCount
$hasKomga = ($sourceNames | Where-Object { $_ -like 'Komga*' }).Count -gt 0
$engineHost = [string]$sourcesState.engine.host
$cspExact = [bool]$sourcesState.csp.exactOrigin
$wildcardPort = [bool]$sourcesState.csp.wildcardPort
$nodeRequire = [string]$sourceView.node.require

$results.Add("scenario=wire-sources stage=sources engineHost=$engineHost sourceCount=$sourceCount extensionCount=$extensionCount komga=$hasKomga cspExactOrigin=$cspExact wildcardPort=$wildcardPort nodeRequire=$nodeRequire")
$results.Add("scenario=wire-sources names=$($sourceNames -join '|')")
$results.Add("scenario=wire-sources summary=$($sourceView.summary)")

if ($sourceCount -lt 30) { Add-Failure "wire-sources 源数 $sourceCount < 30" }
if (-not $hasKomga) { Add-Failure 'wire-sources 列表里没有 Komga*' }
if ($engineHost -ne 'native') { Add-Failure "wire-sources 引擎宿主是 $engineHost，不是 native" }
if (-not $cspExact -or $wildcardPort) { Add-Failure "wire-sources CSP 不是精确端口（exact=$cspExact wildcard=$wildcardPort）" }
if ($nodeRequire -ne 'undefined') { Add-Failure "wire-sources renderer 暴露了 require：$nodeRequire" }

# 引擎日志里的源清单审计行：源数 / 加载失败数必须与界面一致。
# 主进程把引擎 stderr 转成 `[engine] …` 打到自己的 stdout，所以两个文件都搜。
$inventoryLine = $null
foreach ($candidate in @('wire-sources.stdout.txt', 'wire-sources.stderr.txt')) {
  $logPath = Join-Path $logsDir $candidate
  if (-not (Test-Path $logPath)) { continue }
  $hit = Get-Content $logPath | Where-Object { $_ -match 'sources=\d+ failures=\d+ duplicates=\d+' } | Select-Object -Last 1
  if ($hit) { $inventoryLine = $hit; break }
}
if (-not $inventoryLine) {
  Add-Failure 'wire-sources 引擎日志里没有源清单审计行'
} else {
  $results.Add("scenario=wire-sources engineInventory=$inventoryLine")
  if ($inventoryLine -match 'sources=(\d+)') {
    $logSources = [int]$Matches[1]
    if ($logSources -ne $sourceCount) { Add-Failure "日志源数 $logSources ≠ 界面源数 $sourceCount" }
  }
  if ($inventoryLine -match 'failures=(\d+)') {
    $logFailures = [int]$Matches[1]
    if ($logFailures -ne 0) { Add-Failure "扩展加载失败数 $logFailures ≠ 0" }
  }
}

# ---------------------------------------------------------------------------
# 场景 2：wire-komga —— 选中 Komga（源详情 + 配置界面），再抓热门得到未配置错误
# ---------------------------------------------------------------------------
$scenario = Start-ShellScenario -Probe 'wire-komga' -LogName 'wire-komga'
$detailState = Wait-Stage -Scenario $scenario -Stage 'komga-detail'
Start-Sleep -Milliseconds 500
Save-Shot -FileName 't52-02-komga-detail-config.png' -KeepOpen

$detailView = $detailState.sources
$results.Add("scenario=wire-komga stage=komga-detail clicked=$($detailState.clicked) selected=$($detailView.selected) selectedId=$($detailView.selectedId) detailState=$($detailView.detailState) detailTitle=$($detailView.detailTitle) configState=$($detailView.configState) configSupported=$($detailView.configSupported) configRows=$($detailView.configRows)")
$results.Add("scenario=wire-komga configNote=$($detailView.configNote)")

if (-not ([string]$detailView.selected -like 'Komga*')) { Add-Failure "Komga 没有被选中（selected=$($detailView.selected)）" }
if ($detailView.detailState -ne 'ready') { Add-Failure "Komga 源详情状态是 $($detailView.detailState)，不是 ready" }
if ($detailView.configState -ne 'ready') { Add-Failure "Komga 配置界面状态是 $($detailView.configState)，不是 ready" }
if (-not $detailView.configNote) { Add-Failure 'Komga 配置界面没有任何说明文本' }

$browseState = Wait-Stage -Scenario $scenario -Stage 'komga-browse'
Start-Sleep -Milliseconds 500
Save-Shot -FileName 't52-03-komga-browse-not-configured.png'
Wait-AppExit -Scenario $scenario

$browseView = $browseState.sources
$results.Add("scenario=wire-komga stage=komga-browse browseClicked=$($browseState.browseClicked) browseState=$($browseView.browseState) sourceCount=$($browseView.count) browseError=$($browseView.browseError)")

if ($browseView.browseState -ne 'error') { Add-Failure "Komga 浏览状态是 $($browseView.browseState)，预期 error（服务器未配置）" }
$browseError = [string]$browseView.browseError
if ($browseError -notmatch 'Set Address in Settings') {
  Add-Failure "Komga 浏览错误里没有扩展自身的 'Set Address in Settings'：$browseError"
}
# 浏览失败必须是「源请求失败」：引擎把它映射成 502 catalogue_error（宿主返回错误），
# 而不是扩展加载失败（加载失败数已由上面的源清单审计行断言为 0）。
if ($browseError -notmatch 'HTTP 502 · catalogue_error') {
  Add-Failure "Komga 浏览错误不是 catalogue_error：$browseError"
}

# ---------------------------------------------------------------------------
# 汇总
# ---------------------------------------------------------------------------
$results.Add('')
$results.Add("failures=$($failures.Count)")
$results | Set-Content -Path (Join-Path $outDir 'screenshots.txt') -Encoding utf8

if ($failures.Count -gt 0) {
  Write-Error "T52 取证有 $($failures.Count) 条断言失败（见 $(Join-Path $outDir 'screenshots.txt')）"
  exit 1
}

Write-Output "T52-EVIDENCE PASS：$sourceCount 个源、Komga 详情+配置界面、未配置浏览失败均已截图"
