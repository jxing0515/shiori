package app.shiori.desktop.e2e

import app.shiori.desktop.data.SqlLibraryStore
import app.shiori.desktop.reader.ReaderDataBridge
import app.shiori.desktop.source.ExtensionCatalogue
import app.shiori.desktop.source.ExtensionChapterPageSource
import app.shiori.desktop.source.ExtensionDirectory
import app.shiori.desktop.source.SourceKeys
import app.shiori.sourcehost.api.SourceDto
import app.shiori.sourcehost.ipc.RemoteSourceHost
import app.shiori.ui.reader.ReaderProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.nio.file.Paths
import java.time.LocalDateTime
import kotlin.system.exitProcess

/**
 * T6 real-chain acceptance: the whole integration against real extension jars and the network.
 *
 *   ./gradlew :desktop:runE2E [-PshioriSearch=海贼王] [-PshioriSource=<source id>]
 *
 * Steps (each printed into the report, in order):
 *
 *   1. resolve the extension directory and load the lightweight host (T2R);
 *   2. list sources, pick a usable one, search;
 *   3. open details + chapter list;
 *   4. fetch the page list and download page 0 (byte count + magic number);
 *   5. persist the manga/chapters/reading progress + add to the library through the *real*
 *      repositories;
 *   6. close the data layer and open the same database again — the "restart" — then read back the
 *      shelf and the reading position.
 *
 * It uses the same classes `Main.kt` wires (`ExtensionCatalogue`, `ExtensionChapterPageSource`,
 * `SqlLibraryStore`, `ReaderDataBridge`, `SourceKeys`), so a green run is evidence about the
 * product path, not a separate harness. Exit code 0 = PASS.
 */
