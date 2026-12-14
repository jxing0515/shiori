package app.shiori.sourcehost.native

import app.shiori.sourcehost.api.HostPaths
import app.shiori.sourcehost.api.SourceDto
import app.shiori.sourcehost.native.extension.ExtensionIconCache
import app.shiori.sourcehost.native.extension.ExtensionIconExtractor
import app.shiori.sourcehost.native.extension.ExtensionIdentity
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.system.exitProcess

/**
 * T29 acceptance: extension icons extracted and cached by the host.
 *
 * Phase `first` (fresh work dirs):
 *  1. inventory every installed extension jar — extracted PNG vs text fallback, with the origin
 *     (embedded / manifest-icon / res-fallback / vector-only / no-icon);
 *  2. install a real extension APK through T22: the installed jar must embed the icon and the
 *     source must carry a `file:` `iconUrl`;
 *  3. add a legacy dex2jar jar (no resources, no sibling APK): it must fall back (iconUrl = null);
 *  4. install a patched higher version with a visibly different icon: the icon must refresh;
 *  5. copy the extracted icon to `docs/evidence/t29/` and record the cache state.
 *
 * Phase `verify` (new JVM, same dirs): the same `iconUrl` comes back and the cache file is not
 * rewritten — restarting does not re-parse APK resources.
 *
 * Usage (Gradle runs both phases):
 *   -Dshiori.t29.phase=first|verify
 *   -Dshiori.t29.dataDir=<dir>   (icon cache + marker + host data)
 *   -Dshiori.t29.extDir=<dir>    (temp extension dir shared by both phases)
 *   -Dshiori.t29.report=<path>
 */
