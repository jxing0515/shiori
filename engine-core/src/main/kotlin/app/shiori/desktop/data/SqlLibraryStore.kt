package app.shiori.desktop.data

import app.shiori.desktop.reader.toManga
import app.shiori.desktop.source.SourceKeys
import app.shiori.ui.data.LibraryStore
import app.shiori.ui.model.MangaStatus
import app.shiori.ui.model.MangaSummary
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import shiori.log.JvmLog
import shiori.log.JvmLogLevel
import tachiyomi.data.ShioriDataLayer
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate

/**
 * The library ("书架") on top of the T3 database — T6 replaces `DemoLibraryStore`.
 *
 * Persistence is the point: adding a manga writes `favorite = 1` to the same SQLite database the
 * reader writes progress into, so the shelf and the reading positions survive a restart together.
 * The demo store kept everything in memory and looked identical until the app was closed.
 *
 * The flow is refreshed after each mutation instead of relying on SQLDelight's query listeners:
 * the JDBC driver's notification behaviour differs per version, and a deterministic reload makes
 * "added to shelf" observable immediately (and testable).
 */
class SqlLibraryStore(
    private val data: ShioriDataLayer,
    private val scope: CoroutineScope,
    /**
     * T34: completed chapters per manga id for the "已下载的章节数" badge. The download engine is
     * the only place that knows what is really on disk, so the runtime injects its
     * `downloadedLibrary()` aggregation instead of the shelf guessing.
     */
    private val downloadedChapterCounts: suspend () -> Map<Long, Int> = { emptyMap() },
) : LibraryStore {

    private val mangaRepository = data.mangaRepository
    /**
     * T21: the same `LibraryPreferences.defaultCategory()` upstream reads when adding to the
     * library. The settings page writes the same `default_category` key, so there is one value.
     */
    private val libraryPreferences = tachiyomi.domain.library.service.LibraryPreferences(data.preferences)
    private val state = MutableStateFlow<List<MangaSummary>>(emptyList())

    /**
     * T35: 仅限已下载内容 (upstream `BasePreferences.downloadedOnly()`).
     *
     * Applied inside [refresh] — the store is the only place that decides what the shelf contains,
     * so no screen filters `entries` itself. `@Volatile` because the UI thread flips it while IO
     * threads re-query.
     */
    @Volatile
    private var downloadedOnly: Boolean = false

    /**
     * The whole shelf, ignored by the filter. `contains()` answers "is this manga in the library",
     * which must not depend on 仅限已下载内容 — otherwise the detail screen would offer to add a
     * manga that is already on the shelf.
     */
    @Volatile
    private var fullShelf: List<MangaSummary> = emptyList()

    override val entries: StateFlow<List<MangaSummary>> = state.asStateFlow()

    init {
        scope.launch { runCatching { refresh() }.onFailure { log("initial load", it) } }
    }

    override suspend fun setDownloadedOnly(enabled: Boolean) {
        if (downloadedOnly == enabled) return
        downloadedOnly = enabled
        // Re-query so the shelf reflects the new filter on the next frame.
        refresh()
    }

    override fun contains(sourceId: String, mangaUrl: String): Boolean =
        fullShelf.any { it.sourceId == sourceId && it.url == mangaUrl }

    override suspend fun add(manga: MangaSummary) = withContext(Dispatchers.IO) {
        val sourceKey = SourceKeys.of(manga.sourceId)
        val now = System.currentTimeMillis()
        val existing = mangaRepository.getMangaByUrlAndSourceId(manga.url, sourceKey)
        val mangaId = if (existing != null) {
            mangaRepository.update(
                MangaUpdate(
                    id = existing.id,
                    favorite = true,
                    dateAdded = existing.dateAdded.takeIf { it > 0L } ?: now,
                ),
            )
            existing.id
        } else {
            mangaRepository.insertNetworkManga(
                listOf(manga.toManga(sourceKey).copy(favorite = true, dateAdded = now)),
                updateInfo = false,
            ).single().id
        }
        applyDefaultCategory(mangaId)
        refresh()
    }

    /**
     * T21 upstream semantics: a manga added to the shelf joins the configured default category.
     *
     * Degradation rule: when the configured category has been deleted in the meantime, the manga
     * is added with **no** category. We never write an id that does not exist and never fail the
     * add because of a stale preference.
     */
    private suspend fun applyDefaultCategory(mangaId: Long) {
        val categoryId = runCatching { libraryPreferences.defaultCategory().get() }.getOrDefault(-1)
        if (categoryId < 0) return

        val category = runCatching { data.categoryRepository.get(categoryId.toLong()) }.getOrNull()
        if (category == null) {
            JvmLog.log(
                JvmLogLevel.INFO.priority,
                "SqlLibraryStore",
                "default category $categoryId no longer exists; manga $mangaId added without a category",
            )
            return
        }

        runCatching { mangaRepository.setMangaCategories(mangaId, listOf(categoryId.toLong())) }
            .onFailure { log("assign default category $categoryId to manga $mangaId", it) }
    }

    override suspend fun remove(sourceId: String, mangaUrl: String) = withContext(Dispatchers.IO) {
        val sourceKey = SourceKeys.of(sourceId)
        val existing = mangaRepository.getMangaByUrlAndSourceId(mangaUrl, sourceKey)
        if (existing != null) {
            // Upstream removes from the library by clearing `favorite`, keeping the row (and its
            // reading history) instead of deleting it.
            mangaRepository.update(MangaUpdate(id = existing.id, favorite = false))
        }
        refresh()
    }

    /** Re-reads the shelf from the database. Public so the composition root can await it. */
    override suspend fun refresh() = withContext(Dispatchers.IO) {
        // T34: card markers. One category query + one download query per shelf load, not per card.
        val categoryNames = runCatching {
            data.categoryRepository.getAll()
                .filterNot { it.id == SYSTEM_CATEGORY_ID }
                .associate { it.id to it.name }
        }.getOrDefault(emptyMap())
        val downloadCounts = runCatching { downloadedChapterCounts() }.getOrDefault(emptyMap())
        val shelf = mangaRepository.getLibraryManga()
            .map { entry ->
                entry.toSummary(
                    categoryNames = categoryNames,
                    downloadCount = downloadCounts[entry.id] ?: 0,
                )
            }
            .sortedBy { it.title.lowercase() }
        fullShelf = shelf
        // T35: the filter lives here so `entries` is the single truth every screen reads.
        state.value = if (downloadedOnly) shelf.filter { it.downloadCount > 0 } else shelf
    }

    private fun LibraryManga.toSummary(
        categoryNames: Map<Long, String>,
        downloadCount: Int,
    ): MangaSummary = manga.toSummary(
        chapterCount = totalChapters,
        unreadCount = unreadCount,
        categories = categories.mapNotNull { categoryNames[it] },
        downloadCount = downloadCount,
    )

    private fun Manga.toSummary(
        chapterCount: Long,
        unreadCount: Long,
        categories: List<String>,
        downloadCount: Int,
    ): MangaSummary = MangaSummary(
        sourceId = source.toString(),
        url = url,
        title = title,
        author = author,
        artist = artist,
        description = description,
        genres = genre.orEmpty(),
        status = status.toMangaStatus(),
        thumbnailUrl = thumbnailUrl,
        coverSeed = title.hashCode(),
        chapterCount = chapterCount.toInt(),
        inLibrary = favorite,
        unreadCount = unreadCount.coerceAtLeast(0L).toInt(),
        // T33: the two time-based sort dimensions come straight from the manga row.
        lastUpdate = lastUpdate,
        dateAdded = dateAdded,
        // T33: tracking is not connected in this version — upstream's -1 sentinel is the rank.
        trackerScore = null,
        // T34: card markers.
        downloadCount = downloadCount,
        isLocal = source == LOCAL_SOURCE_ID,
        categories = categories,
    )

    private fun Long.toMangaStatus(): MangaStatus = when (this) {
        SManga.ONGOING.toLong() -> MangaStatus.ONGOING
        SManga.COMPLETED.toLong() -> MangaStatus.COMPLETED
        SManga.LICENSED.toLong() -> MangaStatus.LICENSED
        SManga.PUBLISHING_FINISHED.toLong() -> MangaStatus.PUBLISHING_FINISHED
        SManga.CANCELLED.toLong() -> MangaStatus.CANCELLED
        SManga.ON_HIATUS.toLong() -> MangaStatus.ON_HIATUS
        else -> MangaStatus.UNKNOWN
    }

    private fun log(action: String, error: Throwable) {
        JvmLog.log(
            JvmLogLevel.ERROR.priority,
            "SqlLibraryStore",
            "library $action failed: ${error::class.java.simpleName}: ${error.message}",
            error,
        )
    }

    private companion object {
        /** Upstream `LocalSource.ID` (and `Category.SYSTEM_ID`): the system "未分类" category. */
        const val LOCAL_SOURCE_ID = 0L
        const val SYSTEM_CATEGORY_ID = 0L
    }
}
