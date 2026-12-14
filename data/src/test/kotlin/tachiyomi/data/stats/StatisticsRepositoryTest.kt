package tachiyomi.data.stats

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.ShioriDataLayer
import tachiyomi.data.TestFixtures
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.history.model.HistoryUpdate
import java.io.File
import java.util.Date
import kotlinx.coroutines.runBlocking

/**
 * T11 acceptance for the statistics aggregates.
 *
 * The counters must come from SQLite (`stats.sq` + `HistoryRepository.getTotalReadDuration`)
 * over the real library, so this test builds a real database with known rows and asserts every
 * number instead of trusting a mock.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StatisticsRepositoryTest {

    @BeforeAll
    fun registerInjekt() = TestFixtures.ensureInjekt()

    private suspend fun withLayer(dir: File, block: suspend (ShioriDataLayer) -> Unit) {
        val data = TestFixtures.openDataLayer(dir)
        try {
            block(data)
        } finally {
            data.close()
        }
    }

    @Test
    fun `empty library returns zeroes and empty breakdowns`(@TempDir dir: File) = runBlocking {
        withLayer(dir) { data ->
            val stats = data.statisticsRepository.snapshot()

            assertEquals(0, stats.libraryMangaCount)
            assertEquals(0, stats.libraryChapterCount)
            assertEquals(0, stats.libraryReadChapterCount)
            assertEquals(0, stats.libraryBookmarkedChapterCount)
            assertEquals(0, stats.libraryUnreadChapterCount)
            assertEquals(0, stats.historyEntryCount)
            assertEquals(0L, stats.totalReadDurationMillis)
            assertTrue(stats.bySource.isEmpty())
            assertTrue(stats.byCategory.isEmpty())
            assertTrue(stats.generatedAtMillis > 0L)
        }
    }

    @Test
    fun `counts come from the real database`(@TempDir dir: File) = runBlocking {
        withLayer(dir) { data ->
            // Shelf: Alpha (3 chapters, 2 read, 1 bookmarked) + Beta (2 chapters, 0 read).
            val alpha = data.mangaRepository.insertNetworkManga(
                listOf(TestFixtures.manga("https://ex.com/alpha", source = 100, title = "Alpha")),
            ).single()
            val beta = data.mangaRepository.insertNetworkManga(
                listOf(TestFixtures.manga("https://ex.com/beta", source = 100, title = "Beta")),
            ).single()
            // Not on the shelf: must not contribute to any library counter.
            data.mangaRepository.insertNetworkManga(
                listOf(TestFixtures.manga("https://ex.com/other", source = 200, title = "Other", favorite = false)),
            )

            val alphaChapters = data.chapterRepository.addAll(
                listOf(
                    TestFixtures.chapter(alpha.id, "/alpha/1", read = false),
                    TestFixtures.chapter(alpha.id, "/alpha/2", read = false),
                    TestFixtures.chapter(alpha.id, "/alpha/3", read = false),
                ),
            )
            data.chapterRepository.addAll(
                listOf(
                    TestFixtures.chapter(beta.id, "/beta/1", read = false),
                    TestFixtures.chapter(beta.id, "/beta/2", read = false),
                ),
            )

            // 2 of Alpha's 3 chapters read; one of them bookmarked.
            data.chapterRepository.update(
                tachiyomi.domain.chapter.model.ChapterUpdate(id = alphaChapters[0].id, read = true),
            )
            data.chapterRepository.update(
                tachiyomi.domain.chapter.model.ChapterUpdate(
                    id = alphaChapters[1].id,
                    read = true,
                    bookmark = true,
                ),
            )

            // History: one live entry (60s) + one reset row (last_read = 0, 5s).
            // Upstream semantics: countHistoryEntries only counts last_read > 0, while
            // getTotalReadDuration sums every row's time_read.
            data.historyRepository.upsertHistory(
                HistoryUpdate(chapterId = alphaChapters[0].id, readAt = Date(1_700_000_000_000), sessionReadDuration = 60_000),
            )
            data.historyRepository.upsertHistory(
                HistoryUpdate(chapterId = alphaChapters[1].id, readAt = Date(0), sessionReadDuration = 5_000),
            )

            // Category "Action" contains Alpha only.
            val categoryId = data.categoryRepository.insert(
                Category(id = -1, name = "Action", order = 0, flags = 0, hidden = false),
            )
            data.mangaRepository.setMangaCategories(alpha.id, listOf(categoryId))

            val stats = data.statisticsRepository.snapshot()

            assertEquals(2, stats.libraryMangaCount)
            assertEquals(5, stats.libraryChapterCount)
            assertEquals(2, stats.libraryReadChapterCount)
            assertEquals(3, stats.libraryUnreadChapterCount)
            assertEquals(1, stats.libraryBookmarkedChapterCount)
            assertEquals(1, stats.historyEntryCount)
            assertEquals(65_000L, stats.totalReadDurationMillis)
            assertEquals(65_000L / 60_000L, stats.totalReadDurationMinutes)

            assertEquals(listOf(SourceStatistics(sourceId = 100, mangaCount = 2)), stats.bySource)
            assertEquals(
                listOf(CategoryStatistics(categoryId = categoryId, categoryName = "Action", mangaCount = 1)),
                stats.byCategory,
            )
        }
    }

    @Test
    fun `counters follow mutations instead of being cached`(@TempDir dir: File) = runBlocking {
        withLayer(dir) { data ->
            val manga = data.mangaRepository.insertNetworkManga(
                listOf(TestFixtures.manga("https://ex.com/a", source = 100)),
            ).single()

            assertEquals(1, data.statisticsRepository.snapshot().libraryMangaCount)

            data.chapterRepository.addAll(
                listOf(TestFixtures.chapter(manga.id, "/a/1"), TestFixtures.chapter(manga.id, "/a/2")),
            )
            var stats = data.statisticsRepository.snapshot()
            assertEquals(2, stats.libraryChapterCount)
            assertEquals(0, stats.libraryReadChapterCount)

            val chapters = data.chapterRepository.getChapterByMangaId(manga.id)
            data.chapterRepository.update(
                tachiyomi.domain.chapter.model.ChapterUpdate(id = chapters.first().id, read = true),
            )
            stats = data.statisticsRepository.snapshot()
            assertEquals(1, stats.libraryReadChapterCount)
            assertEquals(1, stats.libraryUnreadChapterCount)
        }
    }

    @Test
    fun `source breakdown groups shelf mangas by source`(@TempDir dir: File) = runBlocking {
        withLayer(dir) { data ->
            data.mangaRepository.insertNetworkManga(
                listOf(
                    TestFixtures.manga("https://ex.com/a1", source = 100, title = "A1"),
                    TestFixtures.manga("https://ex.com/a2", source = 100, title = "A2"),
                    TestFixtures.manga("https://ex.com/b1", source = 200, title = "B1"),
                ),
            )

            val stats = data.statisticsRepository.snapshot()

            assertEquals(3, stats.libraryMangaCount)
            assertEquals(
                mapOf(100L to 2, 200L to 1),
                stats.bySource.associate { it.sourceId to it.mangaCount },
            )
        }
    }
}