fun main() {
    val phase = System.getProperty("shiori.t29.phase", "first")
    val workDir = Paths.get(System.getProperty("shiori.t29.dataDir") ?: "build/t29-icon-data").toAbsolutePath()
    val extDir = Paths.get(System.getProperty("shiori.t29.extDir") ?: "build/t29-icon-ext").toAbsolutePath()
    val reportPath = Paths.get(
        System.getProperty("shiori.t29.report") ?: "docs/evidence/t29/extension-icon-$phase-report.txt",
    ).toAbsolutePath()
    val evidenceDir = reportPath.parent
    val platformDir = HostPaths.defaultExtensionsDir()

    val lines = mutableListOf<String>()
    fun line(text: String) {
        println(text)
        lines += text
    }
    var passed = false

    line("== Shiori T29 extension icons acceptance (phase=$phase) ==")
    line("timestamp=${LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)}")
    line("workDir=$workDir")
    line("extensionsDir=$extDir")
    line("platformExtensions=$platformDir")
    line("java=${System.getProperty("java.version")}")

    var runtime: AndroidCompatRuntime? = null
    var host: NativeSourceHost? = null
    try {
        if (phase == "first") {
            workDir.toFile().deleteRecursively()
            extDir.toFile().deleteRecursively()
            Files.createDirectories(workDir)
            Files.createDirectories(extDir)
        }
        Files.createDirectories(extDir)
        val cache = ExtensionIconCache(workDir.resolve("icon-cache"))
        val rt = AndroidCompatRuntime(workDir.resolve("host-data"))
        runtime = rt
        rt.start()

        if (phase == "first") {
            inventoryPlatform(platformDir, cache, evidenceDir, ::line)

            val apk = platformDir.resolve("tachiyomi-zh.picacomic-v1.4.8.apk")
            require(Files.isRegularFile(apk)) { "test APK missing: $apk" }
            var picacomic: SourceDto
            var upgradedSource: SourceDto
            val hostInstance = NativeSourceHost(extDir, rt)
            host = hostInstance
            runBlocking {
                val installed = hostInstance.installExtension(apk.toString())
                require(installed.ok) { "install failed: ${installed.code}: ${installed.message}" }
                val installedJar = extDir.resolve(installed.fileName!!)
                require(Files.isRegularFile(installedJar)) { "installed jar missing: $installedJar" }
                val embedded = ZipFile(installedJar.toFile()).use { z ->
                    z.getEntry(ExtensionIconExtractor.EMBEDDED_ENTRY) != null
                }
                require(embedded) { "installed jar does not embed ${ExtensionIconExtractor.EMBEDDED_ENTRY}" }
                picacomic = requireNotNull(findPicacomic(hostInstance.listSources())) {
                    "picacomic source not listed after install"
                }
                val url = requireNotNull(picacomic.iconUrl) { "installed extension has no iconUrl" }
                val file = Path.of(java.net.URI(url))
                require(Files.isRegularFile(file)) { "iconUrl is not a readable file: $url" }
                line("installed_source name=${picacomic.name} url=$url embedded=true bytes=${Files.size(file)}")

                // Legacy dex2jar jar in the same directory: no resources -> text fallback.
                val legacyJar = platformDir.resolve("tachiyomi-zh.copymanga-v1.4.79.jar")
                if (Files.isRegularFile(legacyJar)) {
                    Files.copy(legacyJar, extDir.resolve(legacyJar.fileName), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    hostInstance.close()
                    val secondHost = NativeSourceHost(extDir, rt)
                    host = secondHost
                    val list = secondHost.listSources()
                    val copy = list.firstOrNull {
                        it.extensionPackage?.contains("copymanga", ignoreCase = true) == true ||
                            it.name.contains("拷贝") || it.name.contains("copy", ignoreCase = true)
                    }
                    requireNotNull(copy) { "copymanga source not listed" }
                    require(copy.iconUrl == null) { "legacy jar must fall back, got ${copy.iconUrl}" }
                    line("legacy_source name=${copy.name} url=${copy.iconUrl} fallback=true")
                }

                // Upgrade: same package, higher version, different icon bytes.
                val patched = workDir.resolve("picacomic-9.9.9.apk")
                patchApkVersion(apk, patched, "9.9.9", 99)
                val green = pngBytes(64, 64, 0x00CC66)
                replaceLargestResPng(patched, green)
                val upgraded = hostInstance.installExtension(patched.toString())
                require(upgraded.ok) { "upgrade failed: ${upgraded.code}: ${upgraded.message}" }
                upgradedSource = requireNotNull(findPicacomic(hostInstance.listSources())) {
                    "picacomic source missing after upgrade"
                }
                val newUrl = requireNotNull(upgradedSource.iconUrl) { "upgraded source has no icon" }
                require(newUrl != picacomic.iconUrl) { "icon URL did not change after upgrade" }
                val newBytes = Files.readAllBytes(Path.of(java.net.URI(newUrl)))
                require(newBytes.contentEquals(green)) { "upgraded icon is not the new icon" }
                line(
                    "upgrade_icon old=${picacomic.iconUrl} new=$newUrl bytes=${newBytes.size} " +
                        "matchesNewPng=true",
                )
                Files.createDirectories(evidenceDir)
                Files.write(evidenceDir.resolve("t29-installed-icon.png"), Files.readAllBytes(Path.of(java.net.URI(picacomic.iconUrl!!))))
                Files.write(evidenceDir.resolve("t29-upgraded-icon.png"), newBytes)
                line("evidenceIcons=$evidenceDir/t29-installed-icon.png,$evidenceDir/t29-upgraded-icon.png")
            }
            val cacheMtime = Files.getLastModifiedTime(Path.of(java.net.URI(upgradedSource.iconUrl!!))).toMillis()
            writeMarker(workDir, upgradedSource.iconUrl!!, cacheMtime)
            line("marker=${markerFile(workDir)}")
            line("cacheFiles=${listCache(workDir)}")
            line("result=PASS")
            passed = true
        } else {
            val marker = requireNotNull(readMarker(workDir)) { "no marker; run phase=first first" }
            val hostInstance = NativeSourceHost(extDir, rt)
            host = hostInstance
            val picacomic = runBlocking {
                requireNotNull(findPicacomic(hostInstance.listSources())) {
                    "picacomic source missing after restart"
                }
            }
            val url = requireNotNull(picacomic.iconUrl) { "iconUrl disappeared after restart" }
            require(url == marker.iconUrl) { "icon URL changed after restart: $url != ${marker.iconUrl}" }
            val iconFile = Path.of(java.net.URI(url))
            require(Files.isRegularFile(iconFile)) { "cached icon file missing: $iconFile" }
            val nowMtime = Files.getLastModifiedTime(iconFile).toMillis()
            require(nowMtime == marker.cacheMtime) {
                "cache file was rewritten after restart (mtime ${marker.cacheMtime} -> $nowMtime)"
            }
            line(
                "restart_icon name=${picacomic.name} url=$url bytes=${Files.size(iconFile)} " +
                    "mtime=$nowMtime unchanged=true",
            )
            line("cacheFiles=${listCache(workDir)}")
            line("result=PASS")
            passed = true
        }
    } catch (t: Throwable) {
        line("FAIL: ${t::class.java.simpleName}: ${t.message}")
        t.printStackTrace()
    } finally {
        runCatching { host?.close() }
    }

    if (!passed) lines += "result=FAIL"
    runCatching {
        Files.createDirectories(reportPath.parent)
        Files.writeString(reportPath, lines.joinToString("\n", postfix = "\n"))
        println("REPORT=$reportPath")
    }
    if (!passed) exitProcess(1)
    println("T29_EXTENSION_ICONS_ACCEPTANCE_OK")
}

private fun findPicacomic(sources: List<SourceDto>): SourceDto? = sources.firstOrNull {
    it.extensionPackage?.contains("picacomic", ignoreCase = true) == true ||
        it.name.contains("哔咔") ||
        it.name.contains("picacomic", ignoreCase = true)
}

private fun inventoryPlatform(
    platformDir: Path,
    cache: ExtensionIconCache,
    evidenceDir: Path,
    line: (String) -> Unit,
) {
    if (!Files.isDirectory(platformDir)) {
        line("inventory_total=SKIPPED(no platform extensions dir)")
        return
    }
    val jars = Files.list(platformDir).use { stream ->
        stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".jar", true) }
            // T51/H3: `base.jar` is not skipped by name anywhere any more — on this machine it is
            // the NHentai extension, and this inventory is informational (it feeds no assertion).
            .sorted()
            .toList()
    }
    var found = 0
    var fallback = 0
    val reasons = mutableMapOf<String, Int>()
    var saved = 0
    for (jar in jars) {
        val identity = runCatching { ExtensionIdentity.fromFileName(jar) }.getOrNull()
        val result = cache.resolve(jar, isApk = false, identity = identity)
        val bucket = result.origin.substringBefore(':')
        reasons[bucket] = (reasons[bucket] ?: 0) + 1
        if (result.iconUrl != null) {
            found++
            if (saved < 3) {
                runCatching {
                    Files.createDirectories(evidenceDir)
                    val target = evidenceDir.resolve("t29-platform-${jar.fileName.toString().removeSuffix(".jar")}.png")
                    Files.copy(Path.of(java.net.URI(result.iconUrl!!)), target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    line("inventory_icon_saved=$target")
                    saved++
                }
            }
        } else {
            fallback++
        }
        line("inventory jar=${jar.fileName} icon=${result.iconUrl != null} origin=${result.origin}")
    }
    line("inventory_total jars=${jars.size} extracted=$found fallback=$fallback reasons=$reasons")
}

