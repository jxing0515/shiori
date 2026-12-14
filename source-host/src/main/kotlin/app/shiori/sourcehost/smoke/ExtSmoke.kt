package app.shiori.sourcehost.smoke

import app.shiori.sourcehost.ShioriSourceHost
import app.shiori.sourcehost.SourceHostSmoke
import app.shiori.sourcehost.suwayomi.SuwayomiProcess
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.system.exitProcess

/**
 * Extension-host acceptance for the *KEEP-AFTER-T2 comparison path* (Suwayomi child process +
 * GraphQL). T6 moved this entry point out of `:desktop` because the application no longer uses the
 * HTTP host at all — `:source-host-native` replaced it. It is kept runnable as the documented
 * fallback/comparison path (ADR-0007 "superseded", docs/guides/INTEGRATION.md):
 *
 *   ./gradlew :source-host:extSmoke [-PshioriSuwayomiJar=<path>] [-PshioriSearch=<query>]
 *
 * Starts or attaches the Suwayomi host on 127.0.0.1:4567, lists installed extension
 * sources, searches, fetches chapters/pages and downloads one image. Writes
 * docs/evidence/ext-host-smoke-report.txt and exits non-zero when any step fails.
 *
 * This is a *host-client* entry point: it uses the DTO API and the Komikku
 * `CatalogueSource` adapter, never Suwayomi's GraphQL directly. UI code remains free of
 * the host entirely.
 */
fun main() {
    val reportPath = System.getProperty("shiori.extSmokeReport")
        ?.takeIf { it.isNotBlank() }
        ?.let { Paths.get(it) }
        ?: shioriDataDir().resolve("ext-host-smoke-report.txt")
    val outputDir = reportPath.parent ?: Paths.get(".").toAbsolutePath()

    val jar = System.getProperty("shiori.suwayomi.jar")
        ?.takeIf { it.isNotBlank() }
        ?.let { Paths.get(it) }
        ?: runCatching { SuwayomiProcess.locateJar() }.getOrElse {
            System.err.println("SHIORI_EXT_SMOKE_FAIL: ${it.message}")
            exitProcess(2)
        }

    val dataDir = System.getProperty("shiori.suwayomi.dataDir")
        ?.takeIf { it.isNotBlank() }
        ?.let { Paths.get(it) }
        ?: SuwayomiProcess.defaultDataDir()

    val query = System.getProperty("shiori.extSmoke.query") ?: "海贼王"
    println("SHIORI_EXT_SMOKE_START jar=$jar dataDir=$dataDir report=$reportPath")

    val host = ShioriSourceHost.create(jarPath = jar, dataDir = dataDir)
    try {
        val result = SourceHostSmoke.run(host = host, outputDir = outputDir, searchQuery = query)
        println(result.report)
        Files.createDirectories(outputDir)
        Files.writeString(reportPath, result.report)
        println("SHIORI_EXT_SMOKE_REPORT=$reportPath")
        if (result.passed) {
            println("SHIORI_EXT_SMOKE_OK")
        } else {
            println("SHIORI_EXT_SMOKE_FAIL")
            exitProcess(1)
        }
    } catch (e: Throwable) {
        val message = "SHIORI_EXT_SMOKE_FAIL: ${e::class.java.simpleName}: ${e.message}"
        println(message)
        runCatching {
            Files.createDirectories(outputDir)
            Files.writeString(reportPath, message)
        }
        e.printStackTrace()
        exitProcess(1)
    } finally {
        // Reused external hosts are left running; only managed children are stopped.
        host.close()
    }
}

/** `%APPDATA%/Shiori` (or the platform equivalent), resolved locally on purpose: the
 *  acceptance entry point must not depend on UI-layer build-info code that T4 is evolving. */
private fun shioriDataDir(): Path {
    val os = System.getProperty("os.name").orEmpty().lowercase()
    val home = Paths.get(System.getProperty("user.home"))
    val base = when {
        os.contains("win") ->
            System.getenv("APPDATA")?.takeIf { it.isNotBlank() }?.let { Paths.get(it) }
                ?: home.resolve("AppData").resolve("Roaming")
        os.contains("mac") || os.contains("darwin") ->
            home.resolve("Library").resolve("Application Support")
        else ->
            System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }?.let { Paths.get(it) }
                ?: home.resolve(".local").resolve("share")
    }
    val dir = base.resolve("Shiori")
    Files.createDirectories(dir)
    return dir
}

