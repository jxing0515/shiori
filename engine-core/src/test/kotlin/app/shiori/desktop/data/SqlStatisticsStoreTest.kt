package app.shiori.desktop.data

import app.shiori.desktop.reader.toChapter
import app.shiori.desktop.reader.toManga
import app.shiori.ui.model.ChapterItem
import app.shiori.ui.model.MangaSummary
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.ShioriDataLayer
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.history.model.HistoryUpdate
import java.io.File
import java.util.Date

/**
 * T16 data-side acceptance: `SqlStatisticsStore` is a pure mapping of
 * `StatisticsRepository.snapshot()` (T11), so the screen's numbers must equal what the
 * repository returns against a **real SQLite database** — including the distributions' order.
 *
 * The test deliberately compares every field against the repository instead of hard-coded
 * expectations only, which is what "numbers match the repository" means.
 */
class SqlStatisticsStoreTest {

    private val sourceA = 100L
    private val sourceB = 200L

    private fun openData(dir: File): ShioriDataLayer =
        ShioriDataLayer.open(dir).also { it.registerInjekt() }

    private fun insertManga(
        data: ShioriDataLayer,
        sourceId: Long,
        url: String,
        title: String,
        favorite: Boolean,
    ) = runBlocking {
        data.mangaRepository.insertNetworkManga(
            listOf(
                MangaSummary(
                    sourceId = sourceId.toString(),
                    url = url,
                    title = title,
                    thumbnailUrl = null,
                    coverSeed = title.hashCode(),
                ).toManga(STUB_SOURCE_KEY).copy(
                    source = sourceId,
                    favorite = favorite,
                    dateAdded = 1_000L,
                ),
            ),
            updateInfo = false,
        ).single()
    }

    private fun insertChapters(
        data: ShioriDataLayer,
        mangaId: Long,
        mangaUrl: String,
        count: Int,
    ) = runBlocking {
        data.chapterRepository.addAll(
            (0 until count).map { index ->
                ChapterItem(
                    url = "$mangaUrl/chapter/$index",
                    name = "Chapter ${index + 1}",
                    chapterNumber = (index + 1).toFloat(),
                    uploadedAt = 0L,
                    read = false,
                    pageCount = 10,
                ).toChapter(mangaId, index.toLong())
            },
        )
    }

    @Test
    fun `store numbers equal the repository snapshot on a real database`(@TempDir dir: File) = runBlocking {
        val data = openData(dir)
        try {
            // Shelf: two sources (A dominant), one extra source not on the shelf.
            val alpha = insertManga(data, sourceA, "https://ex.test/alpha", "Alpha", favorite = true)
            val beta = insertManga(data, sourceA, "https://ex.test/beta", "Beta", favorite = true)
            val gamma = insertManga(data, sourceB, "https://ex.test/gamma", "Gamma", favorite = true)
            insertManga(data, sourceB, "https://ex.test/off-shelf", "Off shelf", favorite = false)

            val alphaChapters = insertChapters(data, alpha.id, alpha.url, 3)
            insertChapters(data, beta.id, beta.url, 1)
            insertChapters(data, gamma.id, gamma.url, 1)

            // 2 of 3 alpha chapters read, one bookmarked.
            data.chapterRepository.update(ChapterUpdate(id = alphaChapters[0].id, read = true))
            data.chapterRepository.update(
                ChapterUpdate(id = alphaChapters[1].id, read = true, bookmark = true),
            )

            // One live history row (90 s); one reset row (last_read = 0).
            data.historyRepository.upsertHistory(
                HistoryUpdate(chapterId = alphaChapters[0].id, readAt = Date(1_700_000_000_000), sessionReadDuration = 90_000),
            )
            data.historyRepository.upsertHistory(
                HistoryUpdate(chapterId = alphaChapters[1].id, readAt = Date(0), sessionReadDuration = 5_000),
            )

            val categoryId = data.categoryRepository.insert(
                Category(id = -1, name = "Action", order = 0, flags = 0, hidden = false),
            )
            data.mangaRepository.setMangaCategories(alpha.id, listOf(categoryId))

            val repository = data.statisticsRepository.snapshot()
            val store = SqlStatisticsStore(data).snapshot()

            // Every field mirrors the repository (which computed it from SQL).
            assertEquals(repository.libraryMangaCount, store.libraryMangaCount)
            assertEquals(repository.libraryChapterCount, store.chapterCount)
            assertEquals(repository.libraryReadChapterCount, store.readChapterCount)
            assertEquals(repository.libraryUnreadChapterCount, store.unreadChapterCount)
            assertEquals(repository.libraryBookmarkedChapterCount, store.bookmarkedChapterCount)
            assertEquals(repository.historyEntryCount, store.historyEntryCount)
            assertEquals(repository.totalReadDurationMillis, store.readDurationMillis)

            // Concrete numbers for this fixture: 3 shelf mangas / 5 chapters / 2 read / 1 bookmark.
            assertEquals(3, store.libraryMangaCount)
            assertEquals(5, store.chapterCount)
            assertEquals(2, store.readChapterCount)
            assertEquals(3, store.unreadChapterCount)
            assertEquals(1, store.bookmarkedChapterCount)
            assertEquals(1, store.historyEntryCount)
            assertEquals(95_000L, store.readDurationMillis)

            // Distribution by source: sorted by count desc, off-shelf manga excluded.
            assertEquals(listOf(sourceA, sourceB), store.bySource.map { it.sourceId.toLong() })
            assertEquals(listOf(2, 1), store.bySource.map { it.mangaCount })
            assertEquals(true, store.bySource[0].sourceName == null, "no host lookup, name stays null")

            // Distribution by category: one category containing Alpha.
            assertEquals(1, store.byCategory.size)
            assertEquals(categoryId, store.byCategory.single().categoryId)
            assertEquals("Action", store.byCategory.single().categoryName)
            assertEquals(1, store.byCategory.single().mangaCount)
        } finally {
            data.close()
        }
    }

    @Test
    fun `empty database yields the empty summary`(@TempDir dir: File) = runBlocking {
        val data = openData(dir)
        try {
            val store = SqlStatisticsStore(data).snapshot()
            assertTrue(store.isEmpty, "a fresh library must be reported as empty")
            assertEquals(0, store.libraryMangaCount)
            assertEquals(0, store.chapterCount)
            assertEquals(0L, store.readDurationMillis)
            assertTrue(store.bySource.isEmpty())
            assertTrue(store.byCategory.isEmpty())
        } finally {
            data.close()
        }
    }

    @Test
    fun `source name lookup failures do not break the snapshot`(@TempDir dir: File) = runBlocking {
        val data = openData(dir)
        try {
            insertManga(data, sourceA, "https://ex.test/alpha", "Alpha", favorite = true)
            val store = SqlStatisticsStore(
                data,
                sourceNames = { error("extension host is not running") },
            ).snapshot()

            assertEquals(1, store.libraryMangaCount)
            assertEquals(sourceA.toString(), store.bySource.single().sourceId)
            assertEquals(null, store.bySource.single().sourceName)
        } finally {
            data.close()
        }
    }

    private companion object {
        /** `SourceKeys.of` for a non-numeric demo id would hash; here we overwrite `source` anyway. */
        const val STUB_SOURCE_KEY = 1L
    }
}
