package app.shiori.sourcehost.native

import app.shiori.sourcehost.api.MangaDto
import app.shiori.sourcehost.api.SourceDto
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.system.exitProcess

/**
 * Acceptance entry point for the lightweight host. It IS the host process: it boots only
 * AndroidCompat, loads extension jars itself and calls CatalogueSource directly.
 *
 * No Suwayomi server is started: no port 4567, no HTTP service, no database, no updater.
 *
 * Usage (normally via `./gradlew :source-host-native:nativeSmoke`):
 *   -Dshiori.native.extDir=<extensions dir>
 *   -Dshiori.native.query=<keyword>
 *   -Dshiori.native.report=<report path>
 */
fun main() {
    val extDir = System.getProperty("shiori.native.extDir")
        ?.takeIf { it.isNotBlank() }?.let { Paths.get(it) }
        ?: ExtensionLoader.defaultExtensionsDir()
    val query = System.getProperty("shiori.native.query") ?: "海贼王"
    val reportPath = System.getProperty("shiori.native.report")
        ?.takeIf { it.isNotBlank() }?.let { Paths.get(it) }
        ?: Paths.get("native-host-smoke-report.txt")

    val checks = linkedMapOf<String, String>()
    var source: SourceDto? = null
    var manga: MangaDto? = null
    var chapters = 0
    var firstChapterUrl: String? = null
    var pages = 0
    var firstPageUrl: String? = null
    var firstPageImageUrl: String? = null
    var imageBytes = 0
    var imageKind = "unknown"

    val host = NativeSourceHost(extDir, AndroidCompatRuntime())
    try {
        runBlocking {
            checks["host_started"] = runCatching {
                val info = host.hostInfo()
                "host=${info.hostVersion} server=${info.serverVersion} dataDir=${info.dataDir}"
            }.getOrElse { "FAIL: ${it::class.java.simpleName}: ${it.message}" }

            checks["sources_listed"] = runCatching {
                val sources = host.listSources()
                source = sources.firstOrNull {
                    it.name.contains("copy", ignoreCase = true) ||
                        it.name.contains("拷贝", ignoreCase = true) ||
                        it.extensionPackage.orEmpty().contains("copymanga", ignoreCase = true)
                } ?: sources.firstOrNull()
                val failures = host.loadFailures()
                "count=${sources.size} picked=${source?.name} id=${source?.id} " +
                    "names=${sources.joinToString("|") { it.name }} duplicates=${host.loadDuplicates()} " +
                    "failures=$failures warnings=${host.loadWarnings()}"
            }.getOrElse { "FAIL: ${it::class.java.simpleName}: ${it.message}" }

            val picked = source
            if (picked != null) {
                checks["search"] = runCatching {
                    val page = host.search(picked.id, query, null, 1)
                    manga = page.mangas.firstOrNull()
                    requireNotNull(manga) { "no search results" }
                    "query=$query results=${page.mangas.size} first=${manga?.title} url=${manga?.url}"
                }.getOrElse { "FAIL: ${it::class.java.simpleName}: ${it.message}" }

                val currentManga = manga
                if (currentManga != null) {
                    checks["details_and_chapters"] = runCatching {
                        val details = host.mangaDetails(picked.id, currentManga.url)
                        val list = host.chapterList(picked.id, currentManga.url)
                        chapters = list.size
                        firstChapterUrl = list.firstOrNull()?.url
                        require(chapters > 0) { "empty chapter list" }
                        "title=${details.title} status=${details.status} chapters=$chapters " +
                            "firstChapter=${list.firstOrNull()?.name} url=$firstChapterUrl"
                    }.getOrElse { "FAIL: ${it::class.java.simpleName}: ${it.message}" }
                }
            }

            val chapterUrl = firstChapterUrl
            if (source != null && chapterUrl != null) {
                checks["page_list"] = runCatching {
                    val list = host.pageList(source!!.id, chapterUrl)
                    pages = list.size
                    firstPageUrl = list.firstOrNull()?.url
                    firstPageImageUrl = list.firstOrNull()?.imageUrl
                    require(pages > 0) { "empty page list" }
                    "pages=$pages firstUrl=$firstPageUrl firstImageUrl=$firstPageImageUrl"
                }.getOrElse { "FAIL: ${it::class.java.simpleName}: ${it.message}" }
            }

            val pageUrl = firstPageUrl
            if (source != null && pageUrl != null) {
                checks["image_download"] = runCatching {
                    val payload = host.fetchImage(source!!.id, firstPageImageUrl ?: pageUrl)
                    imageBytes = payload.size
                    val header = payload.bytes.take(12).toByteArray()
                    imageKind = when {
                        header.size >= 12 && String(header, 0, 4) == "RIFF" &&
                            String(header, 8, 4) == "WEBP" -> "webp"
                        header.size >= 3 && header[0] == 0xFF.toByte() && header[1] == 0xD8.toByte() -> "jpeg"
                        header.size >= 8 && header[0] == 0x89.toByte() && header[1] == 0x50.toByte() -> "png"
                        else -> "unknown"
                    }
                    require(imageBytes > 1024) { "image too small: $imageBytes" }
                    val out = reportPath.parent?.resolve("native-host-page0.$imageKind")
                        ?: Paths.get("native-host-page0.$imageKind")
                    out.parent?.let { Files.createDirectories(it) }
                    Files.write(out, payload.bytes)
                    "bytes=$imageBytes contentType=${payload.contentType} kind=$imageKind saved=$out"
                }.getOrElse { "FAIL: ${it::class.java.simpleName}: ${it.message}" }
            }
        }
    } catch (e: Throwable) {
        checks["fatal"] = "FAIL: ${e::class.java.simpleName}: ${e.message}\n${e.stackTraceToString()}"
    } finally {
        host.close()
    }

    val passed = checks.isNotEmpty() &&
        checks.values.none { it.startsWith("FAIL") } &&
        checks.containsKey("image_download")
    val report = buildString {
        appendLine("== Shiori native extension host acceptance (no Suwayomi server) ==")
        appendLine("timestamp=${LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)}")
        appendLine("extensionsDir=$extDir")
        appendLine("javaVersion=${System.getProperty("java.version")}")
        checks.forEach { (key, value) -> appendLine("$key=$value") }
        appendLine("result=${if (passed) "PASS" else "FAIL"}")
    }
    print(report)
    runCatching {
        Files.createDirectories(reportPath.parent)
        Files.writeString(reportPath, report)
        println("REPORT=$reportPath")
    }
    if (!passed) exitProcess(1)
    println("NATIVE_HOST_SMOKE_OK")
}

