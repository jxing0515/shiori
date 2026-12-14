package app.shiori.engine.server

import app.shiori.desktop.ShioriEngine
import app.shiori.desktop.source.SourceKeys
import app.shiori.ui.data.BackupFailure
import app.shiori.ui.data.BackupMode
import app.shiori.ui.data.BackupResult
import app.shiori.ui.model.CategoryMutation
import app.shiori.ui.model.LibraryDisplayMode
import app.shiori.ui.model.LibrarySort
import app.shiori.ui.model.LibrarySortType
import app.shiori.ui.model.SortTagMutation
import app.shiori.ui.reader.ReaderColorFilterMode
import app.shiori.ui.reader.ReaderDisplayMode
import app.shiori.ui.reader.ReaderImageScale
import app.shiori.ui.reader.ReaderPageLayout
import app.shiori.ui.reader.ReaderTheme
import app.shiori.ui.reader.ReaderWebtoonScale
import app.shiori.ui.settings.SettingsKeys
import app.shiori.ui.settings.TapZoneMode
import app.shiori.ui.settings.ThemeMode
import app.shiori.ui.settings.ThemePreset
import app.shiori.desktop.settings.ScheduledUpdateSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** T72: upper bound of one batch action; a client sending more is almost certainly a bug. */
private const val MAX_BATCH_KEYS = 500

/**
 * T57: the management seams' business logic — everything the reading loop (T53/T55) left out.
 *
 * Split from [EngineApi] by domain, not by accident: [EngineApi] owns browse/search/detail/
 * reader/library and stays at one screen of code per endpoint; this class owns the nine remaining
 * seams (history, updates, categories, sort tags, statistics, settings, storage, backup,
 * extensions) so neither file becomes a 1500-line dumping ground. Both are deliberately thin:
 * HTTP, auth, routing and the error envelope stay in [EngineServer].
 *
 * Rules this class holds itself to (same as T53):
 *  - it calls the **same engine seams the Compose app calls** — no second database, no parallel
 *    state, no invented storage;
 *  - every write returns a **read-back** value (`mangaCount`, `remaining`, refreshed settings), so
 *    a client that shows the response is showing what the engine actually stored;
 *  - "not found" is only returned when the engine can prove it locally (`history_not_found`,
 *    `category_not_found`, `sort_tag_not_found`, `manga_not_found` for a manga not on the shelf);
 *  - the local lists are paginated with the T53 vocabulary (1-based `page`, response `pageSize`,
 *    `hasNextPage`; past-the-end = 200 + empty + `hasNextPage=false`). Local lists *are* random
 *    access, so `pageSize` is a real page size here (default 50, hard cap 200), unlike a source
 *    page which the engine can only truncate.
 */
internal class EngineSeamsApi(private val engine: ShioriEngine) {

    // --- history ---------------------------------------------------------------------------

    suspend fun history(page: Int, pageSize: Int): WireHistoryResponse {
        engine.historyStore.refresh()
        val all = engine.historyStore.entries.value
        val slice = pageSlice(all, page, pageSize)
        return WireHistoryResponse(
            entries = slice.items.map { it.toWire() },
            page = page,
            pageSize = slice.items.size,
            total = all.size,
            hasNextPage = slice.hasNextPage,
        )
    }

    /**
     * `DELETE /api/history/{id}` — the id comes from `GET /api/history`.
     *
     * The delete follows the store's own semantics (`HistoryRepository.resetHistory`: it clears
     * `last_read`, the chapter's reading progress is untouched). The response's [remaining] is a
     * fresh read-back count, not `total - 1`.
     */
    suspend fun deleteHistory(id: Long): WireDeleteHistoryResponse {
        engine.historyStore.refresh()
        if (engine.historyStore.entries.value.none { it.id == id }) {
            throw HttpError(
                404,
                "history_not_found",
                "历史里没有这条记录：$id（id 取自 GET /api/history 的 entries[].id）",
            )
        }
        engine.historyStore.delete(listOf(id))
        return WireDeleteHistoryResponse(
            deleted = true,
            id = id,
            remaining = engine.historyStore.entries.value.size,
        )
    }

    /** `DELETE /api/history` — upstream `deleteAllHistory`; reading positions survive. */
    suspend fun clearHistory(): WireClearHistoryResponse {
        engine.historyStore.refresh()
        val removed = engine.historyStore.entries.value.size
        engine.historyStore.clearAll()
        return WireClearHistoryResponse(
            cleared = true,
            removed = removed,
            remaining = engine.historyStore.entries.value.size,
        )
    }

    // --- updates ---------------------------------------------------------------------------

    suspend fun updates(page: Int, pageSize: Int): WireUpdatesResponse {
        engine.updatesStore.refresh()
        val all = engine.updatesStore.entries.value
        val slice = pageSlice(all, page, pageSize)
        return WireUpdatesResponse(
            entries = slice.items.map { it.toWire() },
            page = page,
            pageSize = slice.items.size,
            total = all.size,
            hasNextPage = slice.hasNextPage,
        )
    }

    /**
     * `POST /api/updates/check` — the same single-flight runner the scheduled check uses
     * (T42's scheduler and this button join one pass instead of stacking).
     *
     * After the runner finishes, both dependent stores are refreshed, so a client that renders the
     * outcome and then calls `GET /api/updates` / `GET /api/updates/errors` sees the post-check
     * state without a second "refresh" call of its own.
     */
    suspend fun checkUpdates(): WireUpdateCheckResponse {
        val outcome = engine.updateRunner.checkLibrary()
        engine.updatesStore.refresh()
        engine.libraryUpdateErrorStore.refresh()
        return outcome.toWire()
    }

    suspend fun updateErrors(page: Int, pageSize: Int): WireUpdateErrorsResponse {
        engine.libraryUpdateErrorStore.refresh()
        val all = engine.libraryUpdateErrorStore.errors.value
        val slice = pageSlice(all, page, pageSize)
        return WireUpdateErrorsResponse(
            errors = slice.items.map { it.toWire() },
            page = page,
            pageSize = slice.items.size,
            total = all.size,
            hasNextPage = slice.hasNextPage,
        )
    }

    suspend fun deleteUpdateError(errorId: Long): WireDeleteUpdateErrorResponse {
        engine.libraryUpdateErrorStore.refresh()
        if (engine.libraryUpdateErrorStore.errors.value.none { it.errorId == errorId }) {
            throw HttpError(
                404,
                "update_error_not_found",
                "更新失败列表里没有这条记录：$errorId" +
                    "（errorId 取自 GET /api/updates/errors 的 errors[].errorId）",
            )
        }
        engine.libraryUpdateErrorStore.delete(listOf(errorId))
        return WireDeleteUpdateErrorResponse(
            deleted = true,
            errorId = errorId,
            remaining = engine.libraryUpdateErrorStore.errors.value.size,
        )
    }

