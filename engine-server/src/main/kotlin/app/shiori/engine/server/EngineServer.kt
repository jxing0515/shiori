package app.shiori.engine.server

import app.shiori.desktop.DataLocator
import app.shiori.desktop.ShioriAppInfo
import app.shiori.desktop.ShioriEngine
import app.shiori.desktop.source.ChapterOfflineException
import app.shiori.sourcehost.api.HostDiagnostics
import app.shiori.sourcehost.api.SourceHostApi
import app.shiori.sourcehost.api.SourceHostException
import app.shiori.ui.data.CatalogueDiagnostics
import app.shiori.ui.data.CatalogueException
import app.shiori.ui.model.BrowseOrder
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Paths
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The engine exposed as a loopback HTTP service (T44).
 *
 * Responsibilities that stay here and **never** leak into `:engine-core` (T43 §8.5):
 *
 *  - binding: `127.0.0.1` only — a request from another machine never reaches the engine;
 *  - auth: `Authorization: Bearer <token>` on every endpoint except `GET /health`; the image
 *    endpoints additionally accept `?token=` because `<img src>` cannot set headers (PLAN §4 phase 2);
 *  - the single error shape `{"code": "...", "message": "..."}`;
 *  - CORS: the renderer is `app://index.html` / `file://`, i.e. a different origin from
 *    `http://127.0.0.1:<port>`; without these headers `fetch` would fail before auth even runs;
 *  - lifecycle: stop accepting → close the engine in the documented order (T43 §8.4).
 *
 * Transport is the JDK's own [HttpServer] (`com.sun.net.httpserver`) with a virtual-thread
 * executor: Ktor is not in this machine's offline Gradle cache and the task forbids new external
 * dependencies. Handlers are synchronous and `runBlocking` onto the engine's suspend seams, which
 * is safe here — the engine does its database/IO work on its own dispatchers and never calls back
 * into the server.
 *
 * Start order matters: [start] loads the shelf once, so the stdout handshake line means "listening
 * **and** shelf loaded", and the first `GET /api/library` cannot race the store's init refresh.
 */
