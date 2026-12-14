<#
.SYNOPSIS
    Assembles the **Electron** portable Shiori distribution (extract-and-run zip):
    Electron exe + runtime, frontend build, engine jars, extension host, bundled JRE, data/.

.DESCRIPTION
    Layout produced (zip root = `Shiori-<version>-win-x64.zip`, one top-level `Shiori/`):

        Shiori/
          Shiori.exe                  renamed Electron launcher
          *.dll, *.pak, locales/, resources/  Electron runtime (Chromium)
          resources/app/
            package.json              Electron app manifest (main = desktop-shell/main.js)
            desktop-shell/            main.js / preload.js / engine.js / splash.html / icon.png
          frontend/dist/              renderer build (index.html + assets)
          engine/lib/*.jar            :engine-server installDist runtime classpath
          host/                       ext host runtime (classpath.txt + lib/ + dex-tools/)
          runtime/                    jlink JRE (bin/java.exe included)
          data/                       portable data root (engine + Electron state are written here)
            extensions/               optional third-party extension jars
          shiori.portable             portable marker
          README.txt                  run / data / move / fallback notes
          PACKAGE-MANIFEST.txt        file counts, sizes, versions, host classpath order

    Why the host is under `<pkg>/host`: the Electron main process resolves it explicitly and
    passes `-Dshiori.hostDist=<pkg>\host`; the engine never probes a dev checkout or the
    machine's Suwayomi directory in portable mode.

.PARAMETER Version
    Package version used in the zip name and in resources/app/package.json (default 1.0.0).

.PARAMETER OutDir
    Staging directory (default build/portable-electron). The package folder must not already
    exist: assembly never mixes old and new jars.

.PARAMETER ExtensionsDir
    Optional directory whose *.jar are copied into data/extensions (third-party extensions,
    user-managed; they are not part of Shiori's source).

.PARAMETER FullSuwayomi
    Keep the full 174 MB suwayomi.jar in the host instead of the slim replacement. The slim
    jar is the same one used by the T7/T18/T39 Compose package (26.8 MB) and is validated by
    the T64 verification run (36 sources + real source browse).

.PARAMETER JavaHome
    JDK used for jlink (default JAVA_HOME, then the project's known JDK 21 path).

.EXAMPLE
    pwsh tools/package-portable-electron.ps1 -ExtensionsDir "$env:LOCALAPPDATA\Tachidesk\extensions"
#>
[CmdletBinding()]
param(
    [string]$Version = '1.0.0',
    [string]$OutDir = 'build/portable-electron',
    [string]$ElectronDist = 'desktop-shell/node_modules/electron/dist',
    [string]$EngineLib = 'engine-server/build/install/shiori-engine/lib',
    [string]$HostDist = 'source-host-native/build/host-dist',
    [string]$FrontendDist = 'frontend/dist',
    [string]$ShellDir = 'desktop-shell',
    [string]$ExtensionsDir = '',
    [string]$JavaHome = '',
    [string]$SlimSuwayomiJar = 'build/suwayomi-slim.jar',
    [switch]$FullSuwayomi,
    [switch]$SkipZip
)

$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
Set-Location $repo

function Resolve-RepoPath([string]$p) {
    if ([System.IO.Path]::IsPathRooted($p)) { return [System.IO.Path]::GetFullPath($p) }
    return [System.IO.Path]::GetFullPath((Join-Path $repo $p))
}

function Get-DirSize([string]$dir) {
    $files = Get-ChildItem -LiteralPath $dir -Recurse -File -ErrorAction Stop
    return [pscustomobject]@{
        Files = $files.Count
        Bytes = ($files | Measure-Object -Property Length -Sum).Sum
    }
}

$electronDistPath = Resolve-RepoPath $ElectronDist
$engineLibPath = Resolve-RepoPath $EngineLib
$hostDistPath = Resolve-RepoPath $HostDist
$frontendDistPath = Resolve-RepoPath $FrontendDist
$shellDirPath = Resolve-RepoPath $ShellDir
$outRoot = Resolve-RepoPath $OutDir
$pkgDir = Join-Path $outRoot 'Shiori'
$zipPath = Join-Path $outRoot "Shiori-$Version-win-x64.zip"

# --- preconditions ---------------------------------------------------------------------
if (-not (Test-Path (Join-Path $electronDistPath 'electron.exe'))) {
    throw "Electron runtime not found: $electronDistPath\electron.exe — run npm install in desktop-shell first"
}
if (-not (Test-Path (Join-Path $frontendDistPath 'index.html'))) {
    throw "frontend build not found: $frontendDistPath\index.html — run npm run build in frontend first"
}
if (-not (Test-Path (Join-Path $engineLibPath '*.jar'))) {
    throw "engine jars not found: $engineLibPath — run :engine-server:installDist first"
}
$engineJars = Get-ChildItem -LiteralPath $engineLibPath -Filter *.jar -File
if ($engineJars.Count -eq 0) { throw "engine jars not found: $engineLibPath" }
if (-not (Test-Path (Join-Path $hostDistPath 'classpath.txt'))) {
    throw "host runtime not found: $hostDistPath\classpath.txt — run :source-host-native:hostDist first"
}
$hostClasspath = Get-Content (Join-Path $hostDistPath 'classpath.txt') | Where-Object { $_.Trim() -ne '' }
if (-not ($hostClasspath | Where-Object { $_ -match 'suwayomi' })) {
    throw "host classpath.txt has no suwayomi jar entry — refusing to package an unusable host"
}
if ($hostClasspath[-1] -notmatch 'suwayomi') {
    throw "suwayomi jar must be the LAST entry in classpath.txt, got '$($hostClasspath[-1])'"
}

# Validate the optional codecs before creating any output (T67). Existing slim builds may
# predate them even when their filename and classpath are right.
if (-not $FullSuwayomi) {
    $slim = Resolve-RepoPath $SlimSuwayomiJar
    if (-not (Test-Path $slim)) { throw "slim suwayomi jar not found: $slim — generate it with tools/slim-suwayomi-jar.ps1" }
    $slimArchive = [System.IO.Compression.ZipFile]::OpenRead($slim)
    try {
        foreach ($entry in @('okhttp3/brotli/Brotli.class', 'okhttp3/zstd/Zstd.class', 'jni/amd64/zstd-kmp.dll')) {
            if ($null -eq $slimArchive.GetEntry($entry)) {
                throw "outdated slim host (missing $entry); regenerate $slim with tools/slim-suwayomi-jar.ps1 before packaging"
            }
        }
    } finally { $slimArchive.Dispose() }
}
$jdk = if ($JavaHome) { $JavaHome } elseif ($env:JAVA_HOME) { $env:JAVA_HOME } else { 'D:\Program\JAVA\jdk21' }
$jlink = Join-Path $jdk 'bin\jlink.exe'
$java = Join-Path $jdk 'bin\java.exe'
if (-not (Test-Path $jlink)) { throw "jlink not found under $jdk — pass -JavaHome pointing at a JDK 21" }
if (-not (Test-Path (Join-Path $jdk 'jmods'))) { throw "JDK jmods not found under $jdk — jlink needs a full JDK, not a JRE" }

if (Test-Path $pkgDir) {
    throw "output package already exists: $pkgDir — assemble into a fresh -OutDir (or move the old one aside); the script never mixes old and new jars."
}
if (Test-Path $zipPath) {
    throw "output zip already exists: $zipPath — use a fresh -OutDir"
}
New-Item -ItemType Directory -Force -Path $pkgDir | Out-Null
New-Item -ItemType Directory -Force -Path $outRoot | Out-Null

# --- 1. JRE via jlink (tested module set; includes java.sql/java.desktop/jdk.crypto.ec/...) --
# The set was validated in T64 by starting the real engine + host from this runtime and
# loading 8 extensions / 36 sources + a real source browse (21 items).
$jlinkModules = @(
    'java.base', 'java.compiler', 'java.datatransfer', 'java.desktop', 'java.instrument',
    'java.logging', 'java.management', 'java.naming', 'java.net.http', 'java.prefs', 'java.rmi',
    'java.scripting', 'java.security.jgss', 'java.security.sasl', 'java.sql', 'java.sql.rowset',
    'java.transaction.xa', 'java.xml', 'java.xml.crypto', 'jdk.charsets', 'jdk.crypto.ec',
    'jdk.crypto.cryptoki', 'jdk.httpserver', 'jdk.localedata', 'jdk.management',
    'jdk.naming.dns', 'jdk.security.auth', 'jdk.security.jgss', 'jdk.unsupported',
    'jdk.xml.dom', 'jdk.zipfs'
) -join ','
$runtimeDir = Join-Path $pkgDir 'runtime'
Write-Host "jlink -> $runtimeDir"
$jlinkProc = Start-Process -FilePath $jlink -WorkingDirectory $pkgDir -NoNewWindow -Wait -PassThru -ArgumentList @(
    "--add-modules=$jlinkModules",
    '--output=runtime',
    '--strip-debug',
    '--no-header-files',
    '--no-man-pages',
    '--compress=2'
)
if ($jlinkProc.ExitCode -ne 0) { throw "jlink failed (exit=$($jlinkProc.ExitCode))" }
$runtimeJava = Join-Path $runtimeDir 'bin\java.exe'
if (-not (Test-Path $runtimeJava)) { throw "jlink runtime has no bin/java.exe" }
$versionOut = Join-Path $outRoot 'runtime-version.out.txt'
$versionErr = Join-Path $outRoot 'runtime-version.err.txt'
Start-Process -FilePath $runtimeJava -ArgumentList '-version' -NoNewWindow -Wait `
    -RedirectStandardOutput $versionOut -RedirectStandardError $versionErr | Out-Null
$runtimeVersion = (((Get-Content -LiteralPath $versionOut -Raw -ErrorAction SilentlyContinue) +
        (Get-Content -LiteralPath $versionErr -Raw -ErrorAction SilentlyContinue)) -replace "`r", '').Trim()
$modulesOut = Join-Path $outRoot 'runtime-modules.txt'
Start-Process -FilePath $runtimeJava -ArgumentList '--list-modules' -NoNewWindow -Wait `
    -RedirectStandardOutput $modulesOut | Out-Null
$moduleCount = (Get-Content -LiteralPath $modulesOut | Measure-Object -Line).Lines
Write-Host "runtime: $($runtimeVersion.Split("`n")[0]) modules=$moduleCount"

# --- 2. Electron runtime + app -----------------------------------------------------------
# Copy everything except electron.exe, then place the same bytes as Shiori.exe. (No rename /
# delete step: the package is assembled into a fresh directory, and the tooling must stay
# Recycle-Bin-safe for any files it touches.)
Write-Host "copy Electron runtime -> $pkgDir"
Get-ChildItem -LiteralPath $electronDistPath -Force |
    Where-Object { $_.Name -ne 'electron.exe' } |
    ForEach-Object { Copy-Item -LiteralPath $_.FullName -Destination $pkgDir -Recurse -Force }
Copy-Item -LiteralPath (Join-Path $electronDistPath 'electron.exe') -Destination (Join-Path $pkgDir 'Shiori.exe') -Force
$electronVersion = (Get-Content (Join-Path $electronDistPath 'version') -Raw).Trim()

$appDir = Join-Path $pkgDir 'resources\app'
$appShellDir = Join-Path $appDir 'desktop-shell'
New-Item -ItemType Directory -Force -Path $appShellDir | Out-Null
@{
    name = 'shiori'
    version = $Version
    description = 'Shiori portable desktop (Electron shell + JVM engine)'
    main = 'desktop-shell/main.js'
    private = $true
} | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $appDir 'package.json') -Encoding utf8
foreach ($name in @('main.js', 'preload.js', 'engine.js', 'splash.html', 'icon.png')) {
    Copy-Item -LiteralPath (Join-Path $shellDirPath $name) -Destination (Join-Path $appShellDir $name) -Force
}

# --- 3. frontend build -------------------------------------------------------------------
Write-Host "copy frontend -> $pkgDir\frontend\dist"
$frontendTarget = Join-Path $pkgDir 'frontend\dist'
New-Item -ItemType Directory -Force -Path $frontendTarget | Out-Null
Copy-Item -LiteralPath (Join-Path $frontendDistPath 'index.html') -Destination $frontendTarget -Force
if (Test-Path (Join-Path $frontendDistPath 'assets')) {
    Copy-Item -LiteralPath (Join-Path $frontendDistPath 'assets') -Destination $frontendTarget -Recurse -Force
}
Get-ChildItem -LiteralPath $frontendDistPath -File |
    Where-Object { $_.Name -ne 'index.html' -and $_.Name -notlike 'index.wired-*' } |
    ForEach-Object { Copy-Item -LiteralPath $_.FullName -Destination $frontendTarget -Force }

# --- 4. engine jars ----------------------------------------------------------------------
Write-Host "copy engine jars ($($engineJars.Count)) -> $pkgDir\engine\lib"
New-Item -ItemType Directory -Force -Path (Join-Path $pkgDir 'engine\lib') | Out-Null
$engineJars | ForEach-Object { Copy-Item -LiteralPath $_.FullName -Destination (Join-Path $pkgDir 'engine\lib') -Force }

# --- 5. extension host runtime (slim suwayomi by default) --------------------------------
Write-Host "copy host runtime -> $pkgDir\host"
$hostTarget = Join-Path $pkgDir 'host'
New-Item -ItemType Directory -Force -Path $hostTarget | Out-Null
Copy-Item -Path (Join-Path $hostDistPath '*') -Destination $hostTarget -Recurse -Force
if (-not $FullSuwayomi) {
    Copy-Item -LiteralPath $slim -Destination (Join-Path $hostTarget 'lib\suwayomi.jar') -Force
    Write-Host "host: replaced lib/suwayomi.jar with slim $((Get-Item $slim).Length) bytes"
} else {
    Write-Host "host: keeping the full suwayomi.jar (-FullSuwayomi)"
}

# --- 6. data root + marker ---------------------------------------------------------------
Write-Host "create data/ and portable marker"
$dataDir = Join-Path $pkgDir 'data'
$extDir = Join-Path $dataDir 'extensions'
New-Item -ItemType Directory -Force -Path $extDir | Out-Null
Set-Content -LiteralPath (Join-Path $pkgDir 'shiori.portable') -Encoding utf8 -Value @"
Portable Shiori: data/ lives next to Shiori.exe and moves with the folder.
Marker file is read by the engine's DataLocator; data/ alone also counts as portable.
"@
Set-Content -LiteralPath (Join-Path $dataDir 'README.txt') -Encoding utf8 -Value @"
Shiori portable data root
=========================
Everything the app writes lives under this directory:
  databases/      engine SQLite database (shelf, chapters, progress, history, preferences)
  logs/           shiori.log (engine) and shell.log (Electron main process)
  host/           extension host AndroidCompat state
  extensions/     extension jars (optional, third-party; copy jars here or install via the UI)
  cache/          engine image cache
  downloads/      downloaded chapters (empty by default)
  electron/       Electron userData (window state, HTTP cache)

The folder moves with the package: close Shiori, move/copy the whole Shiori/ directory,
then run Shiori.exe again. No %APPDATA% or registry entries are used.
"@
Set-Content -LiteralPath (Join-Path $extDir 'README.txt') -Encoding utf8 -Value @"
Optional extension directory
============================
Put Tachiyomi/Komikku/Mihon extension .jar files here (or install them from
More -> Extensions inside the app). Jars in this directory are third-party code and are
NOT part of Shiori's source; delete/replace them freely.

In portable mode this directory wins even when it is empty, so the package never reads
%LOCALAPPDATA%\Tachidesk\extensions unless you explicitly copy something there.
"@
if ($ExtensionsDir) {
    $extSrc = Resolve-RepoPath $ExtensionsDir
    if (-not (Test-Path $extSrc)) { throw "extensions dir not found: $extSrc" }
    $extJars = Get-ChildItem -LiteralPath $extSrc -Filter *.jar -File
    foreach ($jar in $extJars) { Copy-Item -LiteralPath $jar.FullName -Destination $extDir -Force }
    Write-Host "copied $($extJars.Count) extension jar(s) into data/extensions"
}

# --- 7. README + license ----------------------------------------------------------------
$bundledExtensions = (Get-ChildItem -LiteralPath $extDir -Filter *.jar -File).Count
$readme = @"
Shiori $Version — Windows 便携版（解压即用，可整包迁移）
========================================================

一、运行
  双击 Shiori.exe。不需要另装 JDK、Node 或 Electron，也不需要管理员权限。
  首次启动需要几秒；启动失败会显示可读原因，不会停在空白窗口。

二、第一次使用
  Shiori 不提供漫画内容，也不附带第三方扩展。安装扩展后，扩展提供的书源才会出现在
  「浏览」里：
    更多 → 扩展 → 安装扩展…（选择 .apk 或 .jar）
  然后回到「浏览」，选一个书源，点进作品，在详情页加入书架即可开始阅读。
  扩展是第三方程序，安装后具备其自身的网络与解析能力，请只使用可信来源。扩展的作者、
  许可与可用性由扩展自身负责，与 Shiori 无关。

三、数据位置
  全部在本目录下：<本目录>\data\
    data\databases\shiori.db  书架、章节、阅读进度、历史、偏好
    data\logs\                引擎与外壳日志（遇到问题时提供这里的文件）
    data\host\                扩展宿主运行状态
    data\extensions\          你安装的扩展
    data\cache\               图片缓存
    data\electron\            窗口状态与界面缓存
  便携包只写本目录，不写 %APPDATA%，也不读写 %LOCALAPPDATA%\Tachidesk。

四、迁移与备份
  关闭程序后，把整个 Shiori 目录剪切/复制到新位置（路径可含空格与中文），再运行
  Shiori.exe；书架与进度随目录一起走。也可以「更多 → 数据与存储」导出备份文件。

五、随包组件与许可
  包内含 Electron/Chromium、jlink 生成的 Java 运行时、扩展宿主运行时等第三方组件，
  各自许可见 LICENSE 与 NOTICE。本包未附带任何第三方扩展或漫画内容。

六、卸载
  直接删除整个目录即可（数据也在里面）。没有注册表项，没有系统服务。
  如需保留书架，先复制 data\ 目录。
"@
if ($bundledExtensions -gt 0) {
    $readme += @"

注意：本次构建额外包含了 $bundledExtensions 个第三方扩展（-ExtensionsDir）。对外分发时
应省略该参数，避免把第三方程序与版权内容混入发行包。
"@
}
Set-Content -LiteralPath (Join-Path $pkgDir 'README.txt') -Value $readme -Encoding utf8

# License and provenance are part of the release, not optional packaging extras.
foreach ($releaseFile in @('LICENSE', 'NOTICE')) {
    $releaseSource = Resolve-RepoPath $releaseFile
    if (-not (Test-Path -LiteralPath $releaseSource)) {
        throw "release file missing: $releaseSource — a public build must ship $releaseFile"
    }
    Copy-Item -LiteralPath $releaseSource -Destination (Join-Path $pkgDir $releaseFile) -Force
}

# --- 8. manifest -------------------------------------------------------------------------
$files = Get-ChildItem -LiteralPath $pkgDir -Recurse -File
$totalBytes = ($files | Measure-Object -Property Length -Sum).Sum
$groups = $files | Group-Object {
    $rel = $_.FullName.Substring($pkgDir.Length + 1)
    $parts = $rel -split '\\'
    if ($parts.Count -ge 2) { "$($parts[0])\" } else { '(root)' }
} | Sort-Object { -($_.Group | Measure-Object -Property Length -Sum).Sum }
$manifest = New-Object System.Collections.Generic.List[string]
$manifest.Add("Shiori $Version portable package (Electron + JVM engine) manifest")
$manifest.Add("generated=$((Get-Date).ToString('yyyy-MM-dd HH:mm:ss'))")
$manifest.Add("packageVersion=$Version")
$manifest.Add("electronVersion=$electronVersion")
$manifest.Add("engineVersion=1.0.0")
$manifest.Add("hostSuwayomi=$(if ($FullSuwayomi) { 'full' } else { 'slim' })")
$manifest.Add("files=$($files.Count)")
$manifest.Add("totalMB=$([math]::Round($totalBytes / 1MB, 2))")
$manifest.Add("runtimeJava=$runtimeVersion")
$manifest.Add("runtimeModules=$moduleCount")
$manifest.Add("engineJars=$($engineJars.Count)")
$manifest.Add("extensionJars=$((Get-ChildItem -LiteralPath $extDir -Filter *.jar -File).Count)")
$manifest.Add('')
$manifest.Add('[groups: group files MB]')
foreach ($g in $groups) {
    $mb = [math]::Round((($g.Group | Measure-Object -Property Length -Sum).Sum) / 1MB, 2)
    $manifest.Add(("{0,-24} {1,6} {2,9}" -f $g.Name, $g.Count, $mb))
}
$manifest.Add('')
$manifest.Add('[host classpath.txt order]')
$i = 0
foreach ($line in $hostClasspath) { $i++; $manifest.Add(("{0,3}. {1}" -f $i, $line)) }
$manifest.Add('')
$manifest.Add('[top-level files by size]')
foreach ($f in ($files | Sort-Object Length -Descending | Select-Object -First 20)) {
    $rel = $f.FullName.Substring($pkgDir.Length + 1)
    $manifest.Add(("{0,-58} {1,10}" -f $rel, [math]::Round($f.Length / 1MB, 2)))
}
$manifestPath = Join-Path $pkgDir 'PACKAGE-MANIFEST.txt'
$manifest | Set-Content -LiteralPath $manifestPath -Encoding utf8

# --- 9. zip (one top-level Shiori/ folder) ------------------------------------------------
if (-not $SkipZip) {
    Write-Host "zip -> $zipPath"
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    [System.IO.Compression.ZipFile]::CreateFromDirectory(
        $pkgDir,
        $zipPath,
        [System.IO.Compression.CompressionLevel]::Optimal,
        $true
    )
    $zipMb = [math]::Round((Get-Item $zipPath).Length / 1MB, 2)
    Write-Host "zipMB=$zipMb"
}

$final = Get-DirSize $pkgDir
Write-Host "packageDir=$pkgDir"
Write-Host "files=$($final.Files) totalMB=$([math]::Round($final.Bytes / 1MB, 2))"
Write-Host "runtime=$runtimeVersion"
Write-Host "electron=$electronVersion engineJars=$($engineJars.Count) extensions=$((Get-ChildItem -LiteralPath $extDir -Filter *.jar -File).Count)"
if (-not $SkipZip) { Write-Host "zip=$zipPath" }