    /** Dismiss every row at once (the runner re-creates rows for mangas that still fail). */
    suspend fun clearUpdateErrors(): WireClearUpdateErrorsResponse {
        engine.libraryUpdateErrorStore.refresh()
        val removed = engine.libraryUpdateErrorStore.errors.value.size
        engine.libraryUpdateErrorStore.clear()
        return WireClearUpdateErrorsResponse(
            cleared = true,
            removed = removed,
            remaining = engine.libraryUpdateErrorStore.errors.value.size,
        )
    }

    // --- categories ------------------------------------------------------------------------

    suspend fun categories(): WireCategoriesResponse {
        engine.categoryStore.refresh()
        val all = engine.categoryStore.categories.value
        return WireCategoriesResponse(categories = all.map { it.toWire() }, total = all.size)
    }

    /**
     * `POST /api/categories`. Duplicate names are a **409** (the screen shows "名字已存在"), an
     * empty name a 400; both are the store's own rules (`CategoryMutation`), not re-implemented
     * here.
     */
    suspend fun createCategory(request: WireCategoryCreateRequest): WireCategoryCreateResponse {
        val name = request.name.trim()
        if (name.isEmpty()) {
            throw HttpError(400, "bad_parameter", "name 不能为空（分类名会自动去掉首尾空白）")
        }
        when (val mutation = engine.categoryStore.create(name)) {
            CategoryMutation.Success -> Unit
            CategoryMutation.DuplicateName ->
                throw HttpError(409, "category_duplicate_name", "分类名已存在：$name（不区分大小写）")

            CategoryMutation.InvalidName -> throw HttpError(400, "bad_parameter", "name 不能为空")
            is CategoryMutation.Failed -> throw HttpError(500, "category_error", mutation.message)
        }
        engine.categoryStore.refresh()
        val created = engine.categoryStore.categories.value.firstOrNull { it.name == name }
            ?: throw HttpError(500, "internal_error", "分类已创建但读不回来：$name")
        return WireCategoryCreateResponse(created = true, category = created.toWire())
    }

    suspend fun renameCategory(id: Long, request: WireCategoryRenameRequest): WireCategoryRenameResponse {
        engine.categoryStore.refresh()
        val current = requireCategory(id)
        if (current.isSystem) {
            throw HttpError(
                400,
                "bad_parameter",
                "默认分类不能重命名（id=${current.id}，${current.name}）",
            )
        }
        val name = request.name.trim()
        if (name.isEmpty()) throw HttpError(400, "bad_parameter", "name 不能为空")
        when (val mutation = engine.categoryStore.rename(id, name)) {
            CategoryMutation.Success -> Unit
            CategoryMutation.DuplicateName ->
                throw HttpError(409, "category_duplicate_name", "分类名已存在：$name（不区分大小写）")

            CategoryMutation.InvalidName -> throw HttpError(400, "bad_parameter", "name 不能为空")
            is CategoryMutation.Failed -> throw HttpError(500, "category_error", mutation.message)
        }
        engine.categoryStore.refresh()
        val renamed = requireCategory(id)
        return WireCategoryRenameResponse(renamed = true, category = renamed.toWire())
    }

    /**
     * `DELETE /api/categories/{id}?deleteManga=true|false`.
     *
     * Default `false` = upstream `DeleteCategory`: the manga stay on the shelf and fall back to
     * the default category. `true` also clears `favorite` for every member (the confirmation
     * dialog the store's KDoc describes).
     */
    suspend fun deleteCategory(id: Long, deleteManga: Boolean): WireCategoryDeleteResponse {
        engine.categoryStore.refresh()
        val current = requireCategory(id)
        if (current.isSystem) {
            throw HttpError(400, "bad_parameter", "默认分类不能删除（id=${current.id}）")
        }
        when (val mutation = engine.categoryStore.delete(id, deleteManga)) {
            CategoryMutation.Success -> Unit
            is CategoryMutation.Failed -> throw HttpError(500, "category_error", mutation.message)
            else -> throw HttpError(500, "category_error", "删除分类失败：${mutation::class.simpleName}")
        }
        return WireCategoryDeleteResponse(deleted = true, id = id, deleteManga = deleteManga)
    }

    /**
     * `POST /api/library/actions` — one action over many shelf keys (upstream multi-select).
     *
     * Per-key failures are reported in `failures` and do not abort the rest of the batch; the
     * counters describe what actually happened, not what was requested.
     */
    suspend fun batchLibraryAction(request: WireLibraryBatchRequest): WireLibraryBatchResponse {
        val action = request.action.trim().lowercase()
        val supported = setOf("remove", "mark-read", "mark-unread", "category-add", "category-remove")
        if (action !in supported) {
            throw HttpError(
                400,
                "unknown_action",
                "未知操作：${request.action}（支持 ${supported.sorted().joinToString(" / ")}）",
            )
        }
        if (request.keys.isEmpty()) throw HttpError(400, "missing_parameter", "keys 不能为空")
        if (request.keys.size > MAX_BATCH_KEYS) {
            throw HttpError(400, "too_many_keys", "一次最多 ${MAX_BATCH_KEYS} 部作品，收到 ${request.keys.size}")
        }
        val categoryId = request.categoryId
        if (action.startsWith("category-")) {
            if (categoryId == null || categoryId <= 0L) {
                throw HttpError(400, "missing_parameter", "操作 $action 需要 categoryId")
            }
            engine.categoryStore.refresh()
            if (engine.categoryStore.categories.value.none { it.id == categoryId }) {
                throw HttpError(404, "category_not_found", "没有分类 $categoryId（id 取自 GET /api/categories）")
            }
        }

        var updated = 0
        var skipped = 0
        var chaptersChanged = 0
        val failures = mutableListOf<WireLibraryBatchFailure>()
        for (key in request.keys.distinct()) {
            try {
                val (sourceId, mangaUrl) = splitLibraryKey(key)
                when (action) {
                    "remove" -> {
                        if (!engine.libraryStore.contains(sourceId, mangaUrl)) {
                            skipped++
                        } else {
                            engine.libraryStore.remove(sourceId, mangaUrl)
                            updated++
                        }
                    }

                    "mark-read", "mark-unread" -> {
                        val manga = withContext(Dispatchers.IO) {
                            engine.data.mangaRepository.getMangaByUrlAndSourceId(mangaUrl, SourceKeys.of(sourceId))
                        }
                        if (manga == null) {
                            skipped++
                        } else {
                            val urls = withContext(Dispatchers.IO) {
                                engine.data.chapterRepository.getChapterByMangaId(manga.id).map { it.url }
                            }
                            if (urls.isEmpty()) {
                                skipped++
                            } else {
                                chaptersChanged += engine.mangaDetailStore.setChaptersRead(
                                    sourceId = sourceId,
                                    mangaUrl = mangaUrl,
                                    chapterUrls = urls,
                                    read = action == "mark-read",
                                )
                                updated++
                            }
                        }
                    }

                    else -> {
                        val mangaId = requireShelfMangaId(sourceId, mangaUrl)
                        val mutation = if (action == "category-add") {
                            engine.categoryStore.addToCategory(listOf(mangaId), categoryId!!)
                        } else {
                            engine.categoryStore.removeFromCategory(listOf(mangaId), categoryId!!)
                        }
                        if (mutation is CategoryMutation.Success) updated++
                        else skipped++
                    }
                }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                failures += WireLibraryBatchFailure(key = key, message = describeBatchError(t))
            }
        }
        if (action.startsWith("category-")) engine.categoryStore.refresh()
        if (action == "remove") engine.libraryStore.refresh()
        return WireLibraryBatchResponse(
            action = action,
            requested = request.keys.distinct().size,
            updated = updated,
            skipped = skipped,
            chaptersChanged = chaptersChanged,
            failures = failures,
        )
    }

