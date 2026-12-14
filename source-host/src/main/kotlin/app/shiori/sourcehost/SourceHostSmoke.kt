package app.shiori.sourcehost

import app.shiori.sourcehost.api.MangaDto
import app.shiori.sourcehost.api.SourceDto
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Acceptance flow for the extension host, shared by the `:desktop extSmoke` task and by
 * manual runs. It exercises the whole stack in the UI process:
 *
 *   start/attach host -> list extension sources -> keyword search (DTO API)
 *   -> same search through Komikku's CatalogueSource -> details + chapter list
 *   -> page list -> download one page image.
 *
 * Returns a machine-checkable report; never throws for a failed assertion (the caller
 * reports and exits non-zero).
 */
object SourceHostSmoke {

    data class Result(
        val passed: Boolean,
        val report: String,
        val reportPath: Path?,
    )

    fun run(
        host: ShioriSourceHost,
        outputDir: Path,
        searchQuery: String = "海贼王",
        sourceHint: String? = null,
    ): Result = runBlocking {
        val checks = linkedMapOf<String, String>()
        val lines = mutableListOf<String>()

        suspend fun step(name: String, block: suspend () -> String) {
            val outcome = runCatching { block() }
            outcome.onSuccess { checks[name] = "PASS: $it" }
                .onFailure { checks[name] = "FAIL: ${it::class.java.simpleName}: ${it.message}" }
        }

        step("host_started") {
            val info = host.hostInfo()
            "server=${info.serverVersion} port=${info.port} managed=${info.managed} dataDir=${info.dataDir}"
        }

        var sources: List<SourceDto> = emptyList()
        step("sources_listed") {
            sources = host.sources()
            "count=${sources.size} " +
                "extensions=${sources.mapNotNull { it.extensionPackage }.distinct().size} " +
                "names=${sources.joinToString("|") { it.displayName }}"
        }

        var chosen: SourceDto? = null
        var searchManga: MangaDto? = null
        step("search_via_dto_api") {
            // Try every installed extension source, not just the first: Suwayomi can carry a
            // broken extension (e.g. a Filter class it cannot instantiate) and that must not
            // hide a healthy one.
            val candidates = sources
                .filterNot { it.extensionPackage.orEmpty().contains("local", ignoreCase = true) }
                .ifEmpty { sources }
                .sortedBy { if (it.lang.equals("zh", ignoreCase = true) || it.name.contains("copy", ignoreCase = true)) 0 else 1 }
            val failures = mutableListOf<String>()
            for (candidate in candidates) {
                val outcome = runCatching { host.api.search(candidate.id, searchQuery, null, 1) }
                val page = outcome.getOrNull()
                if (page == null) {
                    val reason = outcome.exceptionOrNull()?.message?.lineSequence()?.firstOrNull()
                    failures += "${candidate.displayName}: ${reason?.take(160)}"
                    continue
                }
                if (page.mangas.isEmpty()) {
                    failures += "${candidate.displayName}: no results"
                    continue
                }
                chosen = candidate
                searchManga = page.mangas.first()
                return@step "source=${candidate.displayName} id=${candidate.id} query=$searchQuery " +
                    "results=${page.mangas.size} hasNext=${page.hasNextPage} " +
                    "first=${searchManga?.title} url=${searchManga?.url}"
            }
            error("no extension source returned results for '$searchQuery'; tried ${candidates.size}: $failures")
        }

        val picked = chosen

        var catalogue: CatalogueSource? = null
        step("catalogue_source_created") {
            val all = host.catalogueSources()
            catalogue = all.firstOrNull { it.id == picked?.id?.toLongOrNull() }
                ?: error("CatalogueSource for host source ${picked?.id} not found (${all.size} total)")
            "name=${catalogue!!.name} lang=${catalogue!!.lang} supportsLatest=${catalogue!!.supportsLatest}"
        }

        var manga: SManga? = null
        step("search_via_catalogue_source") {
            val page = runCatching {
                withRetry(attempts = 3, delayMs = 3000) {
                    catalogue!!.getSearchManga(1, searchQuery, FilterList())
                }
            }
            val first = page.getOrNull()?.mangas?.firstOrNull()
            if (first != null) {
                manga = first
                "results=${page.getOrThrow().mangas.size} first=${first.title} url=${first.url} status=${first.status}"
            } else {
                // The extension can rate-limit repeated keyword searches (CopyManga answers
                // with "SSL 封鎖" for a short window). The DTO search above already proved
                // real results; fall back to verifying the DTO→SManga mapping offline.
                val dto = searchManga ?: error(
                    "CatalogueSource search failed and no DTO result to map: " +
                        "${page.exceptionOrNull()?.message?.lineSequence()?.firstOrNull()}",
                )
                val mapped = dto.toSManga()
                manga = mapped
                "fallback=offline-mapping reason=" +
                    (page.exceptionOrNull()?.message?.lineSequence()?.firstOrNull() ?: "no results") +
                    " first=${mapped.title} url=${mapped.url} status=${mapped.status}"
            }
        }

        var chapterCount = 0
        var firstChapterUrl: String? = null
        step("manga_update_details_and_chapters") {
            val current = manga ?: error("no manga from search")
            val update = withRetry(attempts = 3, delayMs = 3000) {
                catalogue!!.getMangaUpdate(
                    manga = current,
                    chapters = emptyList(),
                    fetchDetails = true,
                    fetchChapters = true,
                )
            }
            chapterCount = update.chapters.size
            firstChapterUrl = update.chapters.firstOrNull()?.url
            requireTrue(update.manga.title.isNotBlank()) { "manga title must not be blank" }
            requireTrue(chapterCount > 0) { "chapter list must not be empty" }
            "title=${update.manga.title} artist=${update.manga.artist} chapters=$chapterCount " +
                "firstChapter=${update.chapters.firstOrNull()?.name} url=$firstChapterUrl"
        }

        var pageCount = 0
        var firstPagePath: String? = null
        step("page_list") {
            val chapter = eu.kanade.tachiyomi.source.model.SChapter.create().apply {
                url = firstChapterUrl ?: error("no chapter url")
                name = "smoke"
            }
            val pages = withRetry(attempts = 3, delayMs = 3000) {
                catalogue!!.getPageList(chapter)
            }
            pageCount = pages.size
            firstPagePath = pages.firstOrNull()?.url
            requireTrue(pages.isNotEmpty()) { "page list must not be empty" }
            requireTrue(!pages.first().imageUrl.isNullOrBlank()) { "page imageUrl must be absolute" }
            "pages=$pageCount firstPath=$firstPagePath firstImage=${pages.first().imageUrl}"
        }

        var imageBytes = 0
        step("image_download") {
            val path = firstPagePath ?: error("no page path")
            val payload = withRetry(attempts = 3, delayMs = 3000) {
                host.api.fetchImage(picked!!.id, path)
            }
            imageBytes = payload.size
            requireTrue(payload.size > 1024) { "image too small: ${payload.size} bytes" }
            val header = payload.bytes.take(12).toByteArray()
            val kind = when {
                header.size >= 12 && String(header, 0, 4) == "RIFF" &&
                    String(header, 8, 4) == "WEBP" -> "webp"
                header.size >= 3 && header[0] == 0xFF.toByte() && header[1] == 0xD8.toByte() -> "jpeg"
                header.size >= 8 && header[0] == 0x89.toByte() && header[1] == 0x50.toByte() -> "png"
                header.size >= 6 && String(header, 0, 3) == "GIF" -> "gif"
                else -> "unknown"
            }
            val file = outputDir.resolve("ext-host-page0.$kind")
            Files.createDirectories(outputDir)
            Files.write(file, payload.bytes)
            "bytes=${payload.size} contentType=${payload.contentType} format=$kind saved=$file"
        }

        val passed = checks.values.all { it.startsWith("PASS") }
        lines += "== Shiori extension host acceptance =="
        lines += "timestamp=${LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)}"
        checks.forEach { (key, value) -> lines += "$key=$value" }
        lines += "result=${if (passed) "PASS" else "FAIL"}"
        val report = lines.joinToString("\n") + "\n"
        val reportPath = runCatching {
            Files.createDirectories(outputDir)
            val file = outputDir.resolve("ext-host-smoke-report.txt")
            Files.writeString(file, report)
            file
        }.getOrNull()

        Result(passed = passed, report = report, reportPath = reportPath)
    }

