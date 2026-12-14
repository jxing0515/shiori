package app.shiori.desktop.e2e

import app.shiori.sourcehost.api.ExtensionPreferenceType
import app.shiori.sourcehost.api.HostPaths
import app.shiori.sourcehost.api.SourceDto
import app.shiori.sourcehost.ipc.RemoteSourceHost
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Paths
import java.time.LocalDateTime
import kotlin.system.exitProcess

/**
 * T23 end-to-end acceptance over the real process boundary.
 *
 *   ./gradlew :desktop:extensionPreferencesE2E
 *
 * The UI process asks the out-of-process host for an installed extension's settings, changes one
 * ListPreference through IPC, sees the new value in the refreshed snapshot and in a fresh read, and
 * proves the host PID never changed (no restart). The extension directory is the user's real one;
 * the host data dir (and therefore the source_<id> preference files) is a throwaway directory, so
 * the run never touches the user's real settings.
 *
 * Writes `docs/evidence/t23/extension-prefs-e2e-report.txt`.
 */
fun main() {
    val reportPath = Paths.get(
        System.getProperty("shiori.t23e2e.report")
            ?: "docs/evidence/t23/extension-prefs-e2e-report.txt",
    ).toAbsolutePath()
    val baseDir = Paths.get(
        System.getProperty("shiori.t23e2e.dataDir") ?: "build/t23-e2e-data",
    ).toAbsolutePath()
    val extensionsDir = Paths.get(
        System.getProperty("shiori.t23.extDir") ?: HostPaths.defaultExtensionsDir().toString(),
    )

    val log = mutableListOf<String>()
    fun line(text: String) {
        println(text)
        log += text
    }
    val stamp = LocalDateTime.now().toString().replace(':', '-').substringBefore('.')
    val profile = baseDir.resolve("run-$stamp")
    Files.createDirectories(profile)

    line("== Shiori T23 extension preferences E2E (out-of-process host) ==")
    line("timestamp=${LocalDateTime.now()}")
    line("profile=$profile")
    line("extensionsDir=$extensionsDir")

    var passed = false
    var host: RemoteSourceHost? = null
    val checks = linkedMapOf<String, String>()
    try {
        require(Files.isDirectory(extensionsDir)) { "extensions dir missing: $extensionsDir" }
        host = RemoteSourceHost(dataDir = profile, extensionsDir = extensionsDir)
        runBlocking {
            val info = host.start()
            val pidBefore = host.pidForTest()
            checks["host_started"] = "pid=$pidBefore host=${info.hostVersion} sources=${host.listSources().size}"

            val sources = host.listSources()
            val chosen: SourceDto = requireNotNull(
                sources.firstOrNull {
                    it.isConfigurable && (it.name.contains("拷贝") || it.name.contains("copy", true))
                } ?: sources.firstOrNull { it.isConfigurable },
            ) { "no configurable source among ${sources.size}" }
            checks["chosenSource"] =
                "id=${chosen.id} name=${chosen.name} package=${chosen.extensionPackage}"

            val settings = host.extensionPreferences(chosen.id)
            require(settings.supported) { "extension reported no settings: ${settings.readOnlyReason}" }
            checks["preferencesLoaded"] =
                "supported=${settings.supported} items=${settings.preferences.size} " +
                    "diagnostics=${settings.diagnostics.size}"

            val listItems = flatten(settings.preferences)
                .filter { it.type == ExtensionPreferenceType.LIST && it.key != null && it.entries.size >= 2 }
            require(listItems.isNotEmpty()) { "no ListPreference with choices in ${chosen.name}" }
            val target = listItems.first()
            val key = target.key!!
            val oldValue = target.value
            val newValue = target.entries.map { it.value }.first { it != oldValue }
            checks["tree"] =
                "listKeys=${listItems.map { it.key }} booleans=" +
                    flatten(settings.preferences).count { it.type == ExtensionPreferenceType.BOOLEAN } +
                    " texts=" + flatten(settings.preferences).count { it.type == ExtensionPreferenceType.TEXT }

            val update = host.setExtensionPreference(chosen.id, key, newValue, null)
            require(update.ok) { "write failed: ${update.code}: ${update.message}" }
            val updated = update.screen
            requireNotNull(updated) { "write returned no refreshed screen" }
            val updatedItem = flatten(updated.preferences).firstOrNull { it.key == key }
            require(updatedItem?.value == newValue) { "refreshed screen still shows ${updatedItem?.value}" }
            checks["write"] =
                "key=$key old=$oldValue new=$newValue code=${update.code} refreshed=${updatedItem.value}"

            val reread = host.extensionPreferences(chosen.id)
            val rereadItem = flatten(reread.preferences).firstOrNull { it.key == key }
            require(rereadItem?.value == newValue) { "fresh read shows ${rereadItem?.value}" }
            checks["freshRead"] = "key=$key value=${rereadItem.value}"

            val pidAfter = host.pidForTest()
            require(pidAfter == pidBefore) { "host PID changed: $pidBefore -> $pidAfter" }
            checks["hostPidUnchanged"] = "pid=$pidBefore"

            // Restore the original value so a leftover temp profile is harmless and the test is
            // idempotent (the temp profile is deleted anyway).
            if (oldValue != null) {
                val restore = host.setExtensionPreference(chosen.id, key, oldValue, null)
                require(restore.ok) { "restore failed: ${restore.code}: ${restore.message}" }
                checks["restored"] = "key=$key value=$oldValue"
            }
        }
        passed = true
    } catch (t: Throwable) {
        checks["FAIL"] = "${t::class.java.simpleName}: ${t.message}"
        line("FAIL: ${t::class.java.simpleName}: ${t.message}")
        t.printStackTrace()
    } finally {
        runCatching { host?.close() }
    }
    checks.forEach { (name, value) -> line("$name=$value") }
    line("result=${if (passed) "PASS" else "FAIL"}")
    runCatching { profile.toFile().deleteRecursively() }
    runCatching {
        reportPath.parent?.let { Files.createDirectories(it) }
        Files.writeString(reportPath, log.joinToString("\n", postfix = "\n"))
        println("REPORT=$reportPath")
    }
    if (!passed) exitProcess(1)
    println("T23_EXTENSION_PREFERENCES_E2E_OK")
}

private fun flatten(
    preferences: List<app.shiori.sourcehost.api.ExtensionPreferenceDto>,
): List<app.shiori.sourcehost.api.ExtensionPreferenceDto> =
    preferences.flatMap { preference -> listOf(preference) + flatten(preference.children) }