    private fun describeBatchError(error: Throwable): String {
        val root = generateSequence(error) { it.cause }.last()
        return buildString {
            append(root::class.java.simpleName)
            root.message?.takeIf { it.isNotBlank() }?.let { append(": ").append(it) }
        }
    }

    /** `GET /api/library/{key}/categories` — the current set, so the picker can pre-check boxes. */    suspend fun libraryCategories(key: String): WireLibraryCategoriesResponse {
        val (sourceId, mangaUrl) = splitLibraryKey(key)
        val mangaId = requireShelfMangaId(sourceId, mangaUrl)
        return WireLibraryCategoriesResponse(
            key = key,
            mangaId = mangaId,
            categoryIds = categoryIdsOf(mangaId).sorted(),
        )
    }

    /**
     * `POST /api/library/{key}/categories` — "把作品加入分类".
     *
     * [WireLibraryCategoriesUpdateRequest.mode] selects which of the store's three mutations runs:
     * `replace` (upstream `setMangaCategories`), `add` (`addToCategory`) or `remove`
     * (`removeFromCategory`). Category ids are validated against the live category list first, so
     * an unknown id is a 404 instead of a silently-dropped membership row.
     */
    suspend fun updateLibraryCategories(
        key: String,
        request: WireLibraryCategoriesUpdateRequest,
    ): WireLibraryCategoriesUpdateResponse {
        engine.categoryStore.refresh()
        val (sourceId, mangaUrl) = splitLibraryKey(key)
        val mangaId = requireShelfMangaId(sourceId, mangaUrl)
        val mode = when (request.mode.lowercase()) {
            "replace" -> CategoryMembershipMode.REPLACE
            "add" -> CategoryMembershipMode.ADD
            "remove" -> CategoryMembershipMode.REMOVE
            else -> throw HttpError(
                400,
                "bad_parameter",
                "mode 只接受 replace / add / remove，收到：${request.mode}",
            )
        }
        if (request.categoryIds.isEmpty() && mode != CategoryMembershipMode.REPLACE) {
            throw HttpError(400, "bad_parameter", "mode=${mode.wireName} 时 categoryIds 不能为空")
        }
        val known = engine.categoryStore.categories.value.map { it.id }.toSet()
        val unknown = request.categoryIds.filterNot { it in known }.distinct()
        if (unknown.isNotEmpty()) {
            throw HttpError(
                404,
                "category_not_found",
                "没有这些分类：${unknown.joinToString(", ")}（id 取自 GET /api/categories）",
            )
        }
        when (mode) {
            CategoryMembershipMode.REPLACE ->
                categoryMutationOrThrow(
                    engine.categoryStore.setMangaCategories(mangaId, request.categoryIds.toSet()),
                    "设置分类",
                )

            CategoryMembershipMode.ADD ->
                request.categoryIds.forEach { categoryId ->
                    categoryMutationOrThrow(
                        engine.categoryStore.addToCategory(listOf(mangaId), categoryId),
                        "加入分类 $categoryId",
                    )
                }

            CategoryMembershipMode.REMOVE ->
                request.categoryIds.forEach { categoryId ->
                    categoryMutationOrThrow(
                        engine.categoryStore.removeFromCategory(listOf(mangaId), categoryId),
                        "移出分类 $categoryId",
                    )
                }
        }
        engine.categoryStore.refresh()
        return WireLibraryCategoriesUpdateResponse(
            key = key,
            mangaId = mangaId,
            mode = mode.wireName,
            categoryIds = categoryIdsOf(mangaId).sorted(),
        )
    }

    // --- sort tags -------------------------------------------------------------------------

    suspend fun sortTags(): WireSortTagsResponse {
        engine.sortTagStore.refresh()
        val all = engine.sortTagStore.tags.value
        return WireSortTagsResponse(tags = all.map { it.toWire() }, total = all.size)
    }

    suspend fun createSortTag(request: WireSortTagCreateRequest): WireSortTagCreateResponse {
        val name = request.name.trim()
        if (name.isEmpty()) throw HttpError(400, "bad_parameter", "name 不能为空")
        when (val mutation = engine.sortTagStore.create(name)) {
            SortTagMutation.Success -> Unit
            SortTagMutation.DuplicateName ->
                throw HttpError(409, "sort_tag_duplicate_name", "排序标签已存在：$name")

            SortTagMutation.InvalidName -> throw HttpError(400, "bad_parameter", "name 不能为空")
            is SortTagMutation.Failed -> throw HttpError(500, "sort_tag_error", mutation.message)
        }
        engine.sortTagStore.refresh()
        val created = engine.sortTagStore.tags.value.firstOrNull { it.name == name }
            ?: throw HttpError(500, "internal_error", "排序标签已创建但读不回来：$name")
        return WireSortTagCreateResponse(created = true, tag = created.toWire())
    }

    suspend fun deleteSortTag(name: String): WireSortTagDeleteResponse {
        engine.sortTagStore.refresh()
        if (engine.sortTagStore.tags.value.none { it.name == name }) {
            throw HttpError(
                404,
                "sort_tag_not_found",
                "没有这个排序标签：$name（名字取自 GET /api/sort-tags 的 tags[].name）",
            )
        }
        when (val mutation = engine.sortTagStore.delete(name)) {
            SortTagMutation.Success -> Unit
            is SortTagMutation.Failed -> throw HttpError(500, "sort_tag_error", mutation.message)
            else -> throw HttpError(500, "sort_tag_error", "删除排序标签失败：${mutation::class.simpleName}")
        }
        return WireSortTagDeleteResponse(deleted = true, name = name)
    }