fun main() {
    val reportPath = Paths.get(
        System.getProperty("shiori.e2e.report")
            ?: "docs/evidence/t6/e2e-real-report.txt",
    ).toAbsolutePath()
    val baseDir = Paths.get(
        System.getProperty("shiori.e2e.dataDir")
            ?: "build/e2e-data",
    ).toAbsolutePath()
    val query = System.getProperty("shiori.e2e.query")?.takeIf { it.isNotBlank() } ?: "海贼王"
    val requestedSourceId = System.getProperty("shiori.e2e.sourceId")?.takeIf { it.isNotBlank() }

    val log = mutableListOf<String>()
    fun line(text: String) {
        println(text)
        log += text
    }

    var passed = false
    var failure: String? = null

    // Each run uses a fresh profile directory (a leftover library would make "still there after
    // restart" meaningless). The timestamped directory also keeps evidence for every run.
    val stamp = LocalDateTime.now().toString().replace(':', '-').substringBefore('.')
    val profile = baseDir.resolve("run-$stamp")
    Files.createDirectories(profile)

    line("SHIORI_E2E_START ${LocalDateTime.now()}")
    line("profile=$profile")
    line("query=$query")
    line("extensionsDirRequested=${System.getProperty("shiori.extensionsDir") ?: "(default)"}")

    // T6R: the host is a separate JVM; the UI process only speaks IPC with it.
    val extensionsDir = ExtensionDirectory.resolve(profile).directory
    val host = RemoteSourceHost(
        dataDir = profile,
        extensionsDir = extensionsDir,
    )
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    var data: tachiyomi.data.ShioriDataLayer? = null

    try {
        runBlocking {
            // --- 1. host + sources -------------------------------------------------------
            val extensions = ExtensionDirectory.resolve(profile)
            line(extensions.report)
            line(ExtensionDirectory.installHint(extensions))
            val sources = withTimeout(180_000) { host.listSources() }
            val failures = host.loadFailures()
            line("sources=${sources.size}")
            line("sourceLoadFailures=${failures.size}")
            failures.forEach { line("  loadFailure: $it") }
            host.loadDuplicates().forEach { line("  duplicate: $it") }
            check(sources.isNotEmpty()) { "no extension sources loaded" }

            val source = pickSource(sources, requestedSourceId)
            line("source=${source.id} ${source.name} lang=${source.lang} extension=${source.extensionName}")

            // --- 2. search ---------------------------------------------------------------
            var mangaPage = withTimeout(180_000) {
                ExtensionCatalogue(host).search(source.id, query, page = 1)
            }
            var usedQuery = query
            if (mangaPage.items.isEmpty()) {
                // A second, very common query for sources that index differently; still a real
                // keyword search (no filter tree is forwarded, documented limitation).
                usedQuery = source.name.takeIf { it.isNotBlank() } ?: query
                line("searchEmptyFor=$query retry=$usedQuery")
                mangaPage = withTimeout(180_000) {
                    ExtensionCatalogue(host).search(source.id, usedQuery, page = 1)
                }
            }
            check(mangaPage.items.isNotEmpty()) { "search returned no results for '$usedQuery'" }
            val first = mangaPage.items.first()
            line("searchQuery=$usedQuery results=${mangaPage.items.size} first=${first.title} url=${first.url}")
            line("searchHasNextPage=${mangaPage.hasNextPage}")

            // --- 3. details + chapters ---------------------------------------------------
            val catalogue = ExtensionCatalogue(host, extensionListStatus = ExtensionDirectory.installHint(extensions))
            line("catalogueSources=${catalogue.sources().size}")
            catalogue.notices.forEach { line("catalogueNotice=$it") }
            val details = withTimeout(240_000) { catalogue.details(source.id, first.url) }
            line("detailsTitle=${details.manga.title} status=${details.manga.status} chapters=${details.chapters.size}")
            line("detailsGenres=${details.manga.genres.joinToString(",")}")
            check(details.chapters.isNotEmpty()) { "chapter list is empty" }
            val chapter = details.chapters.first()
            // The URL that the reader/progress store will use — must equal the one written to the
            // database below (T5 wiring point #2).
            line("chapterUrl=${chapter.url} name=${chapter.name} number=${chapter.chapterNumber}")

            // --- 4. pages + image --------------------------------------------------------
            val pageSource = ExtensionChapterPageSource(host)
            val pages = withTimeout(240_000) {
                pageSource.pages(source.id, details.manga.url, chapter.url)
            }
            line("pages=${pages.size}")
            check(pages.isNotEmpty()) { "page list is empty" }
            val firstPage = pages.first()
            val pagePayload = withTimeout(180_000) {
                app.shiori.desktop.reader.HostPageUrls.parse(firstPage.url)?.let { (sid, url) ->
                    host.fetchImage(sid, url)
                } ?: error("page url is not a host url: ${firstPage.url}")
            }
            val magic = pagePayload.bytes.take(12).joinToString(" ") { "%02x".format(it) }
            line("page0Bytes=${pagePayload.size} contentType=${pagePayload.contentType} magic=$magic")
            check(pagePayload.size > 1024) { "page image is suspiciously small" }
            check(isKnownImageMagic(pagePayload.bytes)) { "page bytes are not a known image" }

            // --- 5. persist: shelf + progress through the real data layer ----------------
            val layer = tachiyomi.data.ShioriDataLayer.open(profile.toFile())
            data = layer
            layer.registerInjekt()
            val libraryStore = SqlLibraryStore(layer, appScope)
            val bridge = ReaderDataBridge(layer, sourceKey = SourceKeys.resolver())
            val decorated = bridge.decorate(
                details.copy(manga = details.manga.copy(chapterCount = details.chapters.size)),
            )
            libraryStore.add(decorated.manga)
            val sourceKey = SourceKeys.of(source.id)
            line("sourceKey=$sourceKey numeric=${SourceKeys.isNumeric(source.id)}")
            line("mangaId=${layer.mangaRepository.getMangaByUrlAndSourceId(details.manga.url, sourceKey)?.id}")
            val savedPage = minOf(3, pages.size - 1)
            bridge.saveProgress(
                ReaderProgress(
                    sourceId = source.id,
                    mangaUrl = details.manga.url,
                    chapterUrl = chapter.url,
                    pageIndex = savedPage,
                    pageCount = pages.size,
                ),
            )
            val before = bridge.loadProgress(source.id, details.manga.url, chapter.url)
            line("progressBeforeRestart=${before?.pageIndex} pageCount=${before?.pageCount}")
            check(before?.pageIndex == savedPage) { "progress was not written" }
            libraryStore.refresh()
            line("libraryBeforeRestart=${libraryStore.entries.value.map { it.title }}")
            check(libraryStore.contains(source.id, details.manga.url)) { "shelf does not contain the manga" }

            // --- 6. restart: close the data layer, reopen the same database -------------
            layer.close()
            data = null

            val reopened = tachiyomi.data.ShioriDataLayer.open(profile.toFile())
            data = reopened
            reopened.registerInjekt()
            val libraryAfter = SqlLibraryStore(reopened, appScope)
            val bridgeAfter = ReaderDataBridge(reopened, sourceKey = SourceKeys.resolver())
            libraryAfter.refresh()
            val shelf = libraryAfter.entries.value
            line("libraryAfterRestart=${shelf.map { it.title }}")
            check(libraryAfter.contains(source.id, details.manga.url)) {
                "shelf lost the manga after reopening the database"
            }
            val after = bridgeAfter.loadProgress(source.id, details.manga.url, chapter.url)
            line("progressAfterRestart=${after?.pageIndex}")
            check(after?.pageIndex == savedPage) {
                "reading position lost after reopening the database (was $savedPage, got ${after?.pageIndex})"
            }
            val detailsAfter = withTimeout(120_000) { bridgeAfter.decorate(details) }
            line("detailChaptersAfterRestart=${detailsAfter.chapters.size}")
            val chapterAfter = detailsAfter.chapters.firstOrNull { it.url == chapter.url }
            line("chapterRowAfterRestart=page=${chapterAfter?.lastPageRead} read=${chapterAfter?.read}")
            check((chapterAfter?.lastPageRead ?: 0) >= savedPage) {
                "chapter row lost lastPageRead after restart"
            }

            passed = true
        }
    } catch (t: Throwable) {
        failure = "${t::class.java.simpleName}: ${t.message}"
        line("SHIORI_E2E_ERROR $failure")
        t.printStackTrace()
    } finally {
        runCatching { data?.close() }
        runCatching { appScope.cancel() }
        runCatching { host.close() }
        line("SHIORI_E2E_RESULT ${if (passed) "PASS" else "FAIL"}")
        line("SHIORI_E2E_END ${LocalDateTime.now()}")
        Files.createDirectories(reportPath.parent)
        Files.writeString(reportPath, log.joinToString("\n") + "\n")
        println("SHIORI_E2E_REPORT=$reportPath")
    }

    if (!passed) {
        System.err.println("SHIORI_E2E_FAIL: $failure")
        exitProcess(1)
    }
    println("SHIORI_E2E_OK")
}

