package app.shiori.sourcehost.native

import app.shiori.sourcehost.ipc.RemoteSourceHost
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.LocalDateTime
import kotlin.system.exitProcess

/**
 * T6R acceptance: the extension host's on-disk state can be redirected into a caller directory.
 *
 * Starts the **out-of-process** host with a custom data dir, loads the sources, then compares a
 * recursive snapshot of the platform Suwayomi directory (`%LOCALAPPDATA%\Tachidesk`) taken before
 * and after. Any new/changed file there is a failure. Evidence is written to
 * `docs/evidence/t6r/host-data-dir-report.txt`.
 *
 *   ./gradlew :source-host-native:hostDist
 *   ./gradlew :source-host-native:hostDataDirCheck
 */
fun main() {
    val reportPath = Paths.get(
        System.getProperty("shiori.hostDataDirCheck.report")
            ?: "docs/evidence/t6r/host-data-dir-report.txt",
    ).toAbsolutePath()
    val hostDist = Paths.get(
        System.getProperty("shiori.hostDist")
            ?: error("-Dshiori.hostDist is required (run :source-host-native:hostDist first)"),
    ).toAbsolutePath()
    val dataDir = Paths.get("build/t6r-host-data").toAbsolutePath()
    Files.createDirectories(dataDir)

    val platform = platformSuwayomiDir()
    val log = mutableListOf<String>()
    fun line(text: String) {
        println(text)
        log += text
    }

    var passed = false
    var failure: String? = null
    val host = RemoteSourceHost(dataDir = dataDir, extensionsDir = null, hostDist = hostDist)

    try {
        line("SHIORI_HOST_DATA_DIR_CHECK_START ${LocalDateTime.now()}")
        line("hostDist=$hostDist")
        line("dataDir=$dataDir")
        line("platformDir=$platform exists=${Files.isDirectory(platform)}")
        val before = snapshot(platform)
        line("platformFilesBefore=${before.size}")

        val info = kotlinx.coroutines.runBlocking { host.hostInfo() }
        line("hostInfo api=${info.apiVersion} host=${info.hostVersion} dataDir=${info.dataDir}")
        val sources = kotlinx.coroutines.runBlocking { host.listSources() }
        line("sources=${sources.size}")
        val failures = host.loadFailures()
        line("loadFailures=${failures.size}")
        failures.forEach { line("  loadFailure=$it") }

        val after = snapshot(platform)
        val changed = diff(before, after)
        line("platformFilesAfter=${after.size}")
        line("platformDiffCount=${changed.size}")
        changed.take(20).forEach { line("  platformDiff=$it") }

        val hostData = dataDir.resolve("host")
        val hostFiles = if (Files.isDirectory(hostData)) {
            Files.walk(hostData).use { stream ->
                stream.filter { Files.isRegularFile(it) }.map { hostData.relativize(it).toString() }.sorted().toList()
            }
        } else {
            emptyList()
        }
        line("hostDataFiles=${hostFiles.size}")
        hostFiles.take(20).forEach { line("  hostDataFile=$it") }

        // The emulated Android filesystem must have been created inside the redirected root.
        // (Listing sources does not necessarily write preferences, so assert on the directories
        // AndroidCompat always creates when it boots.)
        val androidCompatDir = hostData.resolve("android-compat")
        val androidCompatCreated = Files.isDirectory(androidCompatDir.resolve("appdata").resolve("files")) &&
            Files.isDirectory(androidCompatDir.resolve("appdata").resolve("cache"))
        line("androidCompatUnderDataDir=$androidCompatCreated")
        line("hostLogPresent=${Files.isRegularFile(hostData.resolve("host.log"))}")

        check(changed.isEmpty()) {
            "platform Tachidesk directory changed: ${changed.take(10)}"
        }
        check(androidCompatCreated) {
            "AndroidCompat filesystem was not created under $androidCompatDir — the redirect did not take effect"
        }
        passed = true
    } catch (t: Throwable) {
        failure = "${t::class.java.simpleName}: ${t.message}"
        line("SHIORI_HOST_DATA_DIR_CHECK_ERROR $failure")
        t.printStackTrace()
    } finally {
        runCatching { host.close() }
        line("SHIORI_HOST_DATA_DIR_CHECK_RESULT ${if (passed) "PASS" else "FAIL"}")
        line("SHIORI_HOST_DATA_DIR_CHECK_END ${LocalDateTime.now()}")
        Files.createDirectories(reportPath.parent)
        Files.writeString(reportPath, log.joinToString("\n") + "\n")
        println("SHIORI_HOST_DATA_DIR_CHECK_REPORT=$reportPath")
    }

    if (!passed) {
        System.err.println("SHIORI_HOST_DATA_DIR_CHECK_FAIL: $failure")
        exitProcess(1)
    }
    println("SHIORI_HOST_DATA_DIR_CHECK_OK")
}

private fun platformSuwayomiDir(): Path {
    val localAppData = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
        ?: Paths.get(System.getProperty("user.home"), "AppData", "Local").toString()
    return Paths.get(localAppData, "Tachidesk").toAbsolutePath()
}

private fun snapshot(root: Path): Map<String, String> {
    if (!Files.isDirectory(root)) return emptyMap()
    return Files.walk(root).use { stream ->
        stream.filter { Files.isRegularFile(it) }.toList().associate { file ->
            root.relativize(file).toString() to
                "${Files.size(file)}|${Files.getLastModifiedTime(file).toMillis()}"
        }
    }
}

private fun diff(before: Map<String, String>, after: Map<String, String>): List<String> {
    val changes = mutableListOf<String>()
    (before.keys + after.keys).forEach { key ->
        val old = before[key]
        val new = after[key]
        when {
            old == null -> changes += "added: $key"
            new == null -> changes += "removed: $key"
            old != new -> changes += "modified: $key ($old -> $new)"
        }
    }
    return changes.sorted()
}