    suspend fun moveSortTag(name: String, request: WireSortTagMoveRequest): WireSortTagMoveResponse {
        engine.sortTagStore.refresh()
        if (engine.sortTagStore.tags.value.none { it.name == name }) {
            throw HttpError(404, "sort_tag_not_found", "没有这个排序标签：$name")
        }
        when (val mutation = engine.sortTagStore.move(name, request.up)) {
            SortTagMutation.Success -> Unit
            is SortTagMutation.Failed -> throw HttpError(500, "sort_tag_error", mutation.message)
            else -> throw HttpError(500, "sort_tag_error", "移动排序标签失败：${mutation::class.simpleName}")
        }
        engine.sortTagStore.refresh()
        return WireSortTagMoveResponse(
            moved = true,
            name = name,
            tags = engine.sortTagStore.tags.value.map { it.toWire() },
        )
    }

    // --- statistics ------------------------------------------------------------------------

    /**
     * `GET /api/statistics` — the repository aggregate (`StatisticsSummary`), with source names
     * filled opportunistically from the host. A host that is down leaves `sourceName=null`; the
     * screen renders "未知来源" instead of hiding the row, exactly like the Compose store.
     */
    suspend fun statistics(): WireStatisticsResponse {
        val snapshot = engine.statisticsStore.snapshot()
        val sourceNames = runCatching {
            engine.host.listSources().associate { dto ->
                dto.id to dto.displayName.ifBlank { dto.name }.ifBlank { dto.id }
            }
        }.getOrDefault(emptyMap())
        return snapshot.toWire(sourceNames)
    }

    // --- settings --------------------------------------------------------------------------

    suspend fun settings(): WireSettingsResponse = settingsResponse()

    /**
     * `PUT /api/settings` — partial update.
     *
     * **Two phases on purpose:** every field is validated (and converted) *before* the first setter
     * runs, so a request with one bad value cannot leave half of the settings applied. Unknown
     * field names are rejected in the decoder (a typo must be visible, not silently ignored).
     */
    suspend fun updateSettings(request: WireSettingsUpdate): WireSettingsResponse {
        val themeMode = request.themeMode?.let(::themeModeOf)
        val themePreset = request.themePreset?.let(::themePresetOf)
        val readerMode = request.readerMode?.let(::readingModeOf)
        val readerPageLayout = request.readerPageLayout?.let(::readerPageLayoutOf)
        val readerImageScale = request.readerImageScale?.let(::readerImageScaleOf)
        val readerTheme = request.readerTheme?.let(::readerThemeOf)
        val readerColorFilterMode = request.readerColorFilterMode?.let(::readerColorFilterModeOf)
        val readerWebtoonScale = request.readerWebtoonScale?.let(::readerWebtoonScaleOf)
        val readerColorFilterValue = request.readerColorFilterValue?.also {
            if (it < 0 || it > 0xFFFFFFFFL) {
                throw HttpError(400, "bad_parameter", "readerColorFilterValue 必须是 0..0xFFFFFFFF 的 ARGB，收到：$it")
            }
        }
        val tapZoneMode = request.tapZoneMode?.let(::tapZoneModeOf)
        val libraryDisplayMode = request.libraryDisplayMode?.let(::libraryDisplayModeOf)
        val librarySort = request.librarySort?.let(::librarySortOf)
        val readerMaxZoom = request.readerMaxZoom?.also {
            if (it !in SettingsKeys.MIN_MAX_ZOOM..SettingsKeys.MAX_MAX_ZOOM) {
                throw HttpError(
                    400,
                    "bad_parameter",
                    "readerMaxZoom 必须在 ${SettingsKeys.MIN_MAX_ZOOM}..${SettingsKeys.MAX_MAX_ZOOM}，" +
                        "收到：$it",
                )
            }
        }
        val libraryColumns = request.libraryColumns?.also {
            if (it !in SettingsKeys.MIN_LIBRARY_COLUMNS..SettingsKeys.MAX_LIBRARY_COLUMNS) {
                throw HttpError(
                    400,
                    "bad_parameter",
                    "libraryColumns 必须在 ${SettingsKeys.MIN_LIBRARY_COLUMNS}.." +
                        "${SettingsKeys.MAX_LIBRARY_COLUMNS}（0=自适应），收到：$it",
                )
            }
        }
        val searchConcurrency = request.searchConcurrency?.also {
            if (it !in SettingsKeys.MIN_SEARCH_CONCURRENCY..SettingsKeys.MAX_SEARCH_CONCURRENCY) {
                throw HttpError(
                    400,
                    "bad_parameter",
                    "searchConcurrency 必须在 ${SettingsKeys.MIN_SEARCH_CONCURRENCY}.." +
                        "${SettingsKeys.MAX_SEARCH_CONCURRENCY}，收到：$it",
                )
            }
        }
        val downloadConcurrency = request.downloadConcurrency?.also {
            if (it !in SettingsKeys.MIN_CONCURRENCY..SettingsKeys.MAX_CONCURRENCY) {
                throw HttpError(
                    400,
                    "bad_parameter",
                    "downloadConcurrency 必须在 ${SettingsKeys.MIN_CONCURRENCY}.." +
                        "${SettingsKeys.MAX_CONCURRENCY}，收到：$it",
                )
            }
        }
        val scheduledInterval = request.scheduledUpdate?.intervalHours?.also {
            if (it !in ScheduledUpdateSettings.MIN_INTERVAL_HOURS..ScheduledUpdateSettings.MAX_INTERVAL_HOURS) {
                throw HttpError(
                    400,
                    "bad_parameter",
                    "scheduledUpdate.intervalHours 必须在 " +
                        "${ScheduledUpdateSettings.MIN_INTERVAL_HOURS}.." +
                        "${ScheduledUpdateSettings.MAX_INTERVAL_HOURS}，收到：$it",
                )
            }
        }
        val defaultCategoryId = request.defaultCategoryId?.also { id ->
            engine.categoryStore.refresh()
            if (engine.categoryStore.categories.value.none { it.id == id }) {
                throw HttpError(
                    404,
                    "category_not_found",
                    "没有这个分类：$id（id 取自 GET /api/categories）",
                )
            }
        }

        // Phase 2: apply. Setters are synchronous and persisted through the preference file.
        themeMode?.let(engine.settingsStore::setThemeMode)
        themePreset?.let(engine.settingsStore::setThemePreset)
        request.customThemeSeed?.let(engine.settingsStore::setCustomThemeSeed)
        request.amoledDark?.let(engine.settingsStore::setAmoledDark)
        request.panoramaCovers?.let(engine.settingsStore::setPanoramaCovers)
        readerMode?.let(engine.settingsStore::setReaderMode)
        readerPageLayout?.let(engine.settingsStore::setReaderPageLayout)
        request.readerDualPageSplit?.let(engine.settingsStore::setReaderDualPageSplit)
        request.readerDualPageInvert?.let(engine.settingsStore::setReaderDualPageInvert)
        readerImageScale?.let(engine.settingsStore::setReaderImageScale)
        readerTheme?.let(engine.settingsStore::setReaderTheme)
        request.readerShowPageNumber?.let(engine.settingsStore::setReaderShowPageNumber)
        request.readerCropBorders?.let(engine.settingsStore::setReaderCropBorders)
        request.readerGrayscale?.let(engine.settingsStore::setReaderGrayscale)
        request.readerInvertedColors?.let(engine.settingsStore::setReaderInvertedColors)
        request.readerColorFilter?.let(engine.settingsStore::setReaderColorFilter)
        readerColorFilterValue?.let(engine.settingsStore::setReaderColorFilterValue)
        readerColorFilterMode?.let(engine.settingsStore::setReaderColorFilterMode)
        readerWebtoonScale?.let(engine.settingsStore::setReaderWebtoonScale)
        readerMaxZoom?.let(engine.settingsStore::setReaderMaxZoom)
        tapZoneMode?.let(engine.settingsStore::setTapZoneMode)
        libraryColumns?.let(engine.settingsStore::setLibraryColumns)
        libraryDisplayMode?.let(engine.settingsStore::setLibraryDisplayMode)
        librarySort?.let(engine.settingsStore::setLibrarySort)
        request.libraryDownloadBadge?.let(engine.settingsStore::setLibraryDownloadBadge)
        request.libraryLocalBadge?.let(engine.settingsStore::setLibraryLocalBadge)
        request.libraryLanguageBadge?.let(engine.settingsStore::setLibraryLanguageBadge)
        request.libraryLanguageIcon?.let(engine.settingsStore::setLibraryLanguageIcon)
        request.librarySourceBadge?.let(engine.settingsStore::setLibrarySourceBadge)
        request.libraryContinueReadingButton?.let(engine.settingsStore::setLibraryContinueReading)
        request.libraryCategoryLabels?.let(engine.settingsStore::setLibraryCategoryLabels)
        request.showUnreadBadges?.let(engine.settingsStore::setShowUnreadBadges)
        defaultCategoryId?.let(engine.settingsStore::setDefaultCategory)
        if (request.clearDefaultCategory == true) engine.settingsStore.setDefaultCategory(null)
        request.libraryDownloadedOnly?.let(engine.settingsStore::setLibraryDownloadedOnly)
        request.incognitoMode?.let(engine.settingsStore::setIncognitoMode)
        downloadConcurrency?.let(engine.settingsStore::setDownloadConcurrency)
        searchConcurrency?.let(engine.settingsStore::setSearchConcurrency)
        request.downloadDirectory?.let(engine.settingsStore::setDownloadDirectory)
        request.onboardingDone?.let(engine.settingsStore::setOnboardingDone)
        request.scheduledUpdate?.enabled?.let(engine.settingsStore::setEnabled)
        scheduledInterval?.let(engine.settingsStore::setIntervalHours)
        return settingsResponse()
    }

