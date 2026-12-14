# 阶段 2-B 取证脚本：真实窗口 + 真实引擎 + 崩溃/重连/启动失败。
#
# 为什么是 PowerShell：截图必须用 CopyFromScreen（真实屏幕像素），见 capture-window.ps1；
# 主进程的 SHIORI_PROBE=wire-* 在关键阶段写 .userdata/wire-probe.json，本脚本轮询它，
# 到达目标阶段后截屏，再等应用自行退出（probe 会 hold 一段固定时间）。
#
# 用法（DSH 的 pwsh 工具拒绝 -File，所以在 desktop-shell/ 下用点号执行）：
#   cd <repo-root>\desktop-shell
#   . .\scripts\wire-evidence.ps1
#
# 前置：
#   - frontend 已构建（npm run build），engine-server 已 installDist（npm start 会自动补）；
#   - 已用 node scripts/seed-fixture.js 把 3 部离线夹具漫画写进 .userdata/engine-data；
#   - 环境中不要有别的 Shiori 窗口（单实例锁会拦掉新实例）。
#
# 产出：evidence/t46/t46-*.png（CopyFromScreen）、evidence/t46/logs/*.txt（主进程日志）。

[CmdletBinding()]
param(
  [string]$OutDir = 'evidence\t46',
  [int]$HoldMs = 6000
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
# 子进程的 stdout 被重定向到日志文件时，显式用 UTF-8，避免中文日志变成乱码。
$OutputEncoding = [System.Text.UTF8Encoding]::new($false)
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
try { [Console]::InputEncoding = [System.Text.UTF8Encoding]::new($false) } catch { }

$shellDir = Split-Path -Parent $PSScriptRoot
$outDir = Join-Path $shellDir $OutDir
$logsDir = Join-Path $outDir 'logs'
$probeFile = Join-Path $shellDir '.userdata\wire-probe.json'
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
New-Item -ItemType Directory -Force -Path $logsDir | Out-Null

$results = New-Object System.Collections.Generic.List[string]

# 注意：本脚本刻意不使用任何删除命令 —— DSH 的 pwsh 删除保护会在执行前拒绝含删除命令的脚本。
# 清环境用「设为空字符串」（主进程的 env 读取都按空值回退默认），清探针文件用覆盖写入。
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

function Set-BaseEnv([int]$width, [int]$height) {
  # T52：引擎默认宿主已改为 native；本脚本的 9 个场景都基于离线夹具数据，显式用 fixture，
  # 否则窗口里没有「示例源/3 部示例漫画」，这些场景会超时。
  $env:SHIORI_ENGINE_HOST = 'fixture'
  $env:SHIORI_PROBE_EXIT = '1'
  $env:SHIORI_PROBE_HOLD_MS = "$HoldMs"
  $env:SHIORI_CONTENT_WIDTH = "$width"
  $env:SHIORI_CONTENT_HEIGHT = "$height"
}

function Invoke-Scenario {
  param(
    [Parameter(Mandatory = $true)][string]$Name,
    [Parameter(Mandatory = $true)][string]$Stage,
    [Parameter(Mandatory = $true)][string]$Shot,
    [Parameter(Mandatory = $true)][int]$Width,
    [Parameter(Mandatory = $true)][int]$Height,
    [hashtable]$ExtraEnv = @{}
  )

  Write-Output "=== SCENARIO $Name (stage=$Stage) ==="
  Clear-ScenarioEnv
  # 覆盖成不可能命中的阶段，避免读到上一轮残留的 stage。
  Set-Content -Path $probeFile -Value '{"stage":"pending"}' -Encoding utf8
  Set-BaseEnv -width $Width -height $Height
  foreach ($key in $ExtraEnv.Keys) { Set-Item -Path "Env:$key" -Value $ExtraEnv[$key] }

  $stdout = Join-Path $logsDir "$Name.stdout.txt"
  $stderr = Join-Path $logsDir "$Name.stderr.txt"

  $proc = Start-Process -FilePath 'node' -ArgumentList 'scripts/start.js' `
    -WorkingDirectory $shellDir -WindowStyle Hidden `
    -RedirectStandardOutput $stdout -RedirectStandardError $stderr -PassThru

  $deadline = (Get-Date).AddSeconds(90)
  $state = $null
  while ((Get-Date) -lt $deadline) {
    if (Test-Path $probeFile) {
      try {
        $raw = Get-Content $probeFile -Raw -ErrorAction Stop
        $state = $raw | ConvertFrom-Json
        if ($state.stage -eq $Stage) { break }
      } catch {
        # writeFileSync 正在写：下一轮再读
      }
    }
    if ($proc.HasExited) { break }
    Start-Sleep -Milliseconds 250
  }

  if (-not $state -or $state.stage -ne $Stage) {
    $tail = if (Test-Path $stdout) { (Get-Content $stdout -Tail 30) -join "`n" } else { '(no stdout)' }
    throw "scenario $Name 没有到达阶段 $Stage（processExited=$($proc.HasExited)）。日志尾部：`n$tail"
  }

  Start-Sleep -Milliseconds 600
  $shotPath = Join-Path $outDir $Shot
  . .\scripts\capture-window.ps1 -OutFile $shotPath -KeepOpen -SettleMs 800

  $stateLine = Get-Content $probeFile -Raw
  $state = $stateLine | ConvertFrom-Json
  $view = if ($state.PSObject.Properties.Name -contains 'view') { $state.view } else { $null }
  $engine = if ($state.PSObject.Properties.Name -contains 'engine') { $state.engine } else { $null }
  $engineStatus = if ($engine) { $engine.status } else { 'n/a' }
  $enginePid = if ($engine) { $engine.pid } else { 'n/a' }
  $csp = if ($view) { [string]$view.csp } else { '' }
  $port = if ($engine) { $engine.port } else { $null }
  $exact = ($port -and $csp.Contains("http://127.0.0.1:$port"))
  $wildcard = ($csp -match '127\.0\.0\.1:\*')
  $cards = if ($view) { $view.cards } else { 0 }
  $libraryState = if ($view) { $view.libraryState } else { 'n/a' }
  $nodeRequire = if ($view) { $view.node.require } else { 'n/a' }
  $coverWidth = if ($view -and $view.cover) { $view.cover.naturalWidth } else { 'n/a' }
  $banner = if ($view) { $view.banner } else { 'n/a' }
  $reconnect = if ($view) { $view.reconnectButton } else { 'n/a' }
  $title = if ($state.PSObject.Properties.Name -contains 'detailTitle') { $state.detailTitle } else { '' }
  $results.Add("$Name stage=$($state.stage) shot=$Shot")
  $results.Add(
    "  engine=$engineStatus port=$port pid=$enginePid cards=$cards libraryState=$libraryState " +
    "cspExactOrigin=$exact cspWildcard=$wildcard nodeRequire=$nodeRequire banner=$banner reconnect=$reconnect " +
    "coverNaturalWidth=$coverWidth detailTitle=$title"
  )
  Write-Output "SCENARIO-STATE $Name $stateLine"

  $exitDeadline = (Get-Date).AddSeconds(60)
  while (-not $proc.HasExited -and (Get-Date) -lt $exitDeadline) { Start-Sleep -Milliseconds 250 }
  if (-not $proc.HasExited) {
    throw "scenario $Name 的 Electron 没有在 60s 内退出（probe hold 失效？）"
  }
  $results.Add("$Name exit=$($proc.ExitCode)")
  Write-Output "SCENARIO-EXIT $Name code=$($proc.ExitCode)"
  Start-Sleep -Milliseconds 500
}

# 0) 预检
if (-not (Test-Path (Join-Path $shellDir '..\frontend\dist\index.html'))) {
  throw 'frontend/dist/index.html 不存在：先 cd ..\frontend; npm run build'
}
if (-not (Test-Path (Join-Path $shellDir '.userdata\engine-data'))) {
  throw '.userdata/engine-data 不存在：先 node scripts/seed-fixture.js 写入离线夹具'
}

$emptyData = Join-Path $env:TEMP "shiori-t46-empty-data-$((Get-Date).ToString('yyyyMMdd-HHmmss'))"
$emptyLib = Join-Path $env:TEMP "shiori-t46-empty-lib-$((Get-Date).ToString('yyyyMMdd-HHmmss'))"
New-Item -ItemType Directory -Force -Path $emptyData | Out-Null
New-Item -ItemType Directory -Force -Path $emptyLib | Out-Null

try {
  Invoke-Scenario -Name 'wire-grid' -Stage 'ready' -Shot 't46-01-library-grid-real-engine.png' `
    -Width 1280 -Height 800 -ExtraEnv @{ SHIORI_PROBE = 'wire' }

  Invoke-Scenario -Name 'wire-list' -Stage 'ready' -Shot 't46-02-library-list-real-engine.png' `
    -Width 1520 -Height 800 -ExtraEnv @{ SHIORI_PROBE = 'wire'; SHIORI_WIRE_VIEW = 'list' }

  Invoke-Scenario -Name 'wire-empty' -Stage 'empty' -Shot 't46-03-library-empty.png' `
    -Width 1280 -Height 800 -ExtraEnv @{ SHIORI_PROBE = 'wire-empty'; SHIORI_ENGINE_DATA_DIR = $emptyData }

  Invoke-Scenario -Name 'wire-loading' -Stage 'loading' -Shot 't46-04-library-loading.png' `
    -Width 1280 -Height 800 -ExtraEnv @{ SHIORI_PROBE = 'wire-loading' }

  Invoke-Scenario -Name 'wire-crash' -Stage 'crashed' -Shot 't46-05-engine-disconnected.png' `
    -Width 1280 -Height 800 -ExtraEnv @{ SHIORI_PROBE = 'wire-crash' }

  Invoke-Scenario -Name 'wire-recover' -Stage 'recovered' -Shot 't46-06-engine-reconnected.png' `
    -Width 1280 -Height 800 -ExtraEnv @{ SHIORI_PROBE = 'wire-recover' }

  Invoke-Scenario -Name 'wire-failure' -Stage 'failed' -Shot 't46-07-engine-startup-failure.png' `
    -Width 1000 -Height 720 `
    -ExtraEnv @{ SHIORI_PROBE = 'wire-failure'; SHIORI_SKIP_ENGINE_BUILD = '1'; SHIORI_ENGINE_LIB_DIR = $emptyLib }

  Invoke-Scenario -Name 'wire-checklist' -Stage 'checklist' -Shot 't46-08-shell-checklist-engine.png' `
    -Width 1520 -Height 900 -ExtraEnv @{ SHIORI_PROBE = 'wire-checklist' }

  Invoke-Scenario -Name 'wire-detail' -Stage 'detail' -Shot 't46-09-detail-drawer-real-data.png' `
    -Width 1200 -Height 800 -ExtraEnv @{ SHIORI_PROBE = 'wire-detail' }
} finally {
  Clear-ScenarioEnv
}

$summaryPath = Join-Path $outDir 'screenshots.txt'
$lines = @('# T46 截图与场景（真实屏幕像素；脚本 scripts/wire-evidence.ps1）', '')
foreach ($item in $results) { $lines += $item }
$lines += ''
$lines += '每张 PNG 对应同名 logs/<scenario>.stdout.txt；主进程日志含：'
$lines += '  - engine-state status=... / 握手成功 port=...'
$lines += '  - probe-stage <stage> {...}（DOM 读数：engineState/libraryState/cards/csp/cover/node）'
$lines += '  - engine-http GET 200 /api/library、/api/sources、/img/cover?token=***'
Set-Content -Path $summaryPath -Value ($lines -join "`n") -Encoding utf8
Write-Output "EVIDENCE-DONE $summaryPath"
Get-ChildItem $outDir -Filter '*.png' | ForEach-Object { "SHOT $($_.Name) $($_.Length) bytes" }
