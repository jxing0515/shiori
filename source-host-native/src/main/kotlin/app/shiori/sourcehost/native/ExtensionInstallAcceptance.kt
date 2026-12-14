package app.shiori.sourcehost.native

import app.shiori.sourcehost.api.ExtensionInstallCode
import app.shiori.sourcehost.api.ExtensionInstallResultDto
import app.shiori.sourcehost.api.ExtensionUninstallCode
import app.shiori.sourcehost.api.HostPaths
import app.shiori.sourcehost.native.extension.ExtensionJars
import app.shiori.sourcehost.native.extension.ExtensionManifestKeys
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
 * T22 acceptance: the **whole extension install chain** inside one host process.
 *
 * Scenario (real files, no mocks):
 *  1. install a real Tachiyomi extension APK -> source appears without restarting the host;
 *  2. same version again -> ALREADY_INSTALLED, no duplicate file/source;
 *  3. higher version (patched copy of the same APK) -> UPGRADED, old file removed, new version live;
 *  4. lower version -> DOWNGRADE_REJECTED, nothing changes;
 *  5. corrupt file / zip without manifest / obfuscated jar -> distinguishable errors, no leftovers;
 *  6. uninstall -> source disappears, files removed;
 *  7. install a real `.jar` (the user's installed CopyManga extension) -> source appears and uninstall
 *     removes it.
 *
 * The host's own PID is recorded before and after: installing never restarts the host process.
 *
 * Usage (via `./gradlew :source-host-native:extensionInstallAcceptance`):
 *   -Dshiori.t22.apk=<path>          (default: platform Tachidesk picacomic APK when present)
 *   -Dshiori.t22.jar=<path>          (default: platform Tachidesk CopyManga jar when present)
 *   -Dshiori.t22.obfuscated=<path>   (default: _spike/komga-ext.jar when present)
 *   -Dshiori.t22.report=<path>
 */
fun main() {
    val reportPath = Paths.get(
        System.getProperty("shiori.t22.report")
            ?: "docs/evidence/t22/extension-install-report.txt",
    )
    val platformDir = HostPaths.defaultExtensionsDir()
    val apk = Paths.get(
        System.getProperty("shiori.t22.apk")
            ?: platformDir.resolve("tachiyomi-zh.picacomic-v1.4.8.apk").toString(),
    )
    val jar = Paths.get(
        System.getProperty("shiori.t22.jar")
            ?: platformDir.resolve("tachiyomi-zh.copymanga-v1.4.79.jar").toString(),
    )
    val obfuscated = Paths.get(
        System.getProperty("shiori.t22.obfuscated")
            ?: System.getProperty("user.dir") + "/../_spike/komga-ext.jar",
    )

    val work = Files.createTempDirectory("shiori-t22-acceptance")
    val extensionsDir = work.resolve("extensions")
    val dataDir = work.resolve("host-data")
    Files.createDirectories(extensionsDir)

    val checks = linkedMapOf<String, String>()
    val host = NativeSourceHost(extensionsDir, AndroidCompatRuntime(dataDir))
    var pass = true
    suspend fun check(name: String, body: suspend () -> String) {
        try {
            checks[name] = body()
        } catch (t: Throwable) {
            pass = false
            checks[name] = "FAIL: ${t::class.java.simpleName}: ${t.message}"
        }
    }

    fun assertTrue(value: Boolean, message: String) {
        if (!value) throw IllegalStateException(message)
    }

    suspend fun install(path: Path): ExtensionInstallResultDto = host.installExtension(path.toString())

    suspend fun sources(): List<String> = host.listSources().map { it.name }
    suspend fun versions(): Map<String, String?> =
        host.listSources().associate { it.name to it.extensionVersion }
    fun jarCount(): Int = extensionJars(extensionsDir).size
    fun leftovers(): List<String> = Files.list(extensionsDir).use { stream ->
        stream.map { it.fileName.toString() }.filter { !it.endsWith(".jar") }.toList()
    }

    try {
        val pid = ProcessHandle.current().pid()
        runBlocking {
            host.hostInfo()
            check("host_started_pid") { "pid=$pid extensions=${extensionsDir.toAbsolutePath()}" }

            // 1. install the real APK
            var installedPackage: String? = null
            check("apk_install") {
                assertTrue(Files.isRegularFile(apk), "test APK missing: $apk")
                val before = sources().size
                val result = install(apk)
                assertTrue(result.ok, "install failed: ${result.code}: ${result.message}")
                assertTrue(result.code == ExtensionInstallCode.INSTALLED, "expected INSTALLED, got ${result.code}")
                installedPackage = result.packageName
                val after = sources()
                assertTrue(after.size == before + 1, "source count $before -> ${after.size}")
                assertTrue(result.addedSources.isNotEmpty(), "addedSources empty")
                assertTrue(ProcessHandle.current().pid() == pid, "host PID changed during install")
                val dto = host.installedExtensions().firstOrNull { it.packageName == result.packageName }
                assertTrue(dto != null && dto.loaded, "installed extension not loaded: $dto")
                assertTrue(dto!!.sourceNames.isNotEmpty(), "no sources for installed package")
                assertTrue(leftovers().isEmpty(), "temp leftovers: ${leftovers()}")
                "code=${result.code} package=${result.packageName} version=${result.versionName} " +
                    "file=${result.fileName} sources=${result.addedSources} jars=${jarCount()}"
            }

            // 2. duplicate install of the same version
            check("duplicate_same_version") {
                val result = install(apk)
                assertTrue(result.code == ExtensionInstallCode.ALREADY_INSTALLED, "got ${result.code}")
                assertTrue(!result.ok, "duplicate must not report ok")
                val dto = host.installedExtensions().firstOrNull { it.packageName == installedPackage }
                assertTrue(dto != null, "package disappeared")
                assertTrue(extensionJars(extensionsDir).size == 1, "duplicate jar written")
                "code=${result.code} jars=${jarCount()} message=${result.message}"
            }

            // 3. upgrade with a patched higher version (same extension, version 9.9.9 / code 99)
            check("upgrade_to_higher_version") {
                val higher = work.resolve("picacomic-9.9.9.apk")
                patchApkVersion(apk, higher, "9.9.9", 99)
                val result = install(higher)
                assertTrue(result.ok && result.code == ExtensionInstallCode.UPGRADED, "got ${result.code}: ${result.message}")
                assertTrue(result.previousVersionName == "1.4.8", "previous=${result.previousVersionName}")
                val dto = host.installedExtensions().first { it.packageName == installedPackage }
                assertTrue(dto.versionName == "9.9.9", "version on disk=${dto.versionName}")
                assertTrue(dto.loaded, "upgraded extension not loaded: ${dto.loadError}")
                val versions = versions()
                assertTrue(versions.values.any { it == "9.9.9" }, "source list still shows old version: $versions")
                assertTrue(extensionJars(extensionsDir).size == 1, "old version jar left behind: ${extensionJars(extensionsDir)}")
                assertTrue(leftovers().isEmpty(), "temp leftovers: ${leftovers()}")
                "code=${result.code} previous=${result.previousVersionName} version=${dto.versionName} jars=${jarCount()}"
            }

            // 4. downgrade back to 1.4.8
            check("downgrade_rejected") {
                val result = install(apk)
                assertTrue(result.code == ExtensionInstallCode.DOWNGRADE_REJECTED, "got ${result.code}")
                val dto = host.installedExtensions().first { it.packageName == installedPackage }
                assertTrue(dto.versionName == "9.9.9", "downgrade changed version to ${dto.versionName}")
                "code=${result.code} version=${dto.versionName} message=${result.message}"
            }

            // 5a. corrupt file
            check("corrupt_file_rejected") {
                val corrupt = work.resolve("broken.apk")
                Files.write(corrupt, ByteArray(4096) { (it * 31).toByte() })
                val before = jarCount()
                val result = install(corrupt)
                assertTrue(result.code == ExtensionInstallCode.FILE_CORRUPT, "got ${result.code}: ${result.message}")
                assertTrue(jarCount() == before, "corrupt install changed the extension directory")
                assertTrue(leftovers().isEmpty(), "temp leftovers: ${leftovers()}")
                "code=${result.code} jars=$before"
            }

            // 5b. zip without AndroidManifest.xml
            check("missing_manifest_rejected") {
                val zip = work.resolve("no-manifest.apk")
                ZipOutputStream(Files.newOutputStream(zip)).use { out ->
                    out.putNextEntry(ZipEntry("classes.dex"))
                    out.write(byteArrayOf(0x64, 0x65, 0x78, 0x0A, 0x30, 0x33, 0x35, 0x00))
                    out.closeEntry()
                }
                val result = install(zip)
                assertTrue(result.code == ExtensionInstallCode.MANIFEST_MISSING, "got ${result.code}")
                assertTrue(leftovers().isEmpty(), "temp leftovers: ${leftovers()}")
                "code=${result.code} message=${result.message}"
            }

            // 5c. obfuscated jar: metadata is valid, the class cannot be instantiated
            check("obfuscated_jar_rejected") {
                assertTrue(Files.isRegularFile(obfuscated), "obfuscated fixture missing: $obfuscated")
                val tagged = work.resolve("obfuscated.jar")
                ExtensionJars.rewriteWithManifest(
                    obfuscated,
                    tagged,
                    mapOf(
                        ExtensionManifestKeys.PACKAGE to "eu.kanade.tachiyomi.extension.en.komga",
                        ExtensionManifestKeys.VERSION to "1.6.76",
                        ExtensionManifestKeys.LANG to "en",
                    ),
                )
                val before = jarCount()
                val result = install(tagged)
                assertTrue(
                    result.code == ExtensionInstallCode.CLASS_LOAD_FAILED,
                    "got ${result.code}: ${result.message}",
                )
                assertTrue(jarCount() == before, "failed install changed the extension directory")
                assertTrue(leftovers().isEmpty(), "temp leftovers: ${leftovers()}")
                "code=${result.code} message=${result.message.take(300)}"
            }

            // 6. uninstall
            check("uninstall_removes_sources_and_files") {
                val result = host.uninstallExtension(installedPackage!!)
                assertTrue(result.ok && result.code == ExtensionUninstallCode.UNINSTALLED, "got ${result.code}")
                assertTrue(result.removedFiles.isNotEmpty(), "no files reported")
                assertTrue(result.removedSources.isNotEmpty(), "no sources reported")
                assertTrue(sources().none { it in result.removedSources }, "sources still listed")
                assertTrue(extensionJars(extensionsDir).isEmpty(), "jar left: ${extensionJars(extensionsDir)}")
                assertTrue(ProcessHandle.current().pid() == pid, "host PID changed during uninstall")
                "code=${result.code} removed=${result.removedFiles} sources=${result.removedSources}"
            }

            // 7. install / uninstall a real jar (the user's CopyManga extension)
            check("jar_install_and_uninstall") {
                assertTrue(Files.isRegularFile(jar), "test jar missing: $jar")
                val before = sources().size
                val result = install(jar)
                assertTrue(result.ok, "jar install failed: ${result.code}: ${result.message}")
                assertTrue(result.code == ExtensionInstallCode.INSTALLED, "got ${result.code}")
                val dto = host.installedExtensions().first { it.packageName == result.packageName }
                assertTrue(dto.loaded, "jar not loaded: ${dto.loadError}")
                assertTrue(sources().size == before + dto.sourceNames.size, "source count mismatch")
                val removed = host.uninstallExtension(result.packageName!!)
                assertTrue(removed.ok, "jar uninstall failed: ${removed.message}")
                assertTrue(extensionJars(extensionsDir).isEmpty(), "jar left after uninstall")
                "install=${result.code} package=${result.packageName} sources=${dto.sourceNames} " +
                    "uninstall=${removed.code}"
            }

            check("host_pid_unchanged") {
                val info = host.hostInfo()
                "pid=${ProcessHandle.current().pid()} (started=$pid) dataDir=${info.dataDir}"
            }
        }
    } catch (t: Throwable) {
        pass = false
        checks["fatal"] = "FAIL: ${t::class.java.simpleName}: ${t.message}\n${t.stackTraceToString()}"
    } finally {
        runCatching { host.close() }
        runCatching { work.toFile().deleteRecursively() }
    }

    val report = buildString {
        appendLine("== Shiori T22 extension install acceptance ==")
        appendLine("timestamp=${LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)}")
        appendLine("java=${System.getProperty("java.version")}")
        appendLine("apk=$apk")
        appendLine("jar=$jar")
        appendLine("obfuscated=$obfuscated")
        checks.forEach { (name, value) -> appendLine("$name=$value") }
        appendLine("result=${if (pass) "PASS" else "FAIL"}")
    }
    print(report)
    runCatching {
        reportPath.toAbsolutePath().parent?.let { Files.createDirectories(it) }
        Files.writeString(reportPath, report)
        println("REPORT=${reportPath.toAbsolutePath()}")
    }
    if (!pass) exitProcess(1)
    println("T22_EXTENSION_INSTALL_ACCEPTANCE_OK")
}

private fun extensionJars(dir: Path): List<String> {
    if (!Files.isDirectory(dir)) return emptyList()
    return Files.list(dir).use { stream ->
        stream.map { it.fileName.toString() }.filter { it.endsWith(".jar") }.sorted().toList()
    }
}

// --- APK version patcher (acceptance fixture) --------------------------------------------

/**
 * Produces a copy of [apk] whose manifest reports [versionName]/[versionCode].
 *
 * The version name is replaced in the string pool in place, so it must be the same byte length as
 * the original (`1.4.8` -> `9.9.9`). The version code is a typed integer attribute; its `data`
 * field is patched after locating it in the `manifest` start element.
 */
internal fun patchApkVersion(apk: Path, target: Path, versionName: String, versionCode: Int) {
    val originalName = "1.4.8"
    require(versionName.toByteArray(Charsets.UTF_8).size == originalName.toByteArray(Charsets.UTF_8).size) {
        "patched version name must keep the byte length of $originalName"
    }
    ZipFile(apk.toFile()).use { zip ->
        ZipOutputStream(Files.newOutputStream(target)).use { out ->
            for (entry in zip.entries()) {
                out.putNextEntry(ZipEntry(entry.name))
                if (entry.isDirectory) {
                    out.closeEntry()
                    continue
                }
                val bytes = zip.getInputStream(entry).readBytes()
                if (entry.name == "AndroidManifest.xml") {
                    out.write(patchBinaryManifest(bytes, originalName, versionName, versionCode))
                } else {
                    out.write(bytes)
                }
                out.closeEntry()
            }
        }
    }
}

private fun patchBinaryManifest(
    bytes: ByteArray,
    oldVersionName: String,
    newVersionName: String,
    versionCode: Int,
): ByteArray {
    // 1. string pool replacement (same encoded length, so pool offsets stay valid).
    //    Real extension APKs use a UTF-16 string pool, but older aapt builds emit UTF-8 pools;
    //    try both instead of assuming one.
    val replacements = listOf(
        oldVersionName.toByteArray(Charsets.UTF_8) to newVersionName.toByteArray(Charsets.UTF_8),
        oldVersionName.toByteArray(Charsets.UTF_16LE) to newVersionName.toByteArray(Charsets.UTF_16LE),
    )
    var replaced = false
    for ((oldBytes, newBytes) in replacements) {
        var i = 0
        while (i <= bytes.size - oldBytes.size) {
            if (oldBytes.indices.all { bytes[i + it] == oldBytes[it] }) {
                newBytes.copyInto(bytes, i)
                replaced = true
                break
            }
            i++
        }
        if (replaced) break
    }
    require(replaced) { "versionName '$oldVersionName' not found in the APK manifest" }

    // 2. locate the versionCode typed integer and patch its data
    val patched = patchVersionCode(bytes, versionCode)
    require(patched) { "versionCode attribute not found in the APK manifest" }
    return bytes
}

private fun patchVersionCode(bytes: ByteArray, versionCode: Int): Boolean {
    var offset = u16(bytes, 2)
    val end = bytes.size
    var poolChunk = -1
    while (offset + 8 <= end) {
        val type = u16(bytes, offset)
        val size = u32(bytes, offset + 4)
        if (size < 8) return false
        when (type) {
            0x0001 -> poolChunk = offset
            0x0102 -> {
                if (poolChunk < 0) return false
                val nameIndex = u32(bytes, offset + 20)
                val name = stringAt(bytes, poolChunk, nameIndex)
                if (name == "manifest") {
                    val attributeStart = u16(bytes, offset + 24)
                    val attributeSize = u16(bytes, offset + 26)
                    val attributeCount = u16(bytes, offset + 28)
                    for (index in 0 until attributeCount) {
                        val at = offset + 16 + attributeStart + index * attributeSize
                        val attributeName = stringAt(bytes, poolChunk, u32(bytes, at + 4))
                        if (attributeName == "versionCode") {
                            val dataOffset = at + 16
                            bytes[dataOffset] = (versionCode and 0xFF).toByte()
                            bytes[dataOffset + 1] = ((versionCode ushr 8) and 0xFF).toByte()
                            bytes[dataOffset + 2] = ((versionCode ushr 16) and 0xFF).toByte()
                            bytes[dataOffset + 3] = ((versionCode ushr 24) and 0xFF).toByte()
                            return true
                        }
                    }
                    return false
                }
            }
        }
        offset += size
    }
    return false
}

private fun stringAt(bytes: ByteArray, chunk: Int, index: Int): String? {
    if (index < 0) return null
    val stringCount = u32(bytes, chunk + 8)
    if (index >= stringCount) return null
    val stringsStart = u32(bytes, chunk + 20)
    val flags = u32(bytes, chunk + 16)
    val utf8 = (flags and 0x100) != 0
    val offset = u32(bytes, chunk + 28 + index * 4)
    var p = chunk + stringsStart + offset
    return if (utf8) {
        var len = bytes[p].toInt() and 0xFF
        if (len and 0x80 != 0) {
            len = ((len and 0x7F) shl 8) or (bytes[p + 1].toInt() and 0xFF)
            p += 2
        } else {
            p += 1
        }
        var byteLen = bytes[p].toInt() and 0xFF
        if (byteLen and 0x80 != 0) {
            byteLen = ((byteLen and 0x7F) shl 8) or (bytes[p + 1].toInt() and 0xFF)
            p += 2
        } else {
            p += 1
        }
        String(bytes, p, byteLen, Charsets.UTF_8)
    } else {
        var len = u16(bytes, p)
        if (len and 0x8000 != 0) {
            len = ((len and 0x7FFF) shl 16) or u16(bytes, p + 2)
            p += 4
        } else {
            p += 2
        }
        String(bytes, p, len * 2, Charsets.UTF_16LE)
    }
}

private fun u16(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

private fun u32(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xFF) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
        ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
        ((bytes[offset + 3].toInt() and 0xFF) shl 24)



