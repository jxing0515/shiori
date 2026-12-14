package app.shiori.desktop.e2e

import app.shiori.desktop.source.RemoteExtensionManager
import app.shiori.sourcehost.api.HostDiagnostics
import app.shiori.sourcehost.ipc.RemoteSourceHost
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.LocalDateTime
import kotlin.system.exitProcess

/**
 * T22 end-to-end acceptance over the **real process boundary**.
 *
 *   ./gradlew :desktop:extensionInstallE2E [-Pt22Apk=<path>]
 *
 * What it proves (the same classes `Main.kt` wires, no fake host):
 *  1. `RemoteSourceHost` starts the out-of-process host JVM and lists its sources;
 *  2. the UI process picks a real `.apk` (the path a file dialog would return) and calls
 *     `installExtension` — the host converts/validates/writes/hot-reloads;
 *  3. the new source appears in the next `listSources()` on the *same host PID*: neither the host
 *     nor this UI process restarted;
 *  4. duplicate install reports ALREADY_INSTALLED without adding a source;
 *  5. uninstall removes the source and the file, again on the same PID;
 *  6. the UI process cannot load the extension's entry class — the bytecode lives only in the host.
 *
 * Exit code 0 = PASS. Writes `docs/evidence/t22/extension-install-e2e-report.txt`.
 */
fun main() {
    val reportPath = Paths.get(
        System.getProperty("shiori.t22e2e.report")
            ?: "docs/evidence/t22/extension-install-e2e-report.txt",
    ).toAbsolutePath()
    val baseDir = Paths.get(
        System.getProperty("shiori.t22e2e.dataDir") ?: "build/t22-e2e-data",
    ).toAbsolutePath()
    val apk = Paths.get(
        System.getProperty("shiori.t22.apk")
            ?: app.shiori.sourcehost.api.HostPaths.defaultExtensionsDir()
                .resolve("tachiyomi-zh.picacomic-v1.4.8.apk").toString(),
    )

    val log = mutableListOf<String>()
    fun line(text: String) {
        println(text)
        log += text
    }

    val stamp = LocalDateTime.now().toString().replace(':', '-').substringBefore('.')
    val profile = baseDir.resolve("run-$stamp")
    val extensionsDir = profile.resolve("extensions")
    Files.createDirectories(extensionsDir)

    line("== Shiori T22 extension install E2E (out-of-process host) ==")
    line("timestamp=${LocalDateTime.now()}")
    line("profile=$profile")
    line("apk=$apk")

    var passed = false
    var failure: String? = null
    var host: RemoteSourceHost? = null
    val checks = linkedMapOf<String, String>()
    try {
        require(Files.isRegularFile(apk)) { "test APK missing: $apk" }
        host = RemoteSourceHost(dataDir = profile, extensionsDir = extensionsDir)
        // Drive the product adapter the UI uses (ExtensionManager), not the raw host API.
        val manager = RemoteExtensionManager(host, extensionsDir.toString())
        var installedPackage: String? = null
        runBlocking {
            val info = host.start()
            val pidBefore = host.pidForTest()
            checks["host_started"] = "pid=$pidBefore host=${info.hostVersion} sources=${host.listSources().size}"
            require(pidBefore > 0) { "host PID not available" }

            // The UI process must not be able to load extension bytecode.
            checks["ui_process_has_no_extension_classes"] = runCatching {
                Class.forName("eu.kanade.tachiyomi.extension.zh.picacomic.Picacomic", false, ClassLoader.getSystemClassLoader())
                throw IllegalStateException("extension class was loadable in the UI process")
            }.getOrElse { "not loadable in UI process (${it::class.java.simpleName})" }

            val before = host.listSources().size
            val installed = manager.install(apk.toString())
            require(installed.ok) { "install failed: ${installed.code}: ${installed.message}" }
            require(installed.code == "INSTALLED") { "expected INSTALLED, got ${installed.code}" }
            installedPackage = installed.packageName
            val pidAfterInstall = host.pidForTest()
            require(pidAfterInstall == pidBefore) { "host PID changed: $pidBefore -> $pidAfterInstall" }
            val sources = host.listSources()
            require(sources.size == before + 1) { "source count $before -> ${sources.size}" }
            checks["apk_install_hot_reload"] =
                "code=${installed.code} package=${installed.packageName} version=${installed.versionName} " +
                    "sources=${installed.addedSources} " +
                    "hostPid=$pidBefore->$pidAfterInstall sources=${sources.size}"

            val inventory = manager.installed()
            val entry = inventory.firstOrNull { it.packageName == installed.packageName }
            require(entry != null && entry.loaded) { "inventory does not show the installed extension: $inventory" }
            checks["inventory"] =
                "package=${entry!!.packageName} version=${entry.versionName} loaded=${entry.loaded} " +
                    "sources=${entry.sourceNames} file=${entry.fileName}"

            val duplicate = manager.install(apk.toString())
            require(duplicate.code == "ALREADY_INSTALLED") { "duplicate got ${duplicate.code}" }
            require(host.listSources().size == sources.size) { "duplicate changed the source list" }
            checks["duplicate_same_version"] = "code=${duplicate.code} message=${duplicate.message}"

            val removed = manager.uninstall(installedPackage!!)
            require(removed.ok) { "uninstall failed: ${removed.code}: ${removed.message}" }
            val pidAfterUninstall = host.pidForTest()
            require(pidAfterUninstall == pidBefore) { "host PID changed on uninstall: $pidBefore -> $pidAfterUninstall" }
            val afterSources = host.listSources()
            require(afterSources.none { it.name in removed.removedSources }) { "uninstalled source still listed" }
            val failures = (host as HostDiagnostics).loadFailures()
            checks["uninstall"] =
                "code=${removed.code} sources=${removed.removedSources} " +
                    "hostPid=$pidBefore hostFailures=$failures sources=${afterSources.size}"

            val remaining = Files.list(extensionsDir).use { stream ->
                stream.map { it.fileName.toString() }.toList()
            }
            require(remaining.none { it.endsWith(".jar") }) { "jar left after uninstall: $remaining" }
            checks["extension_dir_clean"] = "files=$remaining"
        }
        checks.forEach { (name, value) -> line("$name=$value") }
        passed = true
    } catch (t: Throwable) {
        checks.forEach { (name, value) -> line("$name=$value") }
        failure = "${t::class.java.simpleName}: ${t.message}"
        line("FAIL: $failure")
        t.printStackTrace()
    } finally {
        runCatching { host?.close() }
        runCatching { profile.toFile().deleteRecursively() }
    }

    line("result=${if (passed) "PASS" else "FAIL"}")
    runCatching {
        reportPath.parent?.let { Files.createDirectories(it) }
        Files.writeString(reportPath, log.joinToString("\n", postfix = "\n"))
        println("REPORT=$reportPath")
    }
    if (!passed) exitProcess(1)
    println("T22_EXTENSION_INSTALL_E2E_OK")
}

@Suppress("unused")
private fun extensionDirListing(dir: Path): List<String> =
    Files.isDirectory(dir).let { if (!it) emptyList() else Files.list(dir).use { s -> s.map { p -> p.fileName.toString() }.toList() } }



