package app.shiori.engine.server

import app.shiori.desktop.ShioriEngine
import app.shiori.desktop.local.LocalSource
import app.shiori.desktop.local.LocalSourceException
import app.shiori.sourcehost.api.SourceDto
import app.shiori.ui.model.BrowseOrder
import app.shiori.ui.reader.ReaderDisplayMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * The endpoints' business logic: engine seams → wire DTOs.
 *
 * Deliberately thin — no HTTP types, no status codes except through [HttpError]. The transport
 * (auth, CORS, ETag, error envelope) lives in [EngineServer]; this class only decides what the
 * engine is asked and what comes back.
 *
 * Library semantics (matching the Compose app):
 *  - `GET /api/library` answers the store's current `entries` snapshot. The server performs one
 *    refresh at startup so the handshake line means "shelf loaded", and every mutation refreshes
 *    by itself (`SqlLibraryStore.add`/`remove` re-query the shelf).
 *  - `POST /api/library` behaves like the detail screen's "加入书架": the engine first loads the
 *    manga from its source (`Catalogue.details`, which also mirrors the row and its chapters into
 *    the database), then sets `favorite`. Asking the source is intentional: inserting a title-only
 *    row would leave a permanently sparse shelf entry (`ReaderDataBridge.decorate` does not
 *    overwrite `og_*` fields later).
 *
 * T53 not-found policy (also in docs/tasks/T53-engine-endpoints.md §4): a 404 is only returned when
 * the engine can **prove** the absence locally —
 *  - `source_not_found`: the id is not in `SourceHostApi.listSources()`;
 *  - `manga_not_found`: the shelf does not contain the manga (delete by key, or `source` inference
 *    for `/api/reader/pages`);
 *  - `chapter_not_found`: the engine has already failed to list the pages and the source's own
 *    chapter directory (asked once, only on that failure path) does not contain the chapter URL.
 * A source-side "this manga does not exist" cannot be told apart from a network/configuration
 * failure through the current host seam (`SourceHostException` carries no code), so details
 * failures stay `502 catalogue_error` with the extension's message instead of a made-up 404.
 */
internal class EngineApi(private val engine: ShioriEngine) {

    /** T55: the same reader seam the Compose reader uses, plus a read-back of the stored row. */
    private val readerProgress = ReaderProgressService(engine)

    /** Local source instance (T77); reads its configuration file on each use. */
    private val local = LocalSource(engine.dataDir)

    suspend fun sources(): WireSourcesResponse {
        val sources = buildList {
            addAll(engine.catalogue.sources())
            add(local.sourceRef())
        }
        return WireSourcesResponse(sources.map { it.toWire() })
    }

