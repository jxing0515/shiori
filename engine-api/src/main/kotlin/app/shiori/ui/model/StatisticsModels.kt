package app.shiori.ui.model

/**
 * T16 statistics screen model.
 *
 * Shiori-owned, pure data: no domain/data/SQL/android types. The desktop host maps
 * `tachiyomi.data.stats.LibraryStatistics` onto this (see `SqlStatisticsStore`), so this screen
 * never re-computes anything — every number is exactly what the repository returned.
 */
data class StatisticsSummary(
    val libraryMangaCount: Int,
    val chapterCount: Int,
    val readChapterCount: Int,
    val unreadChapterCount: Int,
    val bookmarkedChapterCount: Int,
    val historyEntryCount: Int,
    val readDurationMillis: Long,
    val bySource: List<StatisticsSourceSlice> = emptyList(),
    val byCategory: List<StatisticsCategorySlice> = emptyList(),
) {
    /**
     * True when there is nothing to show at all (fresh install / never added anything).
     * The screen renders a friendly empty state instead of a wall of zeroes.
     */
    val isEmpty: Boolean
        get() = libraryMangaCount == 0 &&
            chapterCount == 0 &&
            historyEntryCount == 0 &&
            readDurationMillis <= 0L

    companion object {
        val EMPTY = StatisticsSummary(
            libraryMangaCount = 0,
            chapterCount = 0,
            readChapterCount = 0,
            unreadChapterCount = 0,
            bookmarkedChapterCount = 0,
            historyEntryCount = 0,
            readDurationMillis = 0L,
        )
    }
}

/** One row of the "by source" distribution. [sourceName] is null when the name is unknown. */
data class StatisticsSourceSlice(
    val sourceId: String,
    val sourceName: String?,
    val mangaCount: Int,
)

/** One row of the "by category" distribution. */
data class StatisticsCategorySlice(
    val categoryId: Long,
    val categoryName: String,
    val mangaCount: Int,
)
