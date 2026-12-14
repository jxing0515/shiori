package app.shiori.sourcehost.native

import app.shiori.sourcehost.api.ExtensionPreferenceDto
import app.shiori.sourcehost.api.ExtensionPreferenceScreenDto
import app.shiori.sourcehost.api.ExtensionPreferenceType
import app.shiori.sourcehost.api.HostPaths
import app.shiori.sourcehost.native.extension.ExtensionPreferences
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.system.exitProcess

/**
 * T23 acceptance: extension settings against real extensions, in two JVM runs.
 *
 * Phase `write` (fresh data dir):
 *  1. boot the host and load the installed extensions;
 *  2. print the complete preference tree of one extension that actually has settings;
 *  3. pick a ListPreference that influences an observable behaviour (`getMangaUrl`/`getChapterUrl`)
 *     and prove the extension's next request uses the new value — no host/UI restart;
 *  4. record the written key/value for the verify phase.
 *
 * Phase `verify` (new JVM, same data dir): reload everything and assert the value survived a host
 * restart, i.e. the write went to the extension's real `source_<id>` SharedPreferences file.
 *
 * Usage (Gradle runs both phases):
 *   -Dshiori.t23.phase=write|verify
 *   -Dshiori.t23.dataDir=<dir>        (same across phases)
 *   -Dshiori.t23.extDir=<extensions dir>
 *   -Dshiori.t23.report=<path>
 */
fun main() {
    val phase = System.getProperty("shiori.t23.phase", "write")
    val dataDir = Paths.get(
        System.getProperty("shiori.t23.dataDir") ?: "build/t23-prefs-data",
    ).toAbsolutePath()
    val extDir = System.getProperty("shiori.t23.extDir")?.takeIf { it.isNotBlank() }?.let { Paths.get(it) }
        ?: HostPaths.defaultExtensionsDir()
    val reportPath = Paths.get(
        System.getProperty("shiori.t23.report")
            ?: "docs/evidence/t23/extension-prefs-report.txt",
    ).toAbsolutePath()

    val lines = mutableListOf<String>()
    fun line(text: String) {
        println(text)
        lines += text
    }
    var passed = false
    var failure: String? = null

    line("== Shiori T23 extension preferences acceptance (phase=$phase) ==")
    line("timestamp=${LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)}")
    line("dataDir=$dataDir")
    line("extensionsDir=$extDir")

    var runtime: AndroidCompatRuntime? = null
    var loader: ExtensionLoader? = null
    try {
        if (phase == "write") {
            dataDir.toFile().deleteRecursively()
            Files.createDirectories(dataDir)
        }
        require(Files.isDirectory(extDir)) { "extensions dir missing: $extDir" }
        val rt = AndroidCompatRuntime(dataDir)
        runtime = rt
        rt.start()
        val extensionLoader = ExtensionLoader(extDir)
        loader = extensionLoader
        val loaded = extensionLoader.loadAll()
        line("sources=${loaded.sources.size} failures=${loaded.failures.size}")

        // Pick an extension that really has settings (prefer the CopyManga source: ListPreferences
        // that change generated URLs).
        val candidates = loaded.sources
            .filter { it.dto.isConfigurable }
            .ifEmpty { loaded.sources }
        require(candidates.isNotEmpty()) { "no loaded sources" }

        val store = ExtensionPreferences(rt.context)
        var chosen: ExtensionPreferenceScreenDto? = null
        var chosenSourceIndex = -1
        for ((index, candidate) in candidates.withIndex()) {
            val screen = runCatching { store.read(candidate.source) }.getOrNull() ?: continue
            if (screen.supported && screen.preferences.isNotEmpty()) {
                chosen = screen
                chosenSourceIndex = index
                break
            }
        }
        // Prefer CopyManga when present: its webview domain changes URLs deterministically.
        val copyMangaIndex = candidates.indexOfFirst { it.dto.name.contains("拷贝") || it.dto.name.contains("copy", true) }
        if (copyMangaIndex >= 0) {
            val screen = runCatching { store.read(candidates[copyMangaIndex].source) }.getOrNull()
            if (screen != null && screen.supported) {
                chosen = screen
                chosenSourceIndex = copyMangaIndex
            }
        }
        requireNotNull(chosen) { "no installed extension exposes settings" }
        val candidate = candidates[chosenSourceIndex]
        line("chosenSource=${candidate.dto.name} id=${candidate.dto.id} package=${candidate.dto.extensionPackage}")
        line("supported=${chosen.supported} diagnostics=${chosen.diagnostics}")
        line("--- preference tree (${candidate.dto.name}) ---")
        printTree(lines, chosen.preferences, 0)

        val listPreferences = collectListPreferences(chosen.preferences)
        line("listPreferences=${listPreferences.map { it.key }}")
        require(listPreferences.isNotEmpty()) { "no ListPreference to change in ${candidate.dto.name}" }

        if (phase == "write") {
            val source = candidate.source
            var changedKey: String? = null
            var oldValue: String? = null
            var newValue: String? = null
            var behaviorBefore: String? = null
            var behaviorAfter: String? = null
            val attempts = mutableListOf<String>()
            for (preference in listPreferences) {
                val key = preference.key ?: continue
                val values = preference.entries.map { it.value }
                val target = values.firstOrNull { it != preference.value } ?: continue
                val before = behaviorOf(source) ?: "(no URL behaviour available)"
                val write = store.write(source, key, target, null)
                attempts += "key=$key old=${preference.value} new=$target code=${write.code}"
                if (!write.ok) continue
                val after = behaviorOf(source) ?: "(no URL behaviour available)"
                if (after != before) {
                    changedKey = key
                    oldValue = preference.value
                    newValue = target
                    behaviorBefore = before
                    behaviorAfter = after
                    break
                }
                // Not an observable knob: restore the previous value and try the next one.
                preference.value?.let { store.write(source, key, it, null) }
            }
            line("writeAttempts=$attempts")
            requireNotNull(changedKey) {
                "none of the ListPreferences changed the extension's observable behaviour: $attempts"
            }
            line("changed key=$changedKey old=$oldValue new=$newValue")
            line("behaviorBefore=$behaviorBefore")
            line("behaviorAfter=$behaviorAfter")
            require(behaviorBefore != behaviorAfter) { "behaviour did not change" }

            val afterWrite = store.read(source)
            val updated = collectListPreferences(afterWrite.preferences).firstOrNull { it.key == changedKey }
            require(updated?.value == newValue) { "read-back value mismatch: ${updated?.value} != $newValue" }
            line("readBackAfterWrite=$changedKey -> ${updated?.value}")

            writeMarker(dataDir, changedKey, newValue!!)
            line("marker=${markerFile(dataDir)}")
            verifyPreferenceFile(dataDir) { line(it) }
            passed = true
        } else {
            val marker = readMarker(dataDir)
            requireNotNull(marker) { "no write marker in $dataDir; run the write phase first" }
            val key = marker.first
            val expected = marker.second
            val current = collectListPreferences(chosen.preferences).firstOrNull { it.key == key }
            line("afterRestart key=$key expected=$expected actual=${current?.value}")
            require(current != null) { "preference $key disappeared after restart" }
            require(current.value == expected) {
                "preference $key did not survive the host restart: ${current.value} != $expected"
            }
            verifyPreferenceFile(dataDir) { line(it) }
            line("restartPersistence=PASS")
            passed = true
        }
    } catch (t: Throwable) {
        failure = "${t::class.java.simpleName}: ${t.message}"
        line("FAIL: $failure")
        t.printStackTrace()
    } finally {
        runCatching { loader?.close() }
    }

    line("result=${if (passed) "PASS" else "FAIL"}")
    runCatching {
        reportPath.parent?.let { Files.createDirectories(it) }
        Files.writeString(reportPath, lines.joinToString("\n", postfix = "\n"))
        println("REPORT=$reportPath")
    }
    if (!passed) exitProcess(1)
    println("T23_EXTENSION_PREFERENCES_ACCEPTANCE_OK")
}