class EngineServer internal constructor(
    private val engine: ShioriEngine,
    val token: String,
    private val http: HttpServer,
    private val executor: ExecutorService,
) : AutoCloseable {

    val port: Int get() = http.address.port
    val address: InetSocketAddress get() = http.address
    val baseUrl: String get() = "http://$LOOPBACK:$port"

    private val api = EngineApi(engine)

    /** T57: the management seams (history/updates/categories/tags/statistics/settings/storage/backup/extensions). */
    private val seams = EngineSeamsApi(engine)
    private val images = ImageResolver(engine)
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    /**
     * T52: the source inventory is written to stderr exactly once (on the first `/api/sources`),
     * so the engine log proves how many sources the real host loaded and how many failed —
     * independent of what the window renders. Subsequent requests stay silent.
     */
    private val sourceInventoryLogged = AtomicBoolean(false)

    /** True between a successful [start] and [close]. */
    val isRunning: Boolean get() = started.get() && !closed.get()

    /** Starts accepting requests. Idempotent; called once by [Companion.start] / the main entry. */
    fun start() {
        check(!closed.get()) { "EngineServer 已关闭，不能重启" }
        if (!started.compareAndSet(false, true)) return
        try {
            // The handshake means "ready", including the shelf: load it before the first request.
            runBlocking { engine.libraryStore.refresh() }
            http.start()
        } catch (t: Throwable) {
            close()
            throw t
        }
    }

    /**
     * The stdout handshake line. Exactly one line, JSON, no pretty printing:
     *
     * ```
     * {"type":"shiori-engine-ready","port":54321,"baseUrl":"http://127.0.0.1:54321","token":"…","apiVersion":1,"version":"1.0.0","pid":1234}
     * ```
     */
    fun handshakeLine(): String = buildJsonObject {
        put("type", HANDSHAKE_TYPE)
        put("port", port)
        put("baseUrl", baseUrl)
        put("token", token)
        put("apiVersion", API_VERSION)
        put("version", ShioriAppInfo.VERSION)
        put("pid", ProcessHandle.current().pid())
    }.toString()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        // Stop accepting new exchanges first (in-flight ones get up to STOP_DELAY_SECONDS), then
        // shut the engine down in the order documented in docs/tasks/T43-engine-core.md §8.4.
        runCatching { http.stop(STOP_DELAY_SECONDS) }
        runCatching { executor.shutdownNow() }
        runCatching { engine.close() }
    }

    // --- request pipeline -------------------------------------------------------------

    private fun handle(exchange: HttpExchange) {
        val method = exchange.requestMethod.uppercase()
        val path = exchange.requestURI.path?.takeIf { it.isNotEmpty() } ?: "/"
        try {
            Http.prepare(exchange)
            if (method == OPTIONS) {
                Http.sendPreflight(exchange)
                return
            }
            if (path == HEALTH_PATH) {
                requireMethod(exchange, method, GET)
                sendHealth(exchange)
                return
            }
            if (!isAuthorized(exchange, path)) {
                throw HttpError(401, "unauthorized", "缺少或无效的 Bearer token")
            }
            // T52: source list and source-scoped resources are handled before the flat table
            // because their paths carry a variable id segment.
            if (path == SOURCES_PATH) {
                requireMethod(exchange, method, GET)
                sendSources(exchange)
                return
            }
            if (path.startsWith(SOURCES_PREFIX)) {
                requireMethod(exchange, method, GET)
                handleSourceResource(exchange, path)
                return
            }
            // T72: shelf batch actions are an exact path; check before the `{key}` prefix.
            if (path == LIBRARY_ACTIONS_PATH) {
                requireMethod(exchange, method, POST)
                val request = decodeWireBody(
                    Http.readJsonBody(exchange),
                    "书架批量操作",
                    WireLibraryBatchRequest.serializer(),
                )
                Http.sendSerializable(exchange, 200, runBlocking { seams.batchLibraryAction(request) })
                return
            }
            // T53/T57: `…/{id-or-key}` paths carry `/` once decoded, so they are matched before
            // the exact-path table and split/parsed by their own handlers.
            if (path.startsWith(LIBRARY_ITEM_PREFIX)) {
                handleLibraryItem(exchange, method, path)
                return
            }
            if (path.startsWith(HISTORY_ITEM_PREFIX)) {
                handleHistoryItem(exchange, method, path)
                return
            }
            if (path.startsWith(UPDATE_ERROR_ITEM_PREFIX)) {
                handleUpdateErrorItem(exchange, method, path)
                return
            }
            if (path.startsWith(CATEGORY_ITEM_PREFIX)) {
                handleCategoryItem(exchange, method, path)
                return
            }
            if (path.startsWith(SORT_TAG_ITEM_PREFIX)) {
                handleSortTagItem(exchange, method, path)
                return
            }
            // The two extension POST/PUT actions are exact paths; they must be checked before
            // the DELETE-by-package prefix (`/api/extensions/{pkg}`).
            if (path == EXTENSIONS_INSTALL_PATH) {
                requireMethod(exchange, method, POST)
                val request = decodeWireBody(
                    Http.readJsonBody(exchange),
                    "扩展安装",
                    WireExtensionInstallRequest.serializer(),
                )
                Http.sendSerializable(exchange, 200, runBlocking { seams.installExtension(request) })
                return
            }
            if (path == EXTENSIONS_REPOSITORY_PATH) {
                requireMethod(exchange, method, GET)
                val url = Http.queryParams(exchange.requestURI)["url"]
                Http.sendSerializable(exchange, 200, runBlocking { seams.extensionRepository(url) })
                return
            }
            if (path == EXTENSIONS_REPOSITORY_INSTALL_PATH) {
                requireMethod(exchange, method, POST)
                val request = decodeWireBody(
                    Http.readJsonBody(exchange),
                    "仓库安装扩展",
                    WireRepositoryInstallRequest.serializer(),
                )
                Http.sendSerializable(exchange, 200, runBlocking { seams.installFromRepository(request) })
                return
            }
            // T87: multi-repository management. `…/repositories/extensions` is exact and is checked
            // before the `…/repositories` collection route.
            if (path == EXTENSIONS_REPOSITORIES_CATALOG_PATH) {
                requireMethod(exchange, method, GET)
                Http.sendSerializable(exchange, 200, runBlocking { seams.extensionRepositoryCatalog() })
                return
            }
            if (path == EXTENSIONS_REPOSITORIES_PATH) {
                when (method) {
                    GET -> Http.sendSerializable(exchange, 200, runBlocking { seams.extensionRepositoryStores() })
                    POST -> {
                        val request = decodeWireBody(
                            Http.readJsonBody(exchange),
                            "添加扩展仓库",
                            WireRepositoryAddRequest.serializer(),
                        )
                        Http.sendSerializable(exchange, 200, runBlocking { seams.addExtensionRepository(request) })
                    }

                    PUT -> {
                        val request = decodeWireBody(
                            Http.readJsonBody(exchange),
                            "启用/停用扩展仓库",
                            WireRepositoryToggleRequest.serializer(),
                        )
                        Http.sendSerializable(exchange, 200, runBlocking { seams.setExtensionRepositoryEnabled(request) })
                    }

                    DELETE -> {
                        val url = Http.queryParams(exchange.requestURI)["url"]
                        Http.sendSerializable(exchange, 200, runBlocking { seams.removeExtensionRepository(url) })
                    }

                    else -> methodNotAllowed(exchange, "GET, POST, PUT, DELETE")
                }
                return
            }
            if (path == EXTENSIONS_PREFERENCES_PATH) {
                handleExtensionPreferences(exchange, method)
                return
            }
            if (path.startsWith(EXTENSIONS_PREFIX)) {
                handleExtensionItem(exchange, method, path)
                return
            }
            when (path) {
                "/api/library" -> when (method) {
                    GET -> Http.sendSerializable(exchange, 200, runBlocking { api.library() })
                    POST -> {
                        val request = decodeAddLibraryRequest(Http.readJsonBody(exchange))
                        Http.sendSerializable(exchange, 200, runBlocking { api.addToLibrary(request) })
                    }

                    else -> methodNotAllowed(exchange, "GET, POST")
                }

                "/api/manga" -> {
                    requireMethod(exchange, method, GET)
                    sendManga(exchange)
                }

                // --- T70: downloads (upstream DownloadService parity) -------------------
                DOWNLOADS_PATH -> when (method) {
                    GET -> Http.sendSerializable(exchange, 200, runBlocking { api.downloads() })
                    POST -> {
                        val request = decodeDownloadEnqueueRequest(Http.readJsonBody(exchange))
                        Http.sendSerializable(exchange, 200, runBlocking { api.enqueueDownload(request) })
                    }

                    else -> methodNotAllowed(exchange, "GET, POST")
                }

                DOWNLOAD_ACTIONS_PATH -> {
                    requireMethod(exchange, method, POST)
                    val request = decodeDownloadActionRequest(Http.readJsonBody(exchange))
                    Http.sendSerializable(exchange, 200, runBlocking { api.downloadAction(request) })
                }

                DOWNLOAD_STATUS_PATH -> {
                    requireMethod(exchange, method, GET)
                    val params = Http.queryParams(exchange.requestURI)
                    val source = params.requireParam("source", "源 id（GET /api/sources 的 id）")
                    val manga = params.requireParam("manga", "作品 URL（GET /api/manga 的 manga.url）")
                    Http.sendSerializable(exchange, 200, runBlocking { api.downloadStatus(source, manga) })
                }

                // --- T71: global search across every installed source ----------------------
                GLOBAL_SEARCH_PATH -> {
                    requireMethod(exchange, method, GET)
                    val params = Http.queryParams(exchange.requestURI)
                    val query = params.requireParam("q", "搜索关键词")
                    Http.sendSerializable(
                        exchange,
                        200,
                        runBlocking { api.globalSearch(query, pageParam(exchange)) },
                    )
                }

                "/api/reader/pages" -> {
                    requireMethod(exchange, method, GET)
                    sendReaderPages(exchange)
                }

                // T55: the reader writes its position here; GET is a 405 (the read side is
                // `/api/reader/pages` + `/api/manga`), so a wrong-method call is visible.
                "/api/reader/progress" -> {
                    requireMethod(exchange, method, PUT)
                    val request = decodeReaderProgressRequest(Http.readJsonBody(exchange))
                    Http.sendSerializable(exchange, 200, runBlocking { api.saveReaderProgress(request) })
                }

                // T79: the reader's per-work mode (`mangas.viewer`); the read side is the
                // `viewer` field of `/api/reader/pages`.
                "/api/reader/mode" -> {
                    requireMethod(exchange, method, PUT)
                    val request = decodeReaderModeRequest(Http.readJsonBody(exchange))
                    Http.sendSerializable(exchange, 200, runBlocking { api.saveReaderMode(request) })
                }

                // --- T57: history -------------------------------------------------------
                HISTORY_PATH -> when (method) {
                    GET -> Http.sendSerializable(
                        exchange,
                        200,
                        runBlocking { seams.history(pageParam(exchange), pageSizeParam(exchange)) },
                    )

                    DELETE -> Http.sendSerializable(
                        exchange,
                        200,
                        runBlocking { seams.clearHistory() },
                    )

                    else -> methodNotAllowed(exchange, "GET, DELETE")
                }

                // --- T57: updates -------------------------------------------------------
                UPDATES_PATH -> {
                    requireMethod(exchange, method, GET)
                    Http.sendSerializable(
                        exchange,
                        200,
                        runBlocking { seams.updates(pageParam(exchange), pageSizeParam(exchange)) },
                    )
                }

                UPDATES_CHECK_PATH -> {
                    requireMethod(exchange, method, POST)
                    // No request body: the check has no parameters (matches the seam).
                    Http.sendSerializable(exchange, 200, runBlocking { seams.checkUpdates() })
                }

                UPDATE_ERRORS_PATH -> when (method) {
                    GET -> Http.sendSerializable(
                        exchange,
                        200,
                        runBlocking { seams.updateErrors(pageParam(exchange), pageSizeParam(exchange)) },
                    )

                    DELETE -> Http.sendSerializable(
                        exchange,
                        200,
                        runBlocking { seams.clearUpdateErrors() },
                    )

                    else -> methodNotAllowed(exchange, "GET, DELETE")
                }

                // --- T57: categories / sort tags ----------------------------------------
                CATEGORIES_PATH -> when (method) {
                    GET -> Http.sendSerializable(exchange, 200, runBlocking { seams.categories() })
                    POST -> {
                        val request = decodeWireBody(
                            Http.readJsonBody(exchange),
                            "分类",
                            WireCategoryCreateRequest.serializer(),
                        )
                        Http.sendSerializable(
                            exchange,
                            200,
                            runBlocking { seams.createCategory(request) },
                        )
                    }

                    else -> methodNotAllowed(exchange, "GET, POST")
                }

                SORT_TAGS_PATH -> when (method) {
                    GET -> Http.sendSerializable(exchange, 200, runBlocking { seams.sortTags() })
                    POST -> {
                        val request = decodeWireBody(
                            Http.readJsonBody(exchange),
                            "排序标签",
                            WireSortTagCreateRequest.serializer(),
                        )
                        Http.sendSerializable(
                            exchange,
                            200,
                            runBlocking { seams.createSortTag(request) },
                        )
                    }

                    else -> methodNotAllowed(exchange, "GET, POST")
                }

                // --- T57: statistics / settings / storage --------------------------------
                STATISTICS_PATH -> {
                    requireMethod(exchange, method, GET)
                    Http.sendSerializable(exchange, 200, runBlocking { seams.statistics() })
                }

                LOCAL_SOURCE_PATH -> {
                    requireMethod(exchange, method, GET)
                    Http.sendSerializable(exchange, 200, runBlocking { api.localSource() })
                }
                SETTINGS_PATH -> when (method) {
                    GET -> Http.sendSerializable(exchange, 200, runBlocking { seams.settings() })
                    PUT -> {
                        val request = decodeSettingsUpdate(Http.readJsonBody(exchange))
                        Http.sendSerializable(
                            exchange,
                            200,
                            runBlocking { seams.updateSettings(request) },
                        )
                    }

                    else -> methodNotAllowed(exchange, "GET, PUT")
                }

                STORAGE_USAGE_PATH -> {
                    requireMethod(exchange, method, GET)
                    Http.sendSerializable(exchange, 200, runBlocking { seams.storageUsage() })
                }

                // --- T57: backup ---------------------------------------------------------
                BACKUP_EXPORT_PATH -> {
                    requireMethod(exchange, method, POST)
                    val request = decodeWireBody(
                        Http.readJsonBody(exchange),
                        "备份导出",
                        WireBackupExportRequest.serializer(),
                    )
                    Http.sendSerializable(exchange, 200, runBlocking { seams.exportBackup(request) })
                }

                BACKUP_IMPORT_PATH -> {
                    requireMethod(exchange, method, POST)
                    val request = decodeWireBody(
                        Http.readJsonBody(exchange),
                        "备份导入",
                        WireBackupImportRequest.serializer(),
                    )
                    Http.sendSerializable(exchange, 200, runBlocking { seams.importBackup(request) })
                }

                // --- T57: extensions ------------------------------------------------------
                EXTENSIONS_PATH -> {
                    requireMethod(exchange, method, GET)
                    Http.sendSerializable(exchange, 200, runBlocking { seams.extensions() })
                }

                "/img/page" -> {
                    requireMethod(exchange, method, GET)
                    sendPageImage(exchange)
                }

                "/img/cover" -> {
                    requireMethod(exchange, method, GET)
                    sendCoverImage(exchange)
                }

                else -> throw HttpError(404, "not_found", "未知端点：$method $path")
            }
        } catch (e: HttpError) {
            respondError(exchange, e.status, e.code, e.message)
        } catch (t: Throwable) {
            val mapped = classify(t)
            // stdout is the handshake channel only; failures go to stderr like the engine's own
            // JvmLog output (same stream, so the Electron shell can capture one log file).
            System.err.println(
                "shiori-engine: $method $path 失败：${t::class.java.simpleName}: ${t.message}",
            )
            if (mapped.status >= 500) t.printStackTrace(System.err)
            respondError(exchange, mapped.status, mapped.code, mapped.message)
        } finally {
            runCatching { exchange.close() }
        }
    }

    private fun sendHealth(exchange: HttpExchange) {
        Http.sendJson(
            exchange,
            200,
            buildJsonObject {
                put("status", "ok")
                put("service", "shiori-engine")
                put("apiVersion", API_VERSION)
                put("version", ShioriAppInfo.VERSION)
                put("pid", ProcessHandle.current().pid())
            },
        )
    }

    /** `GET /api/sources` — the catalogue seam, plus one audit line in stderr (T52). */
    private fun sendSources(exchange: HttpExchange) {
        val response = runBlocking { api.sources() }
        logSourceInventoryOnce(response.sources.size)
        Http.sendSerializable(exchange, 200, response)
    }

    /**
     * Source-scoped resources (T52/T53):
     *
     *  - `GET /api/sources/{id}` → [WireSourceDetail] (extension metadata for the details panel);
     *  - `GET /api/sources/{id}/preferences` → the extension's settings screen (the "配置界面");
     *  - `GET /api/sources/{id}/filters` → the source's filter tree (T50 seam);
     *  - `GET /api/sources/{id}/browse?order=popular|latest&page=N` → one catalogue page
     *    (`order` defaults to `popular`, so the T52 request shape stays valid);
     *  - `GET /api/sources/{id}/search?q=…&page=N` → one `getSearchManga` page.
     *
     * Path shape is checked strictly: an unknown action is a 404 with the supported list, not a
     * silent fallback to the detail response (a UI typo must be visible).
     */
    private fun handleSourceResource(exchange: HttpExchange, path: String) {
        val segments = path.removePrefix(SOURCES_PREFIX).split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty() || segments.size > 2) {
            throw HttpError(404, "not_found", "未知的源资源：$path（支持 $SOURCE_ACTIONS_HINT）")
        }
        val sourceId = URLDecoder.decode(segments[0], UTF_8)
        when (segments.getOrNull(1)) {
            null -> Http.sendSerializable(exchange, 200, runBlocking { api.sourceDetail(sourceId) })
            "filters" ->
                Http.sendSerializable(exchange, 200, runBlocking { api.sourceFilters(sourceId) })

            "preferences" ->
                Http.sendSerializable(exchange, 200, runBlocking { api.sourcePreferences(sourceId) })

            "browse" -> {
                val order = browseOrderParam(exchange)
                val page = pageParam(exchange)
                Http.sendSerializable(
                    exchange,
                    200,
                    runBlocking { api.sourceBrowse(sourceId, order, page) },
                )
            }

            "search" -> {
                val query = Http.queryParams(exchange.requestURI)
                    .requireParam("q", "搜索关键词（不能为空；空关键词请用 /browse 翻页）")
                val page = pageParam(exchange)
                Http.sendSerializable(
                    exchange,
                    200,
                    runBlocking { api.sourceSearch(sourceId, query, page) },
                )
            }

            else ->
                throw HttpError(404, "not_found", "未知的源资源：$path（支持 $SOURCE_ACTIONS_HINT）")
        }
    }

    /**
     * `page`: 1-based, missing = 1. Non-integer and `< 1` are a 400 `bad_parameter`; a page past
     * the source's last one is *not* an error — the source answers empty and the response says
     * `hasNextPage=false` (T53 §2).
     */
    private fun pageParam(exchange: HttpExchange): Int {
        val raw = Http.queryParams(exchange.requestURI)["page"]?.takeIf { it.isNotBlank() } ?: return 1
        val page = raw.toIntOrNull()
            ?: throw HttpError(400, "bad_parameter", "page 需要整数，收到：$raw")
        if (page < 1) throw HttpError(400, "bad_parameter", "page 从 1 开始，收到：$page")
        return page
    }

    /** `order`: `popular` (default) or `latest`, case-insensitive; anything else is a 400. */
    private fun browseOrderParam(exchange: HttpExchange): BrowseOrder {
        val raw = Http.queryParams(exchange.requestURI)["order"]?.takeIf { it.isNotBlank() }
            ?: return BrowseOrder.POPULAR
        return when (raw.lowercase()) {
            "popular" -> BrowseOrder.POPULAR
            "latest" -> BrowseOrder.LATEST
            else -> throw HttpError(400, "bad_parameter", "order 只接受 popular 或 latest，收到：$raw")
        }
    }

    /**
     * T52 evidence line: how many sources the *real* host reported, how many extension jars
     * failed, and how many duplicate versions the loader skipped.
     *
     * Written to stderr (never stdout — that channel is the handshake only). The numbers come
     * from the same request the window uses, so "36 sources in the UI" and "36 sources in the
     * log" cannot drift apart. Failure details follow on their own lines, once.
     */
    private fun logSourceInventoryOnce(availableSources: Int) {
        if (!sourceInventoryLogged.compareAndSet(false, true)) return
        val catalogueDiagnostics = (engine.catalogue as? CatalogueDiagnostics)?.diagnostics
        val hostDiagnostics = engine.host as? HostDiagnostics
        val failures = catalogueDiagnostics?.failures?.size ?: hostDiagnostics?.loadFailures()?.size ?: 0
        val duplicates = catalogueDiagnostics?.duplicates?.size ?: hostDiagnostics?.loadDuplicates()?.size ?: 0
        val filterFailures =
            catalogueDiagnostics?.filterFailures?.size ?: hostDiagnostics?.filterFailures()?.size ?: 0
        System.err.println(
            "shiori-engine: 源清单 sources=$availableSources failures=$failures " +
                "duplicates=$duplicates filterFailures=$filterFailures " +
                "host=${engine.host::class.simpleName}" +
                (catalogueDiagnostics?.extensionDirectory?.let { " extensionDir=$it" } ?: ""),
        )
        catalogueDiagnostics?.failures?.forEach { System.err.println("shiori-engine: 扩展加载失败：$it") }
    }

    private fun sendManga(exchange: HttpExchange) {
        val params = Http.queryParams(exchange.requestURI)
        val sourceId = params.requireParam("source", "源 id（与 GET /api/sources 返回的 id 相同）")
        val url = params.requireParam("url", "漫画详情页 URL（GET /api/library 返回的 url）")
        Http.sendSerializable(exchange, 200, runBlocking { api.manga(sourceId, url) })
    }

    /**
     * T53: `source` is optional here — when omitted the engine resolves it from the shelf entry
     * with the same `manga` URL (see [EngineApi.readerPages]). The path shape
     * `?manga=&chapter=` from the task contract therefore works for shelf manga, and a manga the
     * engine cannot resolve is a 404 `manga_not_found` telling the caller to pass `source`.
     */
    private fun sendReaderPages(exchange: HttpExchange) {
        val params = Http.queryParams(exchange.requestURI)
        val sourceId = params["source"]?.takeIf { it.isNotBlank() }
        val mangaUrl = params.requireParam("manga", "漫画详情页 URL")
        val chapterUrl = params.requireParam("chapter", "章节 URL（GET /api/manga 返回的 chapters[].url）")
        Http.sendSerializable(
            exchange,
            200,
            runBlocking { api.readerPages(sourceId, mangaUrl, chapterUrl) },
        )
    }

    /**
     * `DELETE /api/library/{key}` (T53). [key] is the percent-decoded path remainder, i.e.
     * `<sourceId>/<url>`; splitting/validation lives in the API layer so the JSON error shape is
     * identical to every other endpoint.
     */
    private fun sendRemoveLibrary(exchange: HttpExchange, key: String) {
        if (key.isBlank()) {
            throw HttpError(400, "missing_parameter", "缺少书架条目 key（DELETE /api/library/{key}）")
        }
        Http.sendSerializable(exchange, 200, runBlocking { api.removeFromLibrary(key) })
    }

    /**
     * `/api/library/{key}` plus the T57 suffix form `/api/library/{key}/categories`.
     *
     * Why one prefix handles both: the key is `<sourceId>/<url>` and manga URLs contain slashes,
     * so after percent-decoding the remainder is multi-segment. The **method** removes the
     * ambiguity — only DELETE addresses the key itself, only GET/POST address its categories.
     * A key whose URL really ends in `/categories` can therefore still be removed and is not
     * re-interpreted (documented in T57 §2.2).
     */
    private fun handleLibraryItem(exchange: HttpExchange, method: String, path: String) {
        val remainder = path.removePrefix(LIBRARY_ITEM_PREFIX)
        val categoriesSuffix = "/categories"
        val isCategoriesPath = remainder.endsWith(categoriesSuffix)
        when {
            method == DELETE -> sendRemoveLibrary(exchange, remainder)

            method == GET && isCategoriesPath -> {
                val key = remainder.removeSuffix(categoriesSuffix).removeSuffix("/")
                if (key.isBlank()) {
                    throw HttpError(400, "missing_parameter", "缺少书架条目 key（GET /api/library/{key}/categories）")
                }
                Http.sendSerializable(exchange, 200, runBlocking { seams.libraryCategories(key) })
            }

            method == POST && isCategoriesPath -> {
                val key = remainder.removeSuffix(categoriesSuffix).removeSuffix("/")
                if (key.isBlank()) {
                    throw HttpError(400, "missing_parameter", "缺少书架条目 key（POST /api/library/{key}/categories）")
                }
                val request = decodeWireBody(
                    Http.readJsonBody(exchange),
                    "分类归属",
                    WireLibraryCategoriesUpdateRequest.serializer(),
                )
                Http.sendSerializable(
                    exchange,
                    200,
                    runBlocking { seams.updateLibraryCategories(key, request) },
                )
            }

            else -> methodNotAllowed(exchange, DELETE)
        }
    }

    /** `DELETE /api/history/{id}` — [path] still carries the prefix. */
    private fun handleHistoryItem(exchange: HttpExchange, method: String, path: String) {
        requireMethod(exchange, method, DELETE)
        val id = idOf(path.removePrefix(HISTORY_ITEM_PREFIX), "历史记录 id")
        Http.sendSerializable(exchange, 200, runBlocking { seams.deleteHistory(id) })
    }

    /** `DELETE /api/updates/errors/{id}`. */
    private fun handleUpdateErrorItem(exchange: HttpExchange, method: String, path: String) {
        requireMethod(exchange, method, DELETE)
        val id = idOf(path.removePrefix(UPDATE_ERROR_ITEM_PREFIX), "更新失败记录 errorId")
        Http.sendSerializable(exchange, 200, runBlocking { seams.deleteUpdateError(id) })
    }

    /** `PATCH|DELETE /api/categories/{id}`; `?deleteManga=true` is the delete-and-remove variant. */
    private fun handleCategoryItem(exchange: HttpExchange, method: String, path: String) {
        val id = idOf(path.removePrefix(CATEGORY_ITEM_PREFIX), "分类 id")
        when (method) {
            PATCH -> {
                val request = decodeWireBody(
                    Http.readJsonBody(exchange),
                    "分类改名",
                    WireCategoryRenameRequest.serializer(),
                )
                Http.sendSerializable(
                    exchange,
                    200,
                    runBlocking { seams.renameCategory(id, request) },
                )
            }

            DELETE -> {
                val deleteManga = boolParam(exchange, "deleteManga", default = false)
                Http.sendSerializable(
                    exchange,
                    200,
                    runBlocking { seams.deleteCategory(id, deleteManga) },
                )
            }

            else -> methodNotAllowed(exchange, "PATCH, DELETE")
        }
    }

    /**
     * `PATCH|DELETE /api/sort-tags/{name}`.
     *
     * The tag name is the whole (percent-decoded) remainder, not one segment: a user-defined tag
     * may contain `/`, and `encodeURIComponent` makes the whole name one path segment on the wire.
     */
    private fun handleSortTagItem(exchange: HttpExchange, method: String, path: String) {
        val name = path.removePrefix(SORT_TAG_ITEM_PREFIX)
        if (name.isBlank()) {
            throw HttpError(400, "missing_parameter", "缺少排序标签名（PATCH/DELETE /api/sort-tags/{name}）")
        }
        when (method) {
            PATCH -> {
                val request = decodeWireBody(
                    Http.readJsonBody(exchange),
                    "排序标签移动",
                    WireSortTagMoveRequest.serializer(),
                )
                Http.sendSerializable(
                    exchange,
                    200,
                    runBlocking { seams.moveSortTag(name, request) },
                )
            }

            DELETE -> Http.sendSerializable(exchange, 200, runBlocking { seams.deleteSortTag(name) })
            else -> methodNotAllowed(exchange, "PATCH, DELETE")
        }
    }

    /**
     * `GET|PUT /api/extensions/preferences`.
     *
     * GET takes `?source=<id>` (same rule as every source-scoped read); PUT takes the source id,
     * key and value in the JSON body so a long value does not have to fit a query string.
     */
    private fun handleExtensionPreferences(exchange: HttpExchange, method: String) {
        when (method) {
            GET -> {
                val sourceId = Http.queryParams(exchange.requestURI)
                    .requireParam("source", "源 id（与 GET /api/sources 的 id 相同）")
                Http.sendSerializable(
                    exchange,
                    200,
                    runBlocking { seams.extensionPreferences(sourceId) },
                )
            }

            PUT -> {
                val request = decodeWireBody(
                    Http.readJsonBody(exchange),
                    "扩展偏好",
                    WireExtensionPreferenceUpdateRequest.serializer(),
                )
                Http.sendSerializable(
                    exchange,
                    200,
                    runBlocking { seams.setExtensionPreference(request) },
                )
            }

            else -> methodNotAllowed(exchange, "GET, PUT")
        }
    }

    /** `DELETE /api/extensions/{packageName}` — the package name is the decoded remainder. */
    private fun handleExtensionItem(exchange: HttpExchange, method: String, path: String) {
        requireMethod(exchange, method, DELETE)
        val packageName = path.removePrefix(EXTENSIONS_PREFIX)
        if (packageName.isBlank()) {
            throw HttpError(400, "missing_parameter", "缺少扩展包名（DELETE /api/extensions/{packageName}）")
        }
        Http.sendSerializable(exchange, 200, runBlocking { seams.uninstallExtension(packageName) })
    }

    private fun idOf(raw: String, description: String): Long = raw.toLongOrNull()
        ?: throw HttpError(400, "bad_parameter", "$description 需要整数，收到：$raw")

    /**
     * `pageSize` for the locally stored lists (history/updates/errors): 1..[EngineApi.MAX_PAGE_ITEMS],
     * default [DEFAULT_PAGE_SIZE]. Unlike a source page, a local list is random access, so this is
     * a real page size; an out-of-range value is a client bug (400 `bad_parameter`).
     */
    private fun pageSizeParam(exchange: HttpExchange): Int {
        val raw = Http.queryParams(exchange.requestURI)["pageSize"]?.takeIf { it.isNotBlank() }
            ?: return DEFAULT_PAGE_SIZE
        val size = raw.toIntOrNull()
            ?: throw HttpError(400, "bad_parameter", "pageSize 需要整数，收到：$raw")
        if (size < 1) throw HttpError(400, "bad_parameter", "pageSize 从 1 开始，收到：$size")
        if (size > EngineApi.MAX_PAGE_ITEMS) {
            throw HttpError(
                400,
                "bad_parameter",
                "pageSize 上限 ${EngineApi.MAX_PAGE_ITEMS}，收到：$size",
            )
        }
        return size
    }

    /** `true`/`false` (also `1`/`0`, `yes`/`no`); anything else is a 400 `bad_parameter`. */
    private fun boolParam(exchange: HttpExchange, name: String, default: Boolean): Boolean {
        val raw = Http.queryParams(exchange.requestURI)[name]?.takeIf { it.isNotBlank() }
            ?: return default
        return when (raw.lowercase()) {
            "true", "1", "yes" -> true
            "false", "0", "no" -> false
            else -> throw HttpError(400, "bad_parameter", "$name 只接受 true/false，收到：$raw")
        }
    }

    private fun sendPageImage(exchange: HttpExchange) {
        val params = Http.queryParams(exchange.requestURI)
        // The value is the reader page URL that /api/reader/pages embedded in `url=`, not the
        // /img/page path itself.
        val url = params.requireParam("url", "页 URL（/api/reader/pages 返回的 pages[].url 中 url 参数的值）")
        val source = params["source"]?.takeIf { it.isNotBlank() }
        sendImage(exchange, runBlocking { images.page(url, source) })
    }

    private fun sendCoverImage(exchange: HttpExchange) {
        val params = Http.queryParams(exchange.requestURI)
        val sourceId = params.requireParam("source", "源 id")
        val url = params.requireParam("url", "封面 URL（GET /api/library 返回的 thumbnailUrl）")
        sendImage(exchange, runBlocking { images.cover(sourceId, url) })
    }

    private fun sendImage(exchange: HttpExchange, image: ImageBytes) {
        val etag = ImageProbe.etag(image.bytes)
        if (ImageProbe.matchesIfNoneMatch(exchange.requestHeaders.getFirst("If-None-Match"), etag)) {
            Http.sendNotModified(exchange, etag)
            return
        }
        Http.sendBytes(exchange, 200, image.bytes, image.contentType, etag)
    }

    // --- auth / errors -----------------------------------------------------------------

    /**
     * Bearer header first. The image endpoints also accept `?token=` because an `<img src>`
     * request cannot carry headers; the query token is *not* accepted on the JSON API (where
     * `fetch` can set one).
     */
    private fun isAuthorized(exchange: HttpExchange, path: String): Boolean {
        val bearer = bearerOf(exchange.requestHeaders.getFirst(AUTHORIZATION))
        if (bearer != null && secureEquals(bearer, token)) return true
        if (path.startsWith("/img/")) {
            val queryToken = runCatching { Http.queryParams(exchange.requestURI)["token"] }.getOrNull()
            if (queryToken != null && secureEquals(queryToken, token)) return true
        }
        return false
    }

    private fun bearerOf(header: String?): String? {
        val value = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (!value.startsWith("Bearer ", ignoreCase = true)) return null
        return value.substring("Bearer ".length).trim().takeIf { it.isNotEmpty() }
    }

    private fun secureEquals(presented: String, expected: String): Boolean = MessageDigest.isEqual(
        presented.toByteArray(Charsets.UTF_8),
        expected.toByteArray(Charsets.UTF_8),
    )

    private fun requireMethod(exchange: HttpExchange, actual: String, expected: String) {
        if (actual != expected) methodNotAllowed(exchange, expected)
    }

    private fun methodNotAllowed(exchange: HttpExchange, allow: String): Nothing {
        exchange.responseHeaders.set("Allow", allow)
        throw HttpError(405, "method_not_allowed", "该端点只接受 $allow，收到：${exchange.requestMethod}")
    }

    private fun respondError(exchange: HttpExchange, status: Int, code: String, message: String) {
        // Headers may already be on the wire if the failure happened while writing the body; in
        // that case there is nothing left to send and the connection just closes.
        runCatching { Http.sendError(exchange, status, code, message) }
    }

    /** Engine/seam failures → protocol errors. Codes are stable; messages are display text. */
    private fun classify(t: Throwable): HttpError = when (t) {
        is HttpError -> t
        is CatalogueException -> HttpError(502, "catalogue_error", t.message ?: "源目录请求失败")
        is ChapterOfflineException -> HttpError(503, "chapter_offline", t.message ?: "章节离线且未下载")
        is SourceHostException -> HttpError(502, "host_error", t.message ?: "扩展宿主请求失败")
        is IllegalArgumentException -> HttpError(400, "bad_request", t.message ?: "请求参数无效")
        is IOException -> HttpError(500, "io_error", t.message ?: "读取数据失败")
        else -> HttpError(500, "internal_error", t.message ?: t::class.java.simpleName)
    }

    companion object {
        /** Bumped when the wire protocol changes incompatibly; also in the handshake line. */
        const val API_VERSION: Int = 1

        const val HANDSHAKE_TYPE: String = "shiori-engine-ready"

        private const val LOOPBACK = "127.0.0.1"
        private const val HEALTH_PATH = "/health"
        private const val SOURCES_PATH = "/api/sources"
        private const val SOURCES_PREFIX = "$SOURCES_PATH/"
        /** T53: the key carries `/`, so the DELETE route is a prefix match before the flat table. */
        private const val LIBRARY_ITEM_PREFIX = "/api/library/"

        // --- T72 batch actions --------------------------------------------------------------
        private const val LIBRARY_ACTIONS_PATH = "/api/library/actions"

        // --- T70 downloads ------------------------------------------------------------------
        private const val DOWNLOADS_PATH = "/api/downloads"
        private const val DOWNLOAD_ACTIONS_PATH = "/api/downloads/actions"
        private const val DOWNLOAD_STATUS_PATH = "/api/downloads/status"

        // --- T71 global search --------------------------------------------------------------
        private const val GLOBAL_SEARCH_PATH = "/api/search"

        // --- T57 paths ---------------------------------------------------------------------
        private const val HISTORY_PATH = "/api/history"
        private const val HISTORY_ITEM_PREFIX = "$HISTORY_PATH/"
        private const val UPDATES_PATH = "/api/updates"
        private const val UPDATES_CHECK_PATH = "/api/updates/check"
        private const val UPDATE_ERRORS_PATH = "/api/updates/errors"
        private const val UPDATE_ERROR_ITEM_PREFIX = "$UPDATE_ERRORS_PATH/"
        private const val CATEGORIES_PATH = "/api/categories"
        private const val CATEGORY_ITEM_PREFIX = "$CATEGORIES_PATH/"
        private const val SORT_TAGS_PATH = "/api/sort-tags"
        private const val SORT_TAG_ITEM_PREFIX = "$SORT_TAGS_PATH/"
        private const val STATISTICS_PATH = "/api/statistics"
        private const val LOCAL_SOURCE_PATH = "/api/local-source"
        private const val SETTINGS_PATH = "/api/settings"
        private const val STORAGE_USAGE_PATH = "/api/storage/usage"
        private const val BACKUP_EXPORT_PATH = "/api/backup/export"
        private const val BACKUP_IMPORT_PATH = "/api/backup/import"
        private const val EXTENSIONS_PATH = "/api/extensions"
        private const val EXTENSIONS_PREFIX = "$EXTENSIONS_PATH/"
        private const val EXTENSIONS_INSTALL_PATH = "/api/extensions/install"
        private const val EXTENSIONS_REPOSITORY_PATH = "/api/extensions/repository"
        private const val EXTENSIONS_REPOSITORY_INSTALL_PATH = "/api/extensions/repository/install"
        private const val EXTENSIONS_PREFERENCES_PATH = "/api/extensions/preferences"
        private const val EXTENSIONS_REPOSITORIES_PATH = "/api/extensions/repositories"
        private const val EXTENSIONS_REPOSITORIES_CATALOG_PATH = "/api/extensions/repositories/extensions"

        /**
         * T57: default page size of a locally stored list (history/updates/errors). A source page
         * keeps its extension-decided size (T53 §2); these lists are random access, so the engine
         * slices them and accepts `pageSize` 1..[EngineApi.MAX_PAGE_ITEMS].
         */
        const val DEFAULT_PAGE_SIZE: Int = 50

        private const val SOURCE_ACTIONS_HINT =
            "/api/sources/{id}、/preferences、/filters、/browse?order=popular|latest&page=N、" +
                "/search?q=…&page=N"
        private const val AUTHORIZATION = "Authorization"
        private const val STOP_DELAY_SECONDS = 1
        private const val GET = "GET"
        private const val POST = "POST"
        private const val PUT = "PUT"
        private const val PATCH = "PATCH"
        private const val DELETE = "DELETE"
        private const val OPTIONS = "OPTIONS"

        /**
         * Builds the object graph and starts listening. `--port 0` is the normal case: the bind
         * happens inside [HttpServer.create] and [EngineServer.port] already reports the real port
         * by the time this returns.
         *
         * T52 host modes:
         *  - `fixture` injects [FixtureSourceHost]; the graph is fully offline (no child JVM);
         *  - `native` (default) resolves the host-dist runtime **before** the graph is built and
         *    publishes it for `RemoteSourceHost`. Resolution failures therefore happen before any
         *    database file is opened, and they never degrade to the fixture.
         */
        fun start(options: EngineServerOptions): EngineServer {
            val host = when (options.host) {
                HostMode.FIXTURE -> {
                    System.err.println("shiori-engine: 扩展宿主模式 fixture（内置离线夹具，不启动子 JVM）")
                    FixtureSourceHost()
                }

                HostMode.NATIVE -> {
                    val resolved = HostRuntime.prepare()
                    System.err.println(
                        "shiori-engine: 扩展宿主模式 native（RemoteSourceHost 子 JVM）" +
                            " hostDist=${resolved.directory} origin=${resolved.origin.label}",
                    )
                    // null → ShioriEngine builds the production RemoteSourceHost, which reads the
                    // `shiori.hostDist` property published above (T43 §8.3).
                    null
                }
            }
            val dataDir = options.dataDir?.let { Paths.get(it) } ?: DataLocator.ensureDataDir()
            // An injected host never spawns the child JVM and touches no network while the graph
            // is built (T43 §8.3).
            val engine = ShioriEngine.start(dataDir = dataDir, host = host)
            return try {
                create(engine, options.token, options.port).also { it.start() }
            } catch (t: Throwable) {
                runCatching { engine.close() }
                throw t
            }
        }

        /** Creates (but does not start) the server around an already built engine. */
        fun create(engine: ShioriEngine, token: String, port: Int = 0): EngineServer {
            require(token.isNotBlank()) { "token 不能为空" }
            require(port in 0..65535) { "port 必须在 0..65535：$port" }
            val http = HttpServer.create(
                InetSocketAddress(InetAddress.getByName(LOOPBACK), port),
                0,
            )
            val executor = Executors.newVirtualThreadPerTaskExecutor()
            http.executor = executor
            val server = EngineServer(engine, token, http, executor)
            http.createContext("/") { exchange -> server.handle(exchange) }
            return server
        }
    }
}

/** Required query parameter or a 400 `missing_parameter` with a hint of what to pass. */
internal fun Map<String, String>.requireParam(name: String, description: String): String =
    this[name]?.takeIf { it.isNotBlank() }
        ?: throw HttpError(400, "missing_parameter", "缺少 $name 参数（$description）")