    private fun settingsResponse(): WireSettingsResponse {
        val schedule = engine.scheduledUpdateSettings.snapshot()
        return WireSettingsResponse(
            settings = engine.settingsStore.settings.value.toWire(),
            scheduledUpdate = WireScheduledUpdate(
                enabled = schedule.enabled,
                intervalHours = schedule.intervalHours,
                nextRunAt = schedule.nextRunAt.takeIf { it > 0L },
                lastRunAt = schedule.lastRunAt.takeIf { it > 0L },
            ),
            options = WireSettingsOptions(
                libraryColumnsMin = SettingsKeys.MIN_LIBRARY_COLUMNS,
                libraryColumnsMax = SettingsKeys.MAX_LIBRARY_COLUMNS,
                readerMaxZoomMin = SettingsKeys.MIN_MAX_ZOOM,
                readerMaxZoomMax = SettingsKeys.MAX_MAX_ZOOM,
                searchConcurrencyMin = SettingsKeys.MIN_SEARCH_CONCURRENCY,
                searchConcurrencyMax = SettingsKeys.MAX_SEARCH_CONCURRENCY,
                downloadConcurrencyMin = SettingsKeys.MIN_CONCURRENCY,
                downloadConcurrencyMax = SettingsKeys.MAX_CONCURRENCY,
                scheduledUpdateIntervalHours = ScheduledUpdateSettings.INTERVAL_HOURS_OPTIONS,
            ),
        )
    }

    // --- storage usage ---------------------------------------------------------------------

    /**
     * `GET /api/storage/usage` — the measured directories (`DesktopStorageUsageStore` walks the
     * real trees; nothing here is estimated). `null` from the seam means this environment has no
     * data root, which the transport maps to 503 `storage_unavailable` (see [EngineServer]).
     */
    suspend fun storageUsage(): WireStorageUsage =
        engine.storageUsage.usage()?.toWire()
            ?: throw HttpError(503, "storage_unavailable", "当前环境没有可测量的数据目录")

    // --- backup ----------------------------------------------------------------------------

    suspend fun exportBackup(request: WireBackupExportRequest): WireBackupExportResponse {
        val path = request.effectivePath
        if (path.isBlank()) {
            throw HttpError(400, "missing_parameter", "缺少 path（导出目标文件的绝对路径）")
        }
        return when (val result = engine.backupStore.export(path)) {
            is BackupResult.Ok -> result.value.toWire()
            is BackupResult.Failed -> throw result.failure.toHttpError()
        }
    }

    /**
     * `POST /api/backup/import` — the engine validates the file, applies it atomically and rolls
     * back on failure (`BackupManager`); this endpoint only maps the outcome.
     *
     * `mode=merge` (default) keeps every existing row and adds what is missing; `overwrite`
     * empties the covered tables first. The client is expected to warn before `overwrite` (the
     * Compose dialog does); the engine does not second-guess an explicit request.
     *
     * T65: the import writes SQLite directly, behind the stores, which only refresh on their own
     * code paths. The shelf snapshot is re-read here — the same thing the Compose app does in its
     * `onBackupImported` callback — so the endpoints that consult `libraryStore` without a refresh
     * of their own (`GET /api/manga`'s `inLibrary`/`unreadCount`, the reader's source fallback) are
     * truthful immediately after the import. `GET /api/library` refreshes on read as well
     * (`EngineApi.library`), so both halves of the server own their snapshot. The other local
     * lists (history / updates / categories) already refresh before every read (T57 §2.1), so they
     * need no import-time callback of their own.
     */
    suspend fun importBackup(request: WireBackupImportRequest): WireBackupImportResponse {
        val path = request.effectivePath
        if (path.isBlank()) {
            throw HttpError(400, "missing_parameter", "缺少 path（要导入的备份文件绝对路径）")
        }
        val mode = when (request.mode.trim().lowercase()) {
            "merge" -> BackupMode.MERGE
            "overwrite" -> BackupMode.OVERWRITE
            else -> throw HttpError(
                400,
                "bad_parameter",
                "mode 只接受 merge 或 overwrite，收到：${request.mode}",
            )
        }
        return when (val result = engine.backupStore.import(path, mode)) {
            is BackupResult.Ok -> {
                engine.libraryStore.refresh()
                result.value.toWire()
            }

            is BackupResult.Failed -> throw result.failure.toHttpError()
        }
    }

