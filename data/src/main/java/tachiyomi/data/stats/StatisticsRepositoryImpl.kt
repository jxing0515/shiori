package tachiyomi.data.stats

import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.history.repository.HistoryRepository

/**
 * SQL-aggregate implementation of [StatisticsRepository].
 *
 * Counts are computed by SQLite (`stats.sq`, Shiori-owned read-only queries) instead of loading
 * every manga/chapter into memory, so the screen stays fast on a large library. Category names
 * come from [CategoryRepository] because the name lives in a different table.
 */
class StatisticsRepositoryImpl(
    private val handler: DatabaseHandler,
    private val categoryRepository: CategoryRepository,
    private val historyRepository: HistoryRepository,
    private val nowProvider: () -> Long = System::currentTimeMillis,
) : StatisticsRepository {

    override suspend fun snapshot(): LibraryStatistics {
        val libraryMangaCount = handler.awaitOne { statsQueries.countLibraryManga() }
        val libraryChapterCount = handler.awaitOne { statsQueries.countLibraryChapters() }
        val libraryReadChapterCount = handler.awaitOne { statsQueries.countLibraryReadChapters() }
        val libraryBookmarkedChapterCount = handler.awaitOne { statsQueries.countLibraryBookmarkedChapters() }
        val historyEntryCount = handler.awaitOne { statsQueries.countHistoryEntries() }

        val bySource = handler.awaitList { statsQueries.libraryBySource() }
            .map { SourceStatistics(sourceId = it.source_id, mangaCount = it.manga_count.toInt()) }

        val categoryNames = categoryRepository.getAll().associate { it.id to it.name }
        val byCategory = handler.awaitList { statsQueries.libraryByCategory() }
            .map {
                CategoryStatistics(
                    categoryId = it.category_id,
                    categoryName = categoryNames[it.category_id],
                    mangaCount = it.manga_count.toInt(),
                )
            }

        return LibraryStatistics(
            libraryMangaCount = libraryMangaCount.toInt(),
            libraryChapterCount = libraryChapterCount.toInt(),
            libraryReadChapterCount = libraryReadChapterCount.toInt(),
            libraryBookmarkedChapterCount = libraryBookmarkedChapterCount.toInt(),
            historyEntryCount = historyEntryCount.toInt(),
            totalReadDurationMillis = historyRepository.getTotalReadDuration(),
            bySource = bySource,
            byCategory = byCategory,
            generatedAtMillis = nowProvider(),
        )
    }
}
