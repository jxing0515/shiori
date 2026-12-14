package app.shiori.desktop.data

import app.shiori.ui.data.StatisticsStore
import app.shiori.ui.model.StatisticsCategorySlice
import app.shiori.ui.model.StatisticsSourceSlice
import app.shiori.ui.model.StatisticsSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.data.ShioriDataLayer

/**
 * T16: `StatisticsStore` over `StatisticsRepository.snapshot()` (T11).
 *
 * This is a mapping only — counts, read duration and distributions come from the repository's
 * SQL aggregates, so the screen shows exactly what the database says (no recount, no estimate).
 *
 * [sourceNames] lets the host attach display names to source ids without making the stats screen
 * depend on the extension host: it is queried opportunistically and a failure simply means the
 * UI falls back to "未知来源 <id prefix>". The default does not start the host — a statistics
 * screen must work offline.
 */
class SqlStatisticsStore(
    private val data: ShioriDataLayer,
    private val sourceNames: suspend () -> Map<String, String> = { emptyMap() },
) : StatisticsStore {

    override suspend fun snapshot(): StatisticsSummary = withContext(Dispatchers.IO) {
        val stats = data.statisticsRepository.snapshot()
        val names = runCatching { sourceNames() }.getOrDefault(emptyMap())

        StatisticsSummary(
            libraryMangaCount = stats.libraryMangaCount,
            chapterCount = stats.libraryChapterCount,
            readChapterCount = stats.libraryReadChapterCount,
            unreadChapterCount = stats.libraryUnreadChapterCount,
            bookmarkedChapterCount = stats.libraryBookmarkedChapterCount,
            historyEntryCount = stats.historyEntryCount,
            readDurationMillis = stats.totalReadDurationMillis,
            bySource = stats.bySource
                .map { slice ->
                    StatisticsSourceSlice(
                        sourceId = slice.sourceId.toString(),
                        sourceName = names[slice.sourceId.toString()],
                        mangaCount = slice.mangaCount,
                    )
                }
                .sortedWith(
                    compareByDescending<StatisticsSourceSlice> { it.mangaCount }
                        .thenBy { it.sourceName ?: it.sourceId },
                ),
            byCategory = stats.byCategory
                .map { slice ->
                    StatisticsCategorySlice(
                        categoryId = slice.categoryId,
                        // Blank -> the UI renders "未分类" from its strings, never a raw 0 id.
                        categoryName = slice.categoryName.orEmpty(),
                        mangaCount = slice.mangaCount,
                    )
                }
                .sortedWith(
                    compareByDescending<StatisticsCategorySlice> { it.mangaCount }
                        .thenBy { it.categoryName },
                ),
        )
    }
}
