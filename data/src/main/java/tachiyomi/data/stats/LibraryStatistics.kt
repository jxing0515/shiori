package tachiyomi.data.stats

/**
 * Pure data returned by [StatisticsRepository]. The Statistics screen renders it directly;
 * nothing here touches Compose or the UI layer.
 *
 * Every number comes from SQL aggregates over the real library (`stats.sq`) plus
 * `HistoryRepository.getTotalReadDuration()`, never from hard-coded values.
 */
data class LibraryStatistics(
    /** Mangas on the shelf (`mangas.favorite = 1`). */
    val libraryMangaCount: Int,
    /** Chapters of shelf mangas. */
    val libraryChapterCount: Int,
    /** Of which read. */
    val libraryReadChapterCount: Int,
    /** Of which bookmarked. */
    val libraryBookmarkedChapterCount: Int,
    /** History rows that are not reset (`history.last_read > 0`), across all mangas. */
    val historyEntryCount: Int,
    /** Sum of `history.time_read` in milliseconds. */
    val totalReadDurationMillis: Long,
    val bySource: List<SourceStatistics>,
    val byCategory: List<CategoryStatistics>,
    val generatedAtMillis: Long,
) {
    val libraryUnreadChapterCount: Int
        get() = (libraryChapterCount - libraryReadChapterCount).coerceAtLeast(0)

    val totalReadDurationMinutes: Long
        get() = totalReadDurationMillis / 60_000L

    val totalReadDurationHours: Double
        get() = totalReadDurationMillis / 3_600_000.0
}

data class SourceStatistics(
    val sourceId: Long,
    val mangaCount: Int,
)

data class CategoryStatistics(
    val categoryId: Long,
    /** Resolved from `CategoryRepository`; null for a category row that no longer exists. */
    val categoryName: String?,
    val mangaCount: Int,
)

/**
 * Read-only aggregate facade for the Statistics screen (T11).
 */
interface StatisticsRepository {

    /** One consistent snapshot of the library counters. */
    suspend fun snapshot(): LibraryStatistics
}
