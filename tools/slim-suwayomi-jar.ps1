<#
.SYNOPSIS
    Builds a slim replacement for Suwayomi's fat jar: only the packages the lightweight
    extension host actually loads (T2R/T8 dependency inventory, NATIVE_HOST.md §5).

.DESCRIPTION
    The original suwayomi.jar is 183 MB because it also ships the Suwayomi HTTP server,
    GraphQL API, WebUI, updater, H2 database, CEF, fonts and Android resource blobs. The
    lightweight host (androidcompat + extension loading) loads 821 classes and touches
    none of that business layer.

    This script keeps an explicit whitelist of package prefixes and drops everything else,
    then writes a manifest with per-prefix sizes so the result stays explainable.

    Whitelist rationale (verified with `-verbose:class`, see docs/guides/NATIVE_HOST.md §5):
      xyz/nulldev/androidcompat   AndroidCompat itself (Context, package manager, prefs, res)
      xyz/nulldev/ts/config       ConfigManager / HOCON config modules AndroidCompat needs
      android/                    the emulated Android framework classes
      androidx/preference/        ConfigurableSource compatibility
      com/typesafe/config         HOCON parser
      io/github/config4k/         HOCON -> data class binding
      org/koin/                   AndroidCompat's DI container
      io/github/oshai/            kotlin-logging
      org/slf4j/, ch/qos/logback/ logging backend
      com/ibm/icu/                text/locale support used by AndroidCompat resources
      com/sun/jna/                native calls used by AndroidCompat (AppDirs, files)
      ca/gosyer/appdirs/          platform data dirs (still used for non-redirected defaults)
      com/russhwolf/settings/     AndroidCompat prefs
      com/android/internal/       android.internal.R helpers
      com/google/gson/            JSON shared preferences
      localization/, files/, assets/   AndroidCompat resource bundles
      compat-reference.conf, AndroidManifest.xml, META-INF/MANIFEST.MF, META-INF/services/*
    Deliberately dropped: suwayomi/tachidesk (HTTP server/DB/updater), graphql/,
    res/ + resources.arsc + AndroidManifest resource blobs, font/, WebUI.zip, native/,
    okhttp3/ (Shiori provides OkHttp 5), com/oracle, org/graalvm, org/apache, org/eclipse,
    org/bouncycastle, org/postgresql, tools/, jakarta/, dorkbox/, etc.

.PARAMETER Source
    The full suwayomi.jar to slim.

.PARAMETER Destination
    Output jar path (overwritten).

.PARAMETER IncludeAndroidResources
    Also keep res/ + resources.arsc (~36 MB raw). Only needed if an extension actually reads
    Android resources; the default whitelist already keeps localization/ and compat-reference.conf.

.PARAMETER ManifestPath
    Where to write the human-readable manifest (default: <Destination>.manifest.txt).

.EXAMPLE
    pwsh tools/slim-suwayomi-jar.ps1 -Source ..\_spike\suwayomi\suwayomi.jar -Destination build\t7\suwayomi-slim.jar
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$Source,
    [Parameter(Mandatory = $true)][string]$Destination,
    [switch]$IncludeAndroidResources,
    [string]$ManifestPath
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem

$sourcePath = (Resolve-Path $Source).Path
if (-not (Test-Path $sourcePath)) { throw "source jar not found: $Source" }
$destPath = [System.IO.Path]::GetFullPath($Destination)
if (-not $ManifestPath) { $ManifestPath = "$destPath.manifest.txt" }

# --- whitelist -------------------------------------------------------------------------
$keepPrefixes = @(
    'xyz/nulldev/androidcompat/',
    'xyz/nulldev/ts/config/',
    'android/',
    'androidx/preference/',
    # Optional codecs are extension ABI, not a second copy of OkHttp core (T67).
    'okhttp3/brotli/', 'okhttp3/zstd/', 'org/brotli/dec/', 'com/squareup/zstd/',
    'com/typesafe/config/',
    'io/github/config4k/',
    'org/koin/',
    'io/github/oshai/',
    'org/slf4j/',
    'ch/qos/logback/',
    'com/ibm/icu/',
    'com/sun/jna/',
    'ca/gosyer/appdirs/',
    'com/russhwolf/settings/',
    'com/android/internal/',
    'com/google/gson/',
    'localization/',
    'files/',
    'assets/'
)
$keepExact = @('compat-reference.conf', 'AndroidManifest.xml', 'META-INF/MANIFEST.MF')
$keepMetaPrefixes = @('META-INF/services/')

if ($IncludeAndroidResources) {
    $keepPrefixes += @('res/')
    $keepExact += @('resources.arsc')
}

function Test-Keep([string]$name) {
    foreach ($p in $keepPrefixes) { if ($name.StartsWith($p, [System.StringComparison]::Ordinal)) { return $true } }
    foreach ($p in $keepMetaPrefixes) { if ($name.StartsWith($p, [System.StringComparison]::Ordinal)) { return $true } }
    if ($keepExact -contains $name) { return $true }
    if ($name -cmatch '^jni/[^/]+/(zstd-kmp\.dll|libzstd-kmp\.(so|dylib))$') { return $true }
    # Root-level HOCON references: ConfigManager merges `server-reference.conf` (server keys) and
    # `compat-reference.conf`; missing one fails AndroidCompat boot with "No configuration
    # setting found for key 'server'". They are tiny, so keep every root-level *.conf.
    if ($name -notmatch '/' -and $name.EndsWith('.conf', [System.StringComparison]::Ordinal)) { return $true }
    return $false
}

function Get-Group([string]$name) {
    $idx = $name.IndexOf('/')
    if ($idx -lt 0) { return '(root)' }
    $first = $name.Substring(0, $idx)
    $second = $name.IndexOf('/', $idx + 1)
    if ($second -lt 0) { return "$first/" }
    return $name.Substring(0, $second)
}

# --- build -----------------------------------------------------------------------------
$destDir = [System.IO.Path]::GetDirectoryName($destPath)
if ($destDir -and -not (Test-Path $destDir)) { New-Item -ItemType Directory -Force -Path $destDir | Out-Null }
# [System.IO.File]::Create below truncates an existing file, so no pre-delete is needed.

$groups = @{}
$keptCount = 0; $dropCount = 0; $keptRaw = 0L; $dropRaw = 0L
$droppedTop = @{}

$src = [System.IO.Compression.ZipFile]::OpenRead($sourcePath)
try {
    $dstStream = [System.IO.File]::Create($destPath)
    $dst = New-Object System.IO.Compression.ZipArchive($dstStream, [System.IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach ($entry in $src.Entries) {
            $name = $entry.FullName
            if ($name.EndsWith('/')) { continue }
            if (Test-Keep $name) {
                $new = $dst.CreateEntry($name, [System.IO.Compression.CompressionLevel]::Optimal)
                $new.LastWriteTime = $entry.LastWriteTime
                $in = $entry.Open(); $out = $new.Open()
                try { $in.CopyTo($out) } finally { $out.Dispose(); $in.Dispose() }
                $keptCount++; $keptRaw += $entry.Length
                $g = Get-Group $name
                if (-not $groups.ContainsKey($g)) { $groups[$g] = @{ count = 0; raw = 0L } }
                $groups[$g].count++; $groups[$g].raw += $entry.Length
            } else {
                $dropCount++; $dropRaw += $entry.Length
                $g = Get-Group $name
                if (-not $droppedTop.ContainsKey($g)) { $droppedTop[$g] = @{ count = 0; raw = 0L } }
                $droppedTop[$g].count++; $droppedTop[$g].raw += $entry.Length
            }
        }
    } finally { $dst.Dispose(); $dstStream.Dispose() }
} finally { $src.Dispose() }

$result = Get-Item $destPath
$origSize = (Get-Item $sourcePath).Length

$lines = New-Object System.Collections.Generic.List[string]
$lines.Add("slim suwayomi jar manifest")
$lines.Add("generated=$((Get-Date).ToString('yyyy-MM-dd HH:mm:ss'))")
$lines.Add("source=$sourcePath ($([math]::Round($origSize/1MB,2)) MB)")
$lines.Add("destination=$destPath ($([math]::Round($result.Length/1MB,2)) MB)")
$lines.Add("includeAndroidResources=$($IncludeAndroidResources.IsPresent)")
$lines.Add("keptEntries=$keptCount droppedEntries=$dropCount")
$lines.Add("keptRawMB=$([math]::Round($keptRaw/1MB,2)) droppedRawMB=$([math]::Round($dropRaw/1MB,2))")
$lines.Add("")
$lines.Add('[kept groups: group entries rawMB]')
foreach ($kv in ($groups.GetEnumerator() | Sort-Object { -$_.Value.raw })) {
    $lines.Add(("{0,-36} {1,6} {2,8}" -f $kv.Key, $kv.Value.count, [math]::Round($kv.Value.raw / 1MB, 2)))
}
$lines.Add("")
$lines.Add('[dropped groups: group entries rawMB]')
foreach ($kv in ($droppedTop.GetEnumerator() | Sort-Object { -$_.Value.raw } | Select-Object -First 30)) {
    $lines.Add(("{0,-36} {1,6} {2,8}" -f $kv.Key, $kv.Value.count, [math]::Round($kv.Value.raw / 1MB, 2)))
}
$lines | Set-Content -Path $ManifestPath -Encoding utf8
$lines | ForEach-Object { Write-Host $_ }
Write-Host "manifest=$ManifestPath"