    // --- extensions ------------------------------------------------------------------------

    suspend fun extensions(): WireExtensionsResponse {
        val installed = engine.extensionManager.installed()
        return WireExtensionsResponse(
            directory = engine.extensionManager.directory,
            extensions = installed.map { it.toWire() },
            total = installed.size,
        )
    }

    /**
     * `POST /api/extensions/install` — the host does the parsing/conversion/atomic write and the
     * in-place reload; the engine only forwards the path the shell's file dialog returned.
     *
     * A rejected install (corrupt file, missing manifest, version conflict, …) is **not** a
     * transport error: it answers 200 with `ok=false` plus the host's `code`, because the UI must
     * show *why*. A host that cannot be reached is still a 502 (`host_error`).
     */
    suspend fun installExtension(request: WireExtensionInstallRequest): WireExtensionInstallResponse {
        val path = request.effectivePath
        if (path.isBlank()) {
            throw HttpError(400, "missing_parameter", "缺少 path（.apk/.jar 的绝对路径，由 shell 的文件对话框选择）")
        }
        return engine.extensionManager.install(path).toWire()
    }

    // --- T87: extension repository management -----------------------------------------------

    /**
     * Per-request service over this engine's data dir. The installed-version map is read lazily
     * (once per request) because asking the host for the inventory is a round trip, not a local read.
     */
    private fun extensionRepositories(): ExtensionRepositoryService {
        val dataDir = engine.dataDir.toPath()
        val store = ExtensionRepositoryStore(dataDir.resolve("config/extension-repositories.json"))
        return ExtensionRepositoryService(store, dataDir.resolve("cache/extensions"))
    }

    /** Installed `packageName → versionName`, one host round trip per request (T76 behavior). */
    private suspend fun installedExtensionVersions(): Map<String, String> =
        runCatching { engine.extensionManager.installed() }.getOrDefault(emptyList())
            .associate { it.packageName.lowercase() to it.versionName }

    /**
     * T76/T87: read one index without saving it (`GET /api/extensions/repository?url=`).
     *
     * The URL may be a modern JSON store, a legacy `index.min.json` (followed through `repo.json`
     * to `index_v2`), a `repo.json`, or a protobuf `index.pb`. Omitting `url` reads the built-in
     * Keiyoushi index, exactly like T76.
     */
    suspend fun extensionRepository(url: String?): WireRepositoryResponse = withContext(Dispatchers.IO) {
        val fetched = extensionRepositories().oneOff(url, installedExtensionVersions())
        val snapshot = fetched.snapshot ?: throw HttpError(502, "repository_invalid", "仓库索引没有返回条目")
        WireRepositoryResponse(
            url = snapshot.indexUrl,
            requestedUrl = snapshot.requestedUrl,
            repositoryName = snapshot.name,
            format = snapshot.format,
            total = snapshot.extensions.size,
            extensions = snapshot.extensions.sortedBy { it.name.lowercase() },
        )
    }

    /** `GET /api/extensions/repositories` — the saved stores, enabled or not. */
    suspend fun extensionRepositoryStores(): WireRepositoriesResponse = withContext(Dispatchers.IO) {
        val rows = extensionRepositories().list()
        WireRepositoriesResponse(total = rows.size, repositories = rows.map { it.toWire() })
    }

    /** `POST /api/extensions/repositories {url}` — fetch, validate and save a repository. */
    suspend fun addExtensionRepository(request: WireRepositoryAddRequest): WireRepositoryMutationResponse =
        withContext(Dispatchers.IO) {
            val service = extensionRepositories()
            val stored = service.add(request.url)
            WireRepositoryMutationResponse(
                ok = true,
                message = "已添加仓库 ${stored.name.ifBlank { stored.indexUrl }}（${stored.indexUrl}）",
                repository = stored.toWire(),
                total = service.list().size,
            )
        }

    /** `PUT /api/extensions/repositories {url, enabled}` — enable/disable a saved store. */
    suspend fun setExtensionRepositoryEnabled(
        request: WireRepositoryToggleRequest,
    ): WireRepositoryMutationResponse = withContext(Dispatchers.IO) {
        if (request.url.isBlank()) throw HttpError(400, "missing_parameter", "缺少 url（仓库的 indexUrl 或添加时的地址）")
        val service = extensionRepositories()
        val stored = service.setEnabled(request.url, request.enabled)
        WireRepositoryMutationResponse(
            ok = true,
            message = if (request.enabled) {
                "已启用仓库 ${stored.name.ifBlank { stored.indexUrl }}"
            } else {
                "已停用仓库 ${stored.name.ifBlank { stored.indexUrl }}（扩展列表不再读取它）"
            },
            repository = stored.toWire(),
            total = service.list().size,
        )
    }

    /** `DELETE /api/extensions/repositories?url=` — forget a repository (installed extensions stay). */
    suspend fun removeExtensionRepository(url: String?): WireRepositoryMutationResponse =
        withContext(Dispatchers.IO) {
            val target = url?.trim()?.takeIf { it.isNotBlank() }
                ?: throw HttpError(400, "missing_parameter", "缺少 url（仓库的 indexUrl 或添加时的地址）")
            val service = extensionRepositories()
            val removed = service.remove(target)
            WireRepositoryMutationResponse(
                ok = true,
                message = "已删除仓库 ${removed.name.ifBlank { removed.indexUrl }}（已安装的扩展不受影响）",
                total = service.list().size,
            )
        }

    /**
     * `GET /api/extensions/repositories/extensions` — the catalogue of every enabled store.
     *
     * Stores are read in parallel and reported one by one: `failures > 0` means the aggregate is
     * partial, not that there are no extensions. Installed versions are attached per entry.
     */
    suspend fun extensionRepositoryCatalog(): WireRepositoriesExtensionsResponse {
        val fetches = extensionRepositories().aggregate(installedExtensionVersions())
        val stores = fetches.map { fetch ->
            val snapshot = fetch.snapshot
            WireRepositoryStoreExtensions(
                indexUrl = fetch.stored.indexUrl,
                sourceUrl = fetch.stored.sourceUrl,
                name = fetch.stored.name,
                badgeLabel = fetch.stored.badgeLabel,
                signingKey = fetch.stored.signingKey,
                enabled = fetch.stored.enabled,
                skipped = fetch.skipped,
                ok = snapshot != null,
                format = snapshot?.format,
                errorCode = fetch.errorCode,
                error = fetch.error,
                extensions = snapshot?.extensions?.sortedBy { it.name.lowercase() } ?: emptyList(),
            )
        }
        return WireRepositoriesExtensionsResponse(
            total = stores.sumOf { it.extensions.size },
            storeCount = stores.count { !it.skipped },
            failures = stores.count { !it.skipped && !it.ok },
            stores = stores,
        )
    }