    /** `GET /api/local-source` — the fixed `<data>/local` directory (upstream has no picker). */
    suspend fun localSource(): WireLocalSourceResponse = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        WireLocalSourceResponse(
            path = local.directory().toAbsolutePath().toString(),
            active = true,
            series = local.seriesCount(),
        )
    }

    // --- downloads (upstream DownloadService parity) -------------------------------------

    /**
     * `GET /api/downloads` — live queue plus the aggregated downloaded library on disk.
     *
     * The disk aggregate is refreshed only when the queue is idle: while a chapter is in flight the
     * live counters are what the UI draws, and a directory walk on every poll would be wasteful.
     */
    suspend fun downloads(): WireDownloadsResponse {
        val downloads = engine.downloads
        val snapshot = downloads.state.value
        if (snapshot.active == 0 && snapshot.completed > 0) {
            downloads.refreshDownloaded()
        }
        return downloads.state.value.toWire()
    }

    /**
     * `POST /api/downloads` — queue one chapter.
     *
     * The chapter is resolved through the same `Catalogue.details` seam the detail screen uses, so
     * a chapter that the source no longer lists is a 404 instead of a silently stuck row.
     */
    suspend fun enqueueDownload(request: WireDownloadEnqueueRequest): WireDownloadEnqueueResponse {
        if (request.sourceId.isBlank() || request.mangaUrl.isBlank() || request.chapterUrl.isBlank()) {
            throw HttpError(400, "missing_parameter", "sourceId / mangaUrl / chapterUrl 必填")
        }
        requireSource(request.sourceId)
        if (request.sourceId == LocalSource.SOURCE_ID) {
            throw HttpError(400, "local_source_no_download", "本地图源的章节已经是本地文件，无需下载")
        }
        val details = engine.catalogue.details(request.sourceId, request.mangaUrl)
        val chapter = details.chapters.firstOrNull { it.url == request.chapterUrl }
            ?: throw HttpError(
                404,
                "chapter_not_found",
                "源里没有这个章节：${request.chapterUrl}（章节列表来自 GET /api/manga）",
            )
        val queued = engine.downloads.enqueueChapter(details, chapter)
        return WireDownloadEnqueueResponse(queued = queued, downloads = downloads())
    }

    /** `POST /api/downloads/actions` — pause / resume / cancel / retry / remove (per chapter or whole queue). */
    suspend fun downloadAction(request: WireDownloadActionRequest): WireDownloadsResponse {
        val downloads = engine.downloads
        when (request.action.lowercase()) {
            "pause" -> downloads.pause()
            "resume" -> downloads.resume()
            "cancel-all" -> downloads.cancelAll()
            "remove-completed" -> downloads.removeCompleted()
            "cancel" -> downloads.cancel(requireChapterId(request))
            "retry" -> downloads.retry(requireChapterId(request))
            "remove" -> downloads.remove(requireChapterId(request))
            else -> throw HttpError(
                400,
                "unknown_action",
                "未知操作：${request.action}（支持 pause / resume / cancel / retry / remove / cancel-all / remove-completed）",
            )
        }
        return downloads()
    }

    private fun requireChapterId(request: WireDownloadActionRequest): Long {
        val id = request.chapterId
        if (id == null || id <= 0L) {
            throw HttpError(400, "missing_parameter", "操作 ${request.action} 需要 chapterId")
        }
        return id
    }

    /** `GET /api/downloads/status` — which chapters of one manga are fully on disk. */
    suspend fun downloadStatus(sourceId: String, mangaUrl: String): WireDownloadStatus {
        if (sourceId.isBlank() || mangaUrl.isBlank()) {
            throw HttpError(400, "missing_parameter", "source 与 manga 必填")
        }
        requireSource(sourceId)
        return WireDownloadStatus(chapterUrls = engine.downloads.downloadedChapterUrls(sourceId, mangaUrl).sorted())
    }

    // --- global search (upstream "search across sources") ---------------------------------

    /**
     * `GET /api/search` — fan out one keyword to every installed source.
     *
     * Bounded concurrency (6) and a per-source timeout keep one slow source from blocking the
     * answer; sources that fail or time out are reported in `failures` so the client can say
     * "12 sources answered, 1 failed" instead of implying the keyword does not exist.
     */
    suspend fun globalSearch(query: String, page: Int): WireGlobalSearchResponse {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) throw HttpError(400, "missing_parameter", "q 必填（非空关键词）")
        val sources = engine.catalogue.sources()
        if (sources.isEmpty()) {
            return WireGlobalSearchResponse(
                query = trimmed,
                page = page,
                sources = 0,
                completed = 0,
                failed = 0,
                timeoutMillis = SEARCH_TIMEOUT_MILLIS,
                groups = emptyList(),
                failures = emptyList(),
            )
        }
        val semaphore = Semaphore(SEARCH_CONCURRENCY)
        val groups = mutableListOf<WireSearchGroup>()
        val failures = mutableListOf<WireSearchFailure>()
        val lock = Mutex()
        coroutineScope {
            sources.map { source ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        val result = withTimeoutOrNull(SEARCH_TIMEOUT_MILLIS) {
                            runCatching { engine.catalogue.search(source.id, trimmed, page) }
                        }
                        lock.withLock {
                            when {
                                result == null -> failures += WireSearchFailure(
                                    sourceId = source.id,
                                    sourceName = source.name,
                                    message = "超时（${SEARCH_TIMEOUT_MILLIS / 1000}s）",
                                )
                                result.isFailure -> failures += WireSearchFailure(
                                    sourceId = source.id,
                                    sourceName = source.name,
                                    message = result.exceptionOrNull()?.let { describeSearchError(it) } ?: "未知错误",
                                )
                                else -> {
                                    val items = result.getOrThrow().items
                                    if (items.isNotEmpty()) {
                                        groups += WireSearchGroup(
                                            sourceId = source.id,
                                            sourceName = source.name,
                                            lang = source.lang,
                                            mangas = items.map { it.toWire() },
                                            hasNextPage = result.getOrThrow().hasNextPage,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }.awaitAll()
        }
        return WireGlobalSearchResponse(
            query = trimmed,
            page = page,
            sources = sources.size,
            completed = sources.size - failures.size,
            failed = failures.size,
            timeoutMillis = SEARCH_TIMEOUT_MILLIS,
            groups = groups.sortedWith(compareByDescending<WireSearchGroup> { it.mangas.size }.thenBy { it.sourceName }),
            failures = failures.sortedBy { it.sourceName },
        )
    }

    private fun describeSearchError(error: Throwable): String {
        val root = generateSequence(error) { it.cause }.last()
        return buildString {
            append(root::class.java.simpleName)
            root.message?.takeIf { it.isNotBlank() }?.let { append(": ").append(it) }
        }
    }



    /**
     * T52 source detail: the fields the list DTO (`Catalogue.sources` → [app.shiori.ui.model.SourceRef])
     * does not carry (display name, content warning, configurable flag, extension package/version).
     * Read straight from the host DTO because that is where the extension metadata lives; the
     * catalogue seam intentionally keeps its list model small.
     */
    suspend fun sourceDetail(sourceId: String): WireSourceDetail =
        requireSource(sourceId).toWireDetail()

    /**
     * T52: the extension's own settings screen (T23 seam), i.e. the source's "配置界面".
     *
     * Answers `supported=false` with a reason when the extension has no `PreferenceScreen`
     * (for example Komga's settings may be absent in some builds); that is a source-level fact,
     * not an engine failure, so it stays a 200 response the UI can render honestly.
     */
    suspend fun sourcePreferences(sourceId: String): WireSourcePreferences {
        // Fail with source_not_found instead of the host's generic error when the id is bogus.
        requireSource(sourceId)
        return engine.host.extensionPreferences(sourceId).toWire()
    }

    /**
     * T52/T53: one catalogue page of a source — `popular` (`getPopularManga`) or `latest`
     * (`getLatestUpdates`). Unknown source ids are a 404 here, not the seam's 502.
     */
    suspend fun sourceBrowse(
        sourceId: String,
        order: BrowseOrder,
        page: Int,
    ): WireSourceBrowseResponse {
        val result = if (sourceId == LocalSource.SOURCE_ID) {
            local.browse(page, order)
        } else {
            requireSource(sourceId)
            when (order) {
                BrowseOrder.POPULAR -> engine.catalogue.popular(sourceId, page)
                BrowseOrder.LATEST -> engine.catalogue.latest(sourceId, page)
            }
        }
        val items = result.items
        return WireSourceBrowseResponse(
            sourceId = sourceId,
            order = order.wireName,
            page = page,
            pageSize = minOf(items.size, MAX_PAGE_ITEMS),
            truncated = items.size > MAX_PAGE_ITEMS,
            mangas = items.take(MAX_PAGE_ITEMS).map { it.toWire() },
            // An empty page means "past the end" even if a source keeps claiming a next page:
            // returning hasNextPage=true there would give the client a cursor that never advances.
            hasNextPage = items.isNotEmpty() && (result.hasNextPage || items.size > MAX_PAGE_ITEMS),
        )
    }

    /**
     * T53: `getSearchManga` behind `GET /api/sources/{id}/search`.
     *
     * [query] is validated by the transport (`q` required and non-blank): an empty keyword is a
     * browse, not a search, and extensions interpret a blank query differently.
     */
    suspend fun sourceSearch(
        sourceId: String,
        query: String,
        page: Int,
    ): WireSourceSearchResponse {
        if (sourceId == LocalSource.SOURCE_ID) {
            val localResult = local.search(query, page)
            return WireSourceSearchResponse(
                sourceId = sourceId,
                query = query,
                page = page,
                pageSize = localResult.items.size,
                hasNextPage = localResult.hasNextPage,
                truncated = false,
                mangas = localResult.items.map { it.toWire() },
            )
        }
        requireSource(sourceId)
        val result = engine.catalogue.search(sourceId, query, page)
        val items = result.items
        return WireSourceSearchResponse(
            sourceId = sourceId,
            query = query,
            page = page,
            pageSize = minOf(items.size, MAX_PAGE_ITEMS),
            truncated = items.size > MAX_PAGE_ITEMS,
            mangas = items.take(MAX_PAGE_ITEMS).map { it.toWire() },
            hasNextPage = items.isNotEmpty() && (result.hasNextPage || items.size > MAX_PAGE_ITEMS),
        )
    }

    /**
     * T52: the source's filter tree (T50 seam) — the "筛选" part of a source's configuration.
     *
     * A source without filters answers an empty list (optionally with `unsupportedReason`); that
     * is a normal answer, so it stays 200 instead of becoming an error the UI would have to hide.
     */
    suspend fun sourceFilters(sourceId: String): WireSourceFilters {
        requireSource(sourceId)
        return engine.host.filters(sourceId).toWire(sourceId)
    }

    /**
     * `GET /api/library` — the shelf **as of this request**.
     *
     * T65: `libraryStore` is a snapshot that only its own mutations used to refresh, so a write
     * that reaches SQLite through another path (the backup import through `BackupManager`, the
     * category delete with `deleteManga=true`) left it at the engine's start-up value: the same
     * process answered `total=0` here while `GET /api/statistics` already said 3 (the T62 §7 #4
     * defect). The read path re-reads the database first, exactly like every other local list in
     * T57 §2.1 (history / updates / update errors / categories), so the endpoint is a request-time
     * snapshot and the server owns it — no client-side reload or engine reconnect is involved.
     */
    suspend fun library(): WireLibraryResponse {
        engine.libraryStore.refresh()
        val entries = engine.libraryStore.entries.value
        return WireLibraryResponse(
            entries = entries.map { it.toWire() },
            total = entries.size,
            unreadTotal = entries.sumOf { it.unreadCount.coerceAtLeast(0) },
        )
    }

    suspend fun addToLibrary(request: WireAddLibraryRequest): WireAddLibraryResponse {
        val sourceId = request.effectiveSourceId
        val url = request.url
        if (sourceId.isBlank() || url.isBlank()) {
            throw HttpError(400, "missing_parameter", "sourceId 与 url 必填")
        }
        requireSource(sourceId)
        if (engine.libraryStore.contains(sourceId, url)) {
            val entry = libraryEntry(sourceId, url)
                ?: throw HttpError(500, "internal_error", "书架已包含该漫画，但读取书架条目失败")
            return WireAddLibraryResponse(added = false, alreadyInLibrary = true, entry = entry)
        }
        val details = engine.catalogue.details(sourceId, url)
        engine.libraryStore.add(details.manga)
        return WireAddLibraryResponse(
            added = true,
            alreadyInLibrary = false,
            entry = libraryEntry(sourceId, url) ?: details.manga.toWire(),
        )
    }

    /**
     * T53: `DELETE /api/library/{key}` — the shelf's "移出书架".
     *
     * [key] is the `<sourceId>/<url>` value `GET /api/library` (and every wire manga) already
     * exposes, split at the **first** `/` because a source id never contains one and manga URLs
     * do. Removal is a **local** operation: the source is deliberately not required to still be
     * installed, otherwise an orphaned shelf row could never be cleaned up. A manga that is not on
     * the shelf is `manga_not_found` (the same code the detail screen's toggle needs for its
     * second click), a malformed key is `bad_parameter`.
     *
     * `LibraryStore.remove` keeps the database row and only clears `favorite` (upstream semantics),
     * so reading history/progress survives a remove/re-add. The returned [WireRemoveLibraryResponse.entry]
     * is the row as it looked before removal; it is `null` when 仅限已下载内容 filtered it out of
     * `entries` (the removal still operates on the whole shelf).
     */
    suspend fun removeFromLibrary(key: String): WireRemoveLibraryResponse {
        val separator = key.indexOf('/')
        if (separator <= 0 || separator == key.lastIndex) {
            throw HttpError(
                400,
                "bad_parameter",
                "key 应为 <sourceId>/<url>（GET /api/library 的 entry.key），收到：$key",
            )
        }
        val sourceId = key.substring(0, separator)
        val url = key.substring(separator + 1)
        val entry = engine.libraryStore.entries.value
            .firstOrNull { it.sourceId == sourceId && it.url == url }
            ?.toWire()
        if (!engine.libraryStore.contains(sourceId, url)) {
            throw HttpError(404, "manga_not_found", "书架里没有这部漫画：$key")
        }
        engine.libraryStore.remove(sourceId, url)
        return WireRemoveLibraryResponse(removed = true, key = key, entry = entry)
    }

    suspend fun manga(sourceId: String, mangaUrl: String): WireMangaResponse {
        val details = try {
            if (sourceId == LocalSource.SOURCE_ID) {
                // Same seam the extension catalogue uses through ProgressAwareCatalogue: without
                // manga/chapter rows the reader has nowhere to store progress (T78 QA D4).
                val details = local.details(mangaUrl)
                runCatching { engine.readerBridge.decorate(details) }.getOrDefault(details)
            }
            else {
                requireSource(sourceId)
                engine.catalogue.details(sourceId, mangaUrl)
            }
        } catch (e: LocalSourceException) {
            throw HttpError(404, "manga_not_found", e.message ?: "本地作品不存在")
        }
        // The source's summary cannot know the local shelf; answer from the seam that owns it so
        // the detail page's "加入书架/已在书架" switch is truthful on the first render.
        val inLibrary = engine.libraryStore.contains(sourceId, mangaUrl)
        val shelfEntry = engine.libraryStore.entries.value
            .firstOrNull { it.sourceId == sourceId && it.url == mangaUrl }
        val manga = details.manga.copy(
            inLibrary = inLibrary,
            unreadCount = shelfEntry?.unreadCount ?: details.manga.unreadCount,
        )
        val chapters = details.chapters
        val lastReadChapterUrl = details.lastReadChapterUrl
        return WireMangaResponse(
            manga = manga.toWire(),
            chapters = chapters.map { it.toWire() },
            lastReadChapterUrl = lastReadChapterUrl,
            progress = WireReadingProgress(
                lastReadChapterUrl = lastReadChapterUrl,
                lastReadChapterName = lastReadChapterUrl
                    ?.let { url -> chapters.firstOrNull { it.url == url }?.name },
                readChapters = chapters.count { it.read },
                totalChapters = chapters.size,
            ),
        )
    }

    /**
     * T53: `GET /api/reader/pages` — one chapter's pages through the offline-first page seam.
     *
     * `source` may be omitted; the engine then resolves it from the shelf entry with the same
     * manga URL. That covers the documented URL shape `?manga=&chapter=`, but a manga that is not
     * on the shelf cannot be resolved locally, so it is `manga_not_found` with a hint to pass
     * `source` explicitly (which the detail page always knows).
     *
     * `chapter_not_found` is only decided **after** the page seam failed: the engine asks the
     * source's own chapter directory once, and if that directory is non-empty and does not contain
     * the URL, the chapter really is absent. A directory request that also fails leaves the
     * original error intact (offline → 503 `chapter_offline`), so a network outage is never
     * mislabelled as "no such chapter".
     */
    suspend fun readerPages(
        sourceId: String?,
        mangaUrl: String,
        chapterUrl: String,
    ): WireReaderPagesResponse {
        val resolvedSourceId = resolveSourceId(sourceId, mangaUrl)
        val pages = try {
            if (resolvedSourceId == LocalSource.SOURCE_ID) local.pages(mangaUrl, chapterUrl)
            else engine.pageSource.pages(resolvedSourceId, mangaUrl, chapterUrl)
        } catch (e: LocalSourceException) {
            throw HttpError(404, "chapter_not_found", e.message ?: "本地章节不存在")
        } catch (e: Exception) {
            if (chapterAbsentFromSource(resolvedSourceId, mangaUrl, chapterUrl)) {
                throw HttpError(
                    404,
                    "chapter_not_found",
                    "源里没有这个章节：$chapterUrl（来源 $resolvedSourceId 的章节目录取自 GET /api/manga）",
                )
            }
            throw e
        }
        return WireReaderPagesResponse(
            sourceId = resolvedSourceId,
            manga = mangaUrl,
            chapter = chapterUrl,
            pageCount = pages.size,
            pages = pages.map { page ->
                WireReaderPage(
                    index = page.index,
                    number = page.number,
                    url = pagePathOf(page.url),
                    aspectRatio = page.aspectRatio,
                )
            },
            // T55: where the reader should resume. Read from the chapter row after the page list
            // succeeded; `null` = no row yet (never decorated), so the client starts at page 1
            // instead of pretending a saved position exists.
            progress = readerProgress.state(resolvedSourceId, mangaUrl, chapterUrl),
            // T79: the work's own mode (`mangas.viewer`); 0 = inherit the global default.
            viewer = engine.readerBridge.mangaDisplayMode(resolvedSourceId, mangaUrl)?.flagValue ?: 0,
        )
    }

    /**
     * T55: `PUT /api/reader/progress` — the reader's page position, written through the engine's
     * own reader seam and read back.
     *
     * The source may be omitted for a manga on the shelf (same resolution as [readerPages]); when it
     * is given it must exist (404 `source_not_found`). The manga/chapter themselves are **local**
     * rows: a chapter the detail never decorated has no row to hold progress, and the honest answer
     * is `saved=false` (HTTP 200) rather than an invented position.
     */
    suspend fun saveReaderProgress(request: WireReaderProgressRequest): WireReaderProgressResponse {
        val mangaUrl = request.effectiveMangaUrl
        val chapterUrl = request.effectiveChapterUrl
        if (mangaUrl.isBlank()) {
            throw HttpError(400, "missing_parameter", "缺少 mangaUrl（GET /api/reader/pages 的 manga）")
        }
        if (chapterUrl.isBlank()) {
            throw HttpError(400, "missing_parameter", "缺少 chapterUrl（GET /api/reader/pages 的 chapter）")
        }
        val sourceId = resolveSourceId(request.effectiveSourceId, mangaUrl)
        return readerProgress.save(request, sourceId)
    }

    /**
     * T79: `PUT /api/reader/mode` — the reader's per-work reading mode.
     *
     * Upstream keeps this on the manga row (`manga.readingMode`, column `mangas.viewer`, flag
     * values 0..5), not in preferences, so a work remembers its mode independently of the default
     * and the value survives an export/import. `default` writes 0 back, i.e. "inherit again".
     *
     * The answer is a read-back: [WireReaderModeResponse.saved] is false when the manga has no
     * database row (a catalogue entry the detail never decorated), instead of claiming a write
     * that did not happen.
     */
    suspend fun saveReaderMode(request: WireReaderModeRequest): WireReaderModeResponse {
        val mangaUrl = request.effectiveMangaUrl
        if (mangaUrl.isBlank()) {
            throw HttpError(400, "missing_parameter", "缺少 mangaUrl（GET /api/reader/pages 的 manga）")
        }
        val raw = request.mode
            ?: throw HttpError(
                400,
                "missing_parameter",
                "缺少 mode（${ReaderDisplayMode.entries.joinToString("/") { it.key }}）",
            )
        val mode = ReaderDisplayMode.entries.firstOrNull { it.key == raw }
            ?: throw HttpError(
                400,
                "bad_parameter",
                "mode 只接受 ${ReaderDisplayMode.entries.joinToString("/") { it.key }}，收到：$raw",
            )
        val sourceId = resolveSourceId(request.effectiveSourceId, mangaUrl)
        val stored = engine.readerBridge.setMangaDisplayMode(sourceId, mangaUrl, mode)
            ?: return WireReaderModeResponse(
                saved = false,
                viewer = ReaderDisplayMode.DEFAULT.flagValue,
                mode = ReaderDisplayMode.DEFAULT.key,
            )
        return WireReaderModeResponse(saved = true, viewer = stored.flagValue, mode = stored.key)
    }

    /** `source` wins when given; otherwise the shelf entry with the same manga URL supplies it. */
    private suspend fun resolveSourceId(sourceId: String?, mangaUrl: String): String {        if (!sourceId.isNullOrBlank()) {
            if (sourceId == LocalSource.SOURCE_ID) return sourceId
            requireSource(sourceId)
            return sourceId
        }
        val entry = engine.libraryStore.entries.value.firstOrNull { it.url == mangaUrl }
            ?: throw HttpError(
                404,
                "manga_not_found",
                "书架里没有 URL 为 $mangaUrl 的漫画，无法推断 source；" +
                    "请显式传 source（GET /api/manga 的 source 参数）",
            )
        return entry.sourceId
    }

    /**
     * Runs only on the page seam's failure path (see [readerPages]); all costs and false-negative
     * risks are documented there. Failures answering this probe are not errors of their own.
     */
    private suspend fun chapterAbsentFromSource(
        sourceId: String,
        mangaUrl: String,
        chapterUrl: String,
    ): Boolean = try {
        val details = engine.catalogue.details(sourceId, mangaUrl)
        details.chapters.isNotEmpty() && details.chapters.none { it.url == chapterUrl }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    /** One source row or a 404 `source_not_found` (the code every source-scoped endpoint reuses). */
    private suspend fun requireSource(sourceId: String): SourceDto =
        engine.host.listSources().firstOrNull { it.id == sourceId }
            ?: throw HttpError(
                404,
                "source_not_found",
                "没有这个源：$sourceId（id 取自 GET /api/sources）",
            )

    private fun libraryEntry(sourceId: String, url: String) =
        engine.libraryStore.entries.value
            .firstOrNull { it.sourceId == sourceId && it.url == url }
            ?.toWire()

    companion object {
        /**
         * T53: hard upper bound of one catalogue response page.
         *
         * Extension pages are normally 20–60 items. A source returning more than this is capped
         * (and flagged `truncated`) so one misbehaving extension cannot make the engine produce an
         * unbounded JSON response; the engine does not re-slice normal pages because extension
         * pagination is not random access.
         */
        const val MAX_PAGE_ITEMS: Int = 200

        /** T71: upstream fans out with a small concurrency limit; 6 keeps 36 sources responsive. */
        const val SEARCH_CONCURRENCY: Int = 6
        const val SEARCH_TIMEOUT_MILLIS: Long = 12_000L
    }
}

/** Wire spelling of [BrowseOrder] (`popular` / `latest`, lower case). */
private val BrowseOrder.wireName: String get() = name.lowercase()

/** Decodes a request body into [WireAddLibraryRequest]; any parse failure is a 400 `invalid_json`. */
internal fun decodeAddLibraryRequest(body: String): WireAddLibraryRequest {
    val element = try {
        Json.parseToJsonElement(body)
    } catch (e: IllegalArgumentException) {
        throw HttpError(400, "invalid_json", "请求体不是合法 JSON：${e.message}")
    }
    val obj = element as? JsonObject
        ?: throw HttpError(400, "invalid_json", "请求体应为 JSON 对象")
    return try {
        WireJson.decodeFromJsonElement(WireAddLibraryRequest.serializer(), obj)
    } catch (e: IllegalArgumentException) {
        throw HttpError(400, "invalid_json", "请求体字段无效：${e.message}")
    }
}

/** Decodes a request body into [WireReaderProgressRequest]; any parse failure is a 400 `invalid_json`. */
internal fun decodeReaderProgressRequest(body: String): WireReaderProgressRequest {
    val element = try {
        Json.parseToJsonElement(body)
    } catch (e: IllegalArgumentException) {
        throw HttpError(400, "invalid_json", "请求体不是合法 JSON：${e.message}")
    }
    val obj = element as? JsonObject
        ?: throw HttpError(400, "invalid_json", "请求体应为 JSON 对象")
    return try {
        WireJson.decodeFromJsonElement(WireReaderProgressRequest.serializer(), obj)
    } catch (e: IllegalArgumentException) {
        throw HttpError(400, "invalid_json", "请求体字段无效：${e.message}")
    }
}

/** Decodes a request body into [WireReaderModeRequest]; any parse failure is a 400 `invalid_json`. */
internal fun decodeReaderModeRequest(body: String): WireReaderModeRequest {
    val element = try {
        Json.parseToJsonElement(body)
    } catch (e: IllegalArgumentException) {
        throw HttpError(400, "invalid_json", "请求体不是合法 JSON：${e.message}")
    }
    val obj = element as? JsonObject
        ?: throw HttpError(400, "invalid_json", "请求体应为 JSON 对象")
    return try {
        WireJson.decodeFromJsonElement(WireReaderModeRequest.serializer(), obj)
    } catch (e: IllegalArgumentException) {
        throw HttpError(400, "invalid_json", "请求体字段无效：${e.message}")
    }
}