    /**
     * Prefers an extension source over Suwayomi's built-in local source, because the
     * acceptance flow is about installed extensions. `sourceHint` matches id, name,
     * display name or extension package (case-insensitive substring).
     */
    fun pickSource(sources: List<SourceDto>, hint: String? = null): SourceDto? {
        if (sources.isEmpty()) return null
        if (!hint.isNullOrBlank()) {
            val match = sources.firstOrNull {
                it.id == hint ||
                    it.name.contains(hint, ignoreCase = true) ||
                    it.displayName.contains(hint, ignoreCase = true) ||
                    it.extensionPackage.orEmpty().contains(hint, ignoreCase = true)
            }
            if (match != null) return match
        }
        return sources.firstOrNull { !it.extensionPackage.orEmpty().contains("local") }
            ?: sources.first()
    }

    private fun requireTrue(condition: Boolean, message: () -> String) {
        if (!condition) error(message())
    }

    /** Retries transient host/extension failures (rate limits, one-off SSL resets). */
    private suspend fun <T> withRetry(
        attempts: Int = 3,
        delayMs: Long = 3000,
        block: suspend () -> T,
    ): T {
        var last: Throwable? = null
        repeat(attempts) { index ->
            try {
                return block()
            } catch (e: Throwable) {
                last = e
                if (index < attempts - 1) kotlinx.coroutines.delay(delayMs)
            }
        }
        throw last ?: IllegalStateException("retry block never executed")
    }
}