    /**
     * T76: download an extension from a repository and install it through the host.
     *
     * The engine only owns the temporary download; the host still does the parsing, dex conversion
     * and atomic write (same `ExtensionManager.install` path as the file dialog).
     */
    suspend fun installFromRepository(request: WireRepositoryInstallRequest): WireExtensionInstallResponse {
        val url = request.url.trim()
        if (url.isBlank()) throw HttpError(400, "missing_parameter", "缺少 url（仓库条目的 apkUrl）")
        val repository = ExtensionRepository(engine.dataDir.toPath().resolve("cache/extensions"))
        val file = repository.downloadApk(url)
        return try {
            engine.extensionManager.install(file.toAbsolutePath().toString()).toWire()
        } finally {
            runCatching { java.nio.file.Files.deleteIfExists(file) }
            // The download lives in its own directory (see ExtensionRepository.downloadApk).
            runCatching { java.nio.file.Files.deleteIfExists(file.parent) }
        }
    }

    suspend fun uninstallExtension(packageName: String): WireExtensionUninstallResponse {
        if (packageName.isBlank()) {
            throw HttpError(400, "missing_parameter", "缺少扩展包名")
        }
        return engine.extensionManager.uninstall(packageName).toWire()
    }

    /** `GET /api/extensions/preferences?source=` — the extension's own settings screen. */
    suspend fun extensionPreferences(sourceId: String): WireSourcePreferences {
        requireSource(sourceId)
        return engine.extensionManager.preferences(sourceId).toWire()
    }

    /**
     * `PUT /api/extensions/preferences` — writes one value through the host's `SharedPreferences`
     * (the extension sees it on its next request) and returns the refreshed screen.
     *
     * An unknown key / invalid value is the host's verdict (`ok=false` + code), not a 400: the
     * server cannot know an extension's preference schema without asking it.
     */
    suspend fun setExtensionPreference(
        request: WireExtensionPreferenceUpdateRequest,
    ): WireExtensionPreferenceUpdateResponse {
        val sourceId = request.effectiveSourceId
        if (sourceId.isBlank()) {
            throw HttpError(400, "missing_parameter", "缺少 sourceId（源 id，取自 GET /api/sources）")
        }
        if (request.key.isBlank()) {
            throw HttpError(400, "missing_parameter", "缺少 key（GET /api/extensions/preferences 的 preferences[].key）")
        }
        requireSource(sourceId)
        return engine.extensionManager.setPreference(
            sourceId = sourceId,
            key = request.key,
            value = request.value,
            values = request.values,
        ).toWire()
    }

    // --- helpers ---------------------------------------------------------------------------

    private suspend fun requireCategory(id: Long) =
        engine.categoryStore.categories.value.firstOrNull { it.id == id }
            ?: throw HttpError(
                404,
                "category_not_found",
                "没有这个分类：$id（id 取自 GET /api/categories）",
            )

    private fun categoryMutationOrThrow(mutation: CategoryMutation, action: String) {        when (mutation) {
            CategoryMutation.Success -> Unit
            is CategoryMutation.Failed -> throw HttpError(500, "category_error", "$action 失败：${mutation.message}")
            else -> throw HttpError(500, "category_error", "$action 失败：${mutation::class.simpleName}")
        }
    }

    /** `<sourceId>/<url>` split at the **first** slash — source ids never contain one. */
    private fun splitLibraryKey(key: String): Pair<String, String> {
        val separator = key.indexOf('/')
        if (separator <= 0 || separator == key.lastIndex) {
            throw HttpError(
                400,
                "bad_parameter",
                "key 应为 <sourceId>/<url>（GET /api/library 的 entry.key），收到：$key",
            )
        }
        return key.substring(0, separator) to key.substring(separator + 1)
    }

    /**
     * `mangaId` of a shelf entry. The category seam speaks database ids, the HTTP surface speaks
     * `(sourceId, url)`; this looks the row up in the same database the shelf reads. A manga that
     * is not on the shelf is `manga_not_found` (adding to a category only makes sense for a shelf
     * entry — the Compose category screens list the shelf).
     */
    private suspend fun requireShelfMangaId(sourceId: String, mangaUrl: String): Long {
        val manga = withContext(Dispatchers.IO) {
            engine.data.mangaRepository.getMangaByUrlAndSourceId(mangaUrl, SourceKeys.of(sourceId))
        }
        if (manga == null || !manga.favorite) {
            throw HttpError(
                404,
                "manga_not_found",
                "书架里没有这部漫画：$sourceId/$mangaUrl（先 POST /api/library）",
            )
        }
        return manga.id
    }

    /** Current membership ids; a plain read of the same table the category store writes. */
    private suspend fun categoryIdsOf(mangaId: Long): Set<Long> = withContext(Dispatchers.IO) {
        engine.data.categoryRepository.getCategoriesByMangaId(mangaId).map { it.id }.toSet()
    }

    private suspend fun requireSource(sourceId: String) {
        engine.host.listSources().firstOrNull { it.id == sourceId }
            ?: throw HttpError(
                404,
                "source_not_found",
                "没有这个源：$sourceId（id 取自 GET /api/sources）",
            )
    }

    private enum class CategoryMembershipMode(val wireName: String) {
        REPLACE("replace"),
        ADD("add"),
        REMOVE("remove"),
    }
}

/** One page of a locally stored list (history/updates/errors): random access, so real slicing. */
internal class PageSlice<T>(val items: List<T>, val hasNextPage: Boolean)

internal fun <T> pageSlice(items: List<T>, page: Int, pageSize: Int): PageSlice<T> {
    val from = (page - 1).toLong() * pageSize.toLong()
    if (from >= items.size) return PageSlice(emptyList(), false)
    val to = minOf(items.size.toLong(), from + pageSize.toLong()).toInt()
    return PageSlice(items.subList(from.toInt(), to), to < items.size)
}

/** Maps an import/export failure to the single error envelope; codes are stable (T57 §4). */
private fun BackupFailure.toHttpError(): HttpError = when (this) {
    is BackupFailure.SchemaVersion -> HttpError(
        400,
        "backup_schema_unsupported",
        "备份的 schemaVersion=$found 不受支持（本应用支持 $supported）",
    )

    is BackupFailure.Corrupt -> HttpError(400, "backup_invalid", detail)
    is BackupFailure.ApplyFailed -> HttpError(500, "backup_apply_failed", detail)
    is BackupFailure.Busy -> HttpError(409, "backup_busy", detail)
    is BackupFailure.Unknown -> HttpError(500, "backup_failed", detail)
}

