<#
.SYNOPSIS
    Assembles the portable Shiori distribution (extract-and-run zip) from the T9 host runtime
    and the Compose Desktop app image.

.DESCRIPTION
    Layout produced (zip root = `Shiori-<version>-win-x64.zip`, one top-level `Shiori/` folder):

        Shiori/
          Shiori.exe                 jpackage launcher (embedded JRE, no system JDK needed)
          runtime/                   jpackage JRE
          app/
            Shiori.cfg               UI-process classpath (never lists android/Suwayomi jars)
            *.jar                    Compose + Shiori modules
            host/                    out-of-process extension host (T9 hostDist)
              lib/*.jar              source-api, core-common, source-ipc, host-native, slim suwayomi
              classpath.txt          ordered classpath (Shiori ABI first, suwayomi-slim LAST)
          data/                      portable data root (created / migrated by the app)
            extensions/              extension jars (optional, user-managed)
          shiori.portable            portable marker (also implied by the data/ directory)
          README.txt                 how to run / where data lives / how to move it
          PACKAGE-MANIFEST.txt       file counts and sizes per directory

    Why the host lives in `app/host`: `HostLauncher.applicationDirectory()` resolves the app
    directory from the code source, which in a jpackage image is `app/` (jars) — so
    `<pkg>/app/host` is found without any extra system property.

    The UI process classpath (Shiori.cfg) is NOT modified: the host classpath is explicit
    (`classpath.txt`), so no Android/Suwayomi jar ever enters the UI JVM.

.PARAMETER AppImage
    jpackage app image produced by `:desktop:createDistributable`
    (default: desktop/build/compose/binaries/main/app/Shiori).

.PARAMETER HostDist
    Host runtime produced by `:source-host-native:hostDist`
    (default: source-host-native/build/host-dist).

.PARAMETER OutDir
    Directory to assemble into (default: build/portable).

.PARAMETER Version
    Package version shown in the zip name (default: 1.0.0).

.PARAMETER ExtensionsDir
    Optional directory whose *.jar are copied into data/extensions (user-supplied third-party
    extensions; they are not part of Shiori's source).

.PARAMETER SkipZip
    Assemble the folder only (faster for local verification).

.EXAMPLE
    pwsh tools/package-portable.ps1 -ExtensionsDir "$env:LOCALAPPDATA\Tachidesk\extensions"
#>
[CmdletBinding()]
param(
    [string]$AppImage = 'desktop/build/compose/binaries/main/app/Shiori',
    [string]$HostDist = 'source-host-native/build/host-dist',
    [string]$OutDir = 'build/portable',
    [string]$Version = '1.0.0',
    [string]$ExtensionsDir,
    [string]$JavaHome,
    [switch]$SkipZip
)

$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
Set-Location $repo

function Resolve-RepoPath([string]$p) {
    if ([System.IO.Path]::IsPathRooted($p)) { return [System.IO.Path]::GetFullPath($p) }
    return [System.IO.Path]::GetFullPath((Join-Path $repo $p))
}

$appImagePath = Resolve-RepoPath $AppImage
$hostDistPath = Resolve-RepoPath $HostDist
$outRoot = Resolve-RepoPath $OutDir
$pkgDir = Join-Path $outRoot 'Shiori'
$zipPath = Join-Path $outRoot "Shiori-$Version-win-x64.zip"

# --- preconditions ---------------------------------------------------------------------
if (-not (Test-Path (Join-Path $appImagePath 'Shiori.exe'))) {
    throw "app image not found: $appImagePath\Shiori.exe — run :desktop:createDistributable first"
}
if (-not (Test-Path (Join-Path $hostDistPath 'classpath.txt'))) {
    throw "host runtime not found: $hostDistPath\classpath.txt — run :source-host-native:hostDist first"
}
$hostClasspath = Get-Content (Join-Path $hostDistPath 'classpath.txt') | Where-Object { $_.Trim() -ne '' }
if (-not ($hostClasspath | Where-Object { $_ -match 'suwayomi' })) {
    throw "host classpath.txt has no suwayomi jar entry — refusing to package a host that cannot load AndroidCompat"
}
if ($hostClasspath[-1] -notmatch 'suwayomi') {
    throw "suwayomi jar must be the LAST entry in classpath.txt (T2R classpath contract), got '$($hostClasspath[-1])'"
}

# --- assemble --------------------------------------------------------------------------
if (Test-Path $pkgDir) {
    throw "output package already exists: $pkgDir — delete that directory first so the assembly cannot mix old and new jars."
}
New-Item -ItemType Directory -Force -Path $pkgDir | Out-Null

Write-Host "copy app image -> $pkgDir"
Copy-Item -Path (Join-Path $appImagePath '*') -Destination $pkgDir -Recurse -Force

# --- runtime: add the `java` launcher the host subprocess needs -------------------------
# jpackage's jlink image ships jvm.dll + modules but NO bin/java.exe (the GUI launcher embeds
# the JVM). HostLauncher starts the extension host with `<java.home>/bin/java.exe`, so the
# launcher has to be present or the host can never boot. Copy it from the JDK that built the
# image and prove it runs.
$runtimeJava = Join-Path $pkgDir 'runtime\bin\java.exe'
if (-not (Test-Path $runtimeJava)) {
    $jh = if ($JavaHome) { $JavaHome } elseif ($env:JAVA_HOME) { $env:JAVA_HOME } else { $null }
    if (-not $jh) { throw "runtime/bin/java.exe missing and neither -JavaHome nor JAVA_HOME is set" }
    $srcJava = Join-Path $jh 'bin\java.exe'
    if (-not (Test-Path $srcJava)) { throw "no java.exe in $jh" }
    Copy-Item $srcJava $runtimeJava -Force
    Write-Host "runtime: added java launcher from $srcJava"
} else {
    Write-Host "runtime: java launcher already present"
}
$versionOut = & $runtimeJava -version 2>&1 | Out-String
if ($versionOut -notmatch 'version') { throw "runtime java.exe does not run: $versionOut" }
Write-Host "runtime: $((($versionOut -split "`n")[0]).Trim())"

# jpackage's jdeps pass can miss modules (java.sql was missing in the first T7 build and broke
# SQLDelight with NoClassDefFoundError). Assert the ones the app/host actually need.
$moduleList = & $runtimeJava --list-modules 2>&1 | Out-String
foreach ($required in @('java.sql', 'java.desktop', 'java.logging', 'jdk.crypto.ec')) {
    if ($moduleList -notmatch "(?m)^$([regex]::Escape($required))@") {
        throw "packaged runtime is missing module '$required' — add it to nativeDistributions.modules"
    }
}
Write-Host "runtime: required modules present (java.sql/java.desktop/java.logging/jdk.crypto.ec)"

Write-Host "copy host runtime -> $pkgDir\app\host"
$hostTarget = Join-Path $pkgDir 'app\host'
New-Item -ItemType Directory -Force -Path $hostTarget | Out-Null
Copy-Item -Path (Join-Path $hostDistPath '*') -Destination $hostTarget -Recurse -Force

$dataTarget = Join-Path $pkgDir 'data'
$extTarget = Join-Path $dataTarget 'extensions'
New-Item -ItemType Directory -Force -Path $extTarget | Out-Null
Set-Content -Path (Join-Path $pkgDir 'shiori.portable') -Value 'Portable Shiori: data/ lives next to Shiori.exe and moves with the folder.' -Encoding utf8

if ($ExtensionsDir) {
    $extSrc = Resolve-RepoPath $ExtensionsDir
    if (-not (Test-Path $extSrc)) { throw "extensions dir not found: $extSrc" }
    $jars = Get-ChildItem -Path $extSrc -Filter *.jar -File
    foreach ($jar in $jars) { Copy-Item $jar.FullName (Join-Path $extTarget $jar.Name) -Force }
    Write-Host "copied $($jars.Count) extension jar(s) into data/extensions"
}

# --- README ----------------------------------------------------------------------------
$readme = @"
Shiori $Version — 便携版（解压即用，可整包迁移）
==================================================

一、怎么运行
  双击 Shiori.exe 即可。不需要安装 JDK、不需要安装 Suwayomi、不需要管理员权限。
  内置运行环境在 runtime\ 目录，扩展宿主在 app\host\ 目录。

二、数据在哪
  全部在这个目录里：<本目录>\data\
    data\shiori.db           书架、漫画、章节、阅读进度、历史、偏好
    data\logs\shiori.log     运行日志（启动时会打印数据目录与宿主目录）
    data\cache\images\       Coil 图片缓存
    data\host\               扩展宿主的 Android 兼容层文件（android-compat\appdata\...）
    data\extensions\         扩展 jar（可选；放进去后重启生效）

  数据目录的判定顺序：
    1) -Dshiori.dataDir=<路径>            （显式指定，高级用法）
    2) 本目录存在 data\ 或 shiori.portable （便携模式 ← 本包使用的模式）
    3) 否则回退 %APPDATA%\Shiori           （普通安装）
  关于页与日志都会显示实际使用的数据目录，三者必须一致。

三、怎么迁移
  直接关闭程序，把整个 Shiori 目录剪切/复制到新位置（或别的电脑），再双击 Shiori.exe。
  书架与阅读进度都在 data\ 里，随目录一起搬走；不需要重新登录或重新导入。

四、扩展
  在「更多 → 设置 → 扩展」里可以直接安装 .apk / .jar：选文件后由扩展宿主进程完成
  APK→jar 转换、校验和热加载，源列表立即出现新源，不需要重启应用。
  也可以把 Komikku/Tachiyomi 扩展 jar 手工放进 data\extensions\ 后重启。
  本包若附带了扩展，它们来自第三方作者（各自许可证），可以自行删除或替换；
  Shiori 本体不含这些代码。APK 转换工具链在 app\host\dex-tools\，不要删除。

五、备份与迁移（数据）
  data\ 目录本身就是完整备份：关闭程序后复制整个 Shiori 目录即可迁移书架、阅读进度、
  历史、设置与扩展状态。数据层的备份/恢复能力（zip 导出、合并/覆盖导入）已随包提供，
  设置页尚未接入入口；需要时请用数据目录复制，或参考 docs\BACKUP.md 的 API。

六、卸载
  直接删除整个目录即可（数据也在里面）。没有注册表项、没有系统服务。

七、内容与来源
  Shiori 基于 Komikku（上游 komikku_img_upscale，GPLv3）移植。扩展宿主只使用 Suwayomi
  的 AndroidCompat 兼容层（androidcompat），不启动 Suwayomi 服务、不占 4567 端口、
  不产生 Suwayomi 数据库。PACKAGE-MANIFEST.txt 列出了包内文件与体积构成。
"@
Set-Content -Path (Join-Path $pkgDir 'README.txt') -Value $readme -Encoding utf8

# --- manifest --------------------------------------------------------------------------
$files = Get-ChildItem -Path $pkgDir -Recurse -File
$totalBytes = ($files | Measure-Object -Property Length -Sum).Sum
$groups = $files | Group-Object { $rel = $_.FullName.Substring($pkgDir.Length + 1); $parts = $rel -split '\\'; if ($parts.Count -ge 2) { "$($parts[0])\" } else { '(root)' } } |
    Sort-Object { -($_.Group | Measure-Object -Property Length -Sum).Sum }
$manifest = New-Object System.Collections.Generic.List[string]
$manifest.Add("Shiori $Version portable package manifest")
$manifest.Add("generated=$((Get-Date).ToString('yyyy-MM-dd HH:mm:ss'))")
$manifest.Add("packageDir=$pkgDir")
$manifest.Add("files=$($files.Count)")
$manifest.Add("totalMB=$([math]::Round($totalBytes/1MB,2))")
$manifest.Add("")
$manifest.Add('[groups: group files MB]')
foreach ($g in $groups) {
    $mb = [math]::Round((($g.Group | Measure-Object -Property Length -Sum).Sum)/1MB, 2)
    $manifest.Add(("{0,-28} {1,6} {2,9}" -f $g.Name, $g.Count, $mb))
}
$manifest.Add("")
$manifest.Add('[host classpath.txt order]')
$i = 0
foreach ($line in $hostClasspath) { $i++; $manifest.Add(("{0,3}. {1}" -f $i, $line)) }
$manifest.Add("")
$manifest.Add('[top-level files by size]')
foreach ($f in ($files | Sort-Object Length -Descending | Select-Object -First 25)) {
    $rel = $f.FullName.Substring($pkgDir.Length + 1)
    $manifest.Add(("{0,-60} {1,10}" -f $rel, [math]::Round($f.Length/1MB, 2)))
}
$manifestPath = Join-Path $pkgDir 'PACKAGE-MANIFEST.txt'
$manifest | Set-Content -Path $manifestPath -Encoding utf8

# --- zip -------------------------------------------------------------------------------
if (-not $SkipZip) {
    Write-Host "zip -> $zipPath"
    # -Force overwrites an existing zip, so no pre-delete is needed.
    Compress-Archive -Path $pkgDir -DestinationPath $zipPath -CompressionLevel Optimal -Force
    $zipMb = [math]::Round((Get-Item $zipPath).Length / 1MB, 2)
    Write-Host "zipMB=$zipMb"
}

Write-Host "packageDir=$pkgDir"
Write-Host "files=$($files.Count) totalMB=$([math]::Round($totalBytes/1MB,2))"
$manifest | ForEach-Object { Write-Host $_ }