private fun pickSource(sources: List<SourceDto>, requested: String?): SourceDto {
    requested?.let { id -> sources.firstOrNull { it.id == id }?.let { return it } }
    // Prefer sources the T2R acceptance already proved usable, then the rest in stable order.
    val ranked = sources.sortedBy { dto ->
        val name = dto.name.lowercase()
        when {
            name.contains("copy") || dto.name.contains("拷贝") -> 0
            dto.lang.equals("zh", true) -> 1
            else -> 2
        }
    }
    return ranked.first()
}

private fun isKnownImageMagic(bytes: ByteArray): Boolean {
    fun at(i: Int): Int = bytes.getOrNull(i)?.toInt()?.and(0xFF) ?: -1
    // JPEG: FF D8 FF | PNG: 89 50 4E 47 | GIF: 47 49 46 | WEBP: RIFF....WEBP
    if (at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF) return true
    if (at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47) return true
    if (at(0) == 0x47 && at(1) == 0x49 && at(2) == 0x46) return true
    if (at(0) == 0x52 && at(1) == 0x49 && at(2) == 0x46 && at(3) == 0x46 &&
        at(8) == 0x57 && at(9) == 0x45 && at(10) == 0x42 && at(11) == 0x50
    ) {
        return true
    }
    return false
}