// --- enum validation (unknown keys are 400, never a silent fallback) -----------------------

private fun themeModeOf(raw: String): ThemeMode = ThemeMode.entries.firstOrNull { it.key == raw }
    ?: throw HttpError(
        400,
        "bad_parameter",
        "themeMode 只接受 ${ThemeMode.entries.joinToString("/") { it.key }}，收到：$raw",
    )

private fun themePresetOf(raw: String): ThemePreset = ThemePreset.entries.firstOrNull { it.key == raw }
    ?: throw HttpError(
        400,
        "bad_parameter",
        "themePreset 只接受 ${ThemePreset.entries.joinToString("/") { it.key }}，收到：$raw",
    )

private fun readingModeOf(raw: String): ReaderDisplayMode =
    ReaderDisplayMode.entries.firstOrNull { it.key == raw }
        ?: throw HttpError(
            400,
            "bad_parameter",
            "readerMode 只接受 ${ReaderDisplayMode.entries.joinToString("/") { it.key }}，收到：$raw",
        )

private fun readerPageLayoutOf(raw: String): ReaderPageLayout =
    ReaderPageLayout.entries.firstOrNull { it.key == raw }
        ?: throw HttpError(
            400,
            "bad_parameter",
            "readerPageLayout 只接受 ${ReaderPageLayout.entries.joinToString("/") { it.key }}，收到：$raw",
        )

private fun readerImageScaleOf(raw: String): ReaderImageScale =
    ReaderImageScale.entries.firstOrNull { it.key == raw }
        ?: throw HttpError(
            400,
            "bad_parameter",
            "readerImageScale 只接受 ${ReaderImageScale.entries.joinToString("/") { it.key }}，收到：$raw",
        )

private fun readerThemeOf(raw: String): ReaderTheme =
    ReaderTheme.entries.firstOrNull { it.key == raw }
        ?: throw HttpError(
            400,
            "bad_parameter",
            "readerTheme 只接受 ${ReaderTheme.entries.joinToString("/") { it.key }}，收到：$raw",
        )

private fun readerColorFilterModeOf(raw: String): ReaderColorFilterMode =
    ReaderColorFilterMode.entries.firstOrNull { it.key == raw }
        ?: throw HttpError(
            400,
            "bad_parameter",
            "readerColorFilterMode 只接受 ${ReaderColorFilterMode.entries.joinToString("/") { it.key }}，收到：$raw",
        )

private fun readerWebtoonScaleOf(raw: String): ReaderWebtoonScale =
    ReaderWebtoonScale.entries.firstOrNull { it.key == raw }
        ?: throw HttpError(
            400,
            "bad_parameter",
            "readerWebtoonScale 只接受 ${ReaderWebtoonScale.entries.joinToString("/") { it.key }}，收到：$raw",
        )

private fun tapZoneModeOf(raw: String): TapZoneMode = TapZoneMode.entries.firstOrNull { it.key == raw }
    ?: throw HttpError(
        400,
        "bad_parameter",
        "tapZoneMode 只接受 ${TapZoneMode.entries.joinToString("/") { it.key }}，收到：$raw",
    )

private fun libraryDisplayModeOf(raw: String): LibraryDisplayMode =
    LibraryDisplayMode.entries.firstOrNull { it.key == raw }
        ?: throw HttpError(
            400,
            "bad_parameter",
            "libraryDisplayMode 只接受 ${LibraryDisplayMode.entries.joinToString("/") { it.key }}，收到：$raw",
        )

private fun librarySortOf(raw: WireLibrarySort): LibrarySort {
    val type = LibrarySortType.entries.firstOrNull { it.key == raw.type }
        ?: throw HttpError(
            400,
            "bad_parameter",
            "librarySort.type 只接受 ${LibrarySortType.entries.joinToString("/") { it.key }}，收到：${raw.type}",
        )
    return LibrarySort(type = type, ascending = raw.ascending)
}

/** T87: persistence row → wire row (the JSON shape the renderer reads). */
private fun StoredRepository.toWire(): WireRepositoryStore = WireRepositoryStore(
    indexUrl = indexUrl,
    sourceUrl = sourceUrl,
    name = name,
    badgeLabel = badgeLabel,
    signingKey = signingKey,
    contactWebsite = contactWebsite,
    contactDiscord = contactDiscord,
    isLegacy = isLegacy,
    enabled = enabled,
    addedAt = addedAt,
    extensionCount = extensionCount,
)

// --- request body decoding -----------------------------------------------------------------

/**
 * Decodes a JSON object body into [T]. Any syntax/type problem is a 400 `invalid_json`; the
 * payload limit is enforced by [Http.readJsonBody] (413 `payload_too_large`).
 */
internal fun <T> decodeWireBody(
    body: String,
    label: String,
    deserializer: DeserializationStrategy<T>,
): T = decodeWireObject(body, label, deserializer)

private fun <T> decodeWireObject(
    body: String,
    label: String,
    deserializer: DeserializationStrategy<T>,
): T {
    val element = try {
        Json.parseToJsonElement(body)
    } catch (e: IllegalArgumentException) {
        throw HttpError(400, "invalid_json", "请求体不是合法 JSON：${e.message}")
    }
    val obj = element as? JsonObject
        ?: throw HttpError(400, "invalid_json", "请求体应为 JSON 对象")
    return try {
        WireJson.decodeFromJsonElement(deserializer, obj)
    } catch (e: IllegalArgumentException) {
        throw HttpError(400, "invalid_json", "$label 字段无效：${e.message}")
    }
}

/**
 * `PUT /api/settings` decoder: rejects unknown top-level fields before the typed decode, because
 * `WireJson` ignores unknown keys for forward compatibility and a typo in a settings key would
 * otherwise be a silent no-op ("I changed the theme and nothing happened").
 */
internal fun decodeSettingsUpdate(body: String): WireSettingsUpdate {
    val element = try {
        Json.parseToJsonElement(body)
    } catch (e: IllegalArgumentException) {
        throw HttpError(400, "invalid_json", "请求体不是合法 JSON：${e.message}")
    }
    val obj = element as? JsonObject
        ?: throw HttpError(400, "invalid_json", "请求体应为 JSON 对象")
    val unknown = obj.jsonObject.keys - SETTINGS_UPDATE_KEYS
    if (unknown.isNotEmpty()) {
        throw HttpError(
            400,
            "bad_parameter",
            "未知设置字段：${unknown.sorted().joinToString(", ")}" +
                "（GET /api/settings 的 settings 字段名才可写）",
        )
    }
    return try {
        WireJson.decodeFromJsonElement(WireSettingsUpdate.serializer(), obj)
    } catch (e: IllegalArgumentException) {
        throw HttpError(400, "invalid_json", "设置字段无效：${e.message}")
    }
}