private fun listCache(workDir: Path): List<String> {
    val dir = workDir.resolve("icon-cache")
    if (!Files.isDirectory(dir)) return emptyList()
    return Files.list(dir).use { stream -> stream.map { it.fileName.toString() }.sorted().toList() }
}

private fun markerFile(workDir: Path): Path = workDir.resolve("t29-marker.txt")

private data class Marker(val iconUrl: String, val cacheMtime: Long)

private fun writeMarker(workDir: Path, iconUrl: String, cacheMtime: Long) {
    Files.writeString(markerFile(workDir), "$iconUrl\n$cacheMtime\n")
}

private fun readMarker(workDir: Path): Marker? {
    val file = markerFile(workDir)
    if (!Files.isRegularFile(file)) return null
    val lines = Files.readAllLines(file)
    if (lines.size < 2) return null
    return Marker(lines[0], lines[1].toLongOrNull() ?: return null)
}

// --- APK icon fixture helpers ------------------------------------------------------------

private fun pngBytes(width: Int, height: Int, rgb: Int): ByteArray {
    val image = java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_ARGB)
    val graphics = image.createGraphics()
    graphics.color = java.awt.Color(rgb)
    graphics.fillRect(0, 0, width, height)
    graphics.dispose()
    return java.io.ByteArrayOutputStream().use { out ->
        javax.imageio.ImageIO.write(image, "png", out)
        out.toByteArray()
    }
}

/** Rewrites [apk] so the largest `res/**/*.png` is replaced by [png] (a visibly different icon). */
private fun replaceLargestResPng(apk: Path, png: ByteArray) {
    ZipFile(apk.toFile()).use { zip ->
        val names = zip.entries().asSequence().filter { !it.isDirectory }.map { it.name }.toList()
        val pngs = names.filter { it.startsWith("res/") && it.endsWith(".png", true) }
        fun area(name: String): Long = zip.getInputStream(zip.getEntry(name)).use { input ->
            val bytes = input.readBytes()
            if (bytes.size < 24) {
                0L
            } else {
                fun be(offset: Int): Long = ((bytes[offset].toLong() and 0xFF) shl 24) or
                    ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
                    ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
                    (bytes[offset + 3].toLong() and 0xFF)
                be(16) * be(20)
            }
        }
        val target = pngs.maxByOrNull { area(it) } ?: error("no res PNG in $apk")
        val tmp = apk.resolveSibling("${apk.fileName}.tmp")
        ZipOutputStream(Files.newOutputStream(tmp)).use { out ->
            for (name in names) {
                out.putNextEntry(ZipEntry(name))
                if (name == target) {
                    out.write(png)
                } else {
                    zip.getInputStream(zip.getEntry(name)).use { it.copyTo(out) }
                }
                out.closeEntry()
            }
        }
        tmp
    }.let { tmp -> Files.move(tmp, apk, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
}