private fun printTree(lines: MutableList<String>, preferences: List<ExtensionPreferenceDto>, depth: Int) {
    val indent = "  ".repeat(depth)
    for (preference in preferences) {
        val entries = if (preference.entries.isEmpty()) {
            ""
        } else {
            " entries=[${preference.entries.joinToString(", ") { "${it.value}=${it.label}" }}]"
        }
        lines += "$indent- type=${preference.type} key=${preference.key} title=${preference.title} " +
            "value=${preference.value} values=${preference.values} default=${preference.defaultValue} " +
            "visible=${preference.visible} enabled=${preference.enabled}$entries"
        if (preference.children.isNotEmpty()) {
            printTree(lines, preference.children, depth + 1)
        }
    }
}

private fun collectListPreferences(preferences: List<ExtensionPreferenceDto>): List<ExtensionPreferenceDto> =
    preferences.flatMap { preference ->
        buildList {
            if (preference.type == ExtensionPreferenceType.LIST && preference.key != null) add(preference)
            addAll(collectListPreferences(preference.children))
        }
    }

/**
 * A stable, local URL the extension generates from its preferences (no network).
 *
 * `HttpSource.getMangaUrl` is implemented by many extensions from their webview/domain settings,
 * so changing such a setting must change this string on the very next call.
 */
private fun behaviorOf(source: Any): String? {
    val http = source as? HttpSource ?: return null
    val manga = SManga.create().apply { url = "/comic/abcdef" }
    val mangaUrl = runCatching { http.getMangaUrl(manga) }.getOrNull()
    val chapter = SChapter.create().apply { url = "/comic/abcdef/chapter/1" }
    val chapterUrl = runCatching { http.getChapterUrl(chapter) }.getOrNull()
    return "mangaUrl=$mangaUrl chapterUrl=$chapterUrl"
}

private fun markerFile(dataDir: Path): Path = dataDir.resolve("t23-marker.txt")

private fun writeMarker(dataDir: Path, key: String, value: String) {
    Files.createDirectories(dataDir)
    Files.writeString(markerFile(dataDir), "$key\n$value\n")
}

private fun readMarker(dataDir: Path): Pair<String, String>? {
    val file = markerFile(dataDir)
    if (!Files.isRegularFile(file)) return null
    val lines = Files.readAllLines(file)
    if (lines.size < 2) return null
    return lines[0] to lines[1]
}

private fun verifyPreferenceFile(dataDir: Path, line: (String) -> Unit) {
    val files = Files.walk(dataDir).use { stream ->
        stream.filter { Files.isRegularFile(it) }
            .filter { it.fileName.toString().contains("source_") }
            .map { it.toAbsolutePath().toString() }
            .toList()
    }
    line("preferenceFiles=$files")
    require(files.isNotEmpty()) { "no source_* preference file under $dataDir" }
}

