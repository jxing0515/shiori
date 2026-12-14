package app.shiori.desktop.data

import app.shiori.desktop.reader.toChapter
import app.shiori.desktop.reader.toManga
import app.shiori.ui.model.ChapterItem
import app.shiori.ui.model.MangaSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.ShioriDataLayer
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.manga.model.Manga
import java.io.File
import java.util.Date

/**
 * T10 data-side acceptance: the History and Updates seams are backed by the real repositories
 * (SQLite on disk), not by fixtures in the UI.
 *
 * What is proven here:
 *  - `SqlHistoryStore` maps `HistoryRepository.getHistory` rows (one row per manga, newest read
 *    first), fills source/url/chapter name from the existing repositories, and its delete/clear
 *    operations really change the database;
 *  - `SqlUpdatesStore` lists shelf mangas from `MangaRepository.getLibraryManga()` sorted by the
 *    newest chapter timestamp, with the repository's unread counter and without inventing rows
 *    for mangas that have no chapters yet.
 */
class HistoryUpdatesStoresTest {

    private fun openData(dir: File): ShioriDataLayer =
        ShioriDataLayer.open(dir).also { it.registerInjekt() }

    private fun insertManga(
        data: ShioriDataLayer,
        url: String,
        title: String,
        favorite: Boolean,
    ): Manga {
        val summary = MangaSummary(
            sourceId = SOURCE_ID,
            url = url,
            title = title,
            thumbnailUrl = null,
            coverSeed = title.hashCode(),
        )
        val inserted = runBlocking {
            data.mangaRepository.insertNetworkManga(
                listOf(
                    summary.toManga(SOURCE_KEY).copy(
                        favorite = favorite,
                        dateAdded = 1_000L,
                    ),
                ),
                updateInfo = false,
            )
        }
        return inserted.single()
    }

    private fun insertChapters(
        data: ShioriDataLayer,
        mangaId: Long,
        mangaUrl: String,
        chapters: List<Pair<String, Long>>,
    ): List<Chapter> = runBlocking {
        data.chapterRepository.addAll(
            chapters.mapIndexed { index, (name, uploadedAt) ->
                ChapterItem(
                    url = "$mangaUrl/chapter/$index",
                    name = name,
                    chapterNumber = (index + 1).toFloat(),
                    uploadedAt = uploadedAt,
                    read = false,
                    pageCount = 10,
                ).toChapter(mangaId, index.toLong())
            },
        )
    }

    @Test
    fun historyStoreMapsRepositoryNewestFirstAndDeletes(@TempDir dir: File) {
        val data = openData(dir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val mangaA = insertManga(data, "https://example.test/a", "作品甲", favorite = true)
            val mangaB = insertManga(data, "https://example.test/b", "作品乙", favorite = false)
            val chaptersA = insertChapters(
                data,
                mangaA.id,
                mangaA.url,
                listOf("第 1 话" to 1_000L, "第 2 话" to 2_000L),
            )
            val chaptersB = insertChapters(
                data,
                mangaB.id,
                mangaB.url,
                listOf("第 1 话" to 1_000L),
            )

            runBlocking {
                // Out-of-order on purpose: the store must sort, not the insertion order.
                data.historyRepository.upsertHistory(
                    HistoryUpdate(chapterId = chaptersA[0].id, readAt = Date(1_000_000L), sessionReadDuration = 1),
                )
                data.historyRepository.upsertHistory(
                    HistoryUpdate(chapterId = chaptersB[0].id, readAt = Date(2_000_000L), sessionReadDuration = 1),
                )
                data.historyRepository.upsertHistory(
                    HistoryUpdate(chapterId = chaptersA[1].id, readAt = Date(3_000_000L), sessionReadDuration = 1),
                )
            }

            val store = SqlHistoryStore(data, scope)
            runBlocking { store.refresh() }

            val entries = store.entries.value
            assertEquals(2, entries.size, "one row per manga (latest read chapter)")
            assertEquals("作品甲", entries[0].title)
            assertEquals("作品乙", entries[1].title)
            assertEquals("第 2 话", entries[0].chapterName)
            assertEquals(mangaA.url, entries[0].mangaUrl)
            assertEquals(mangaA.source.toString(), entries[0].sourceId)
            assertTrue(entries[0].readAt > entries[1].readAt, "newest readAt must come first")

            // Deleting a history row removes that manga's entry. Upstream semantics matter here:
            // if the same manga has an *older* history row, the view falls back to it instead of
            // hiding the manga — so the test deletes the manga that has exactly one row.
            runBlocking { store.delete(listOf(entries[1].id)) }
            assertEquals(1, store.entries.value.size)
            assertEquals("作品甲", store.entries.value.single().title)
            assertEquals("第 2 话", store.entries.value.single().chapterName)

            // Clear-all really empties the history table through the repository.
            runBlocking { store.clearAll() }
            assertTrue(store.entries.value.isEmpty())
            val rows = runBlocking {
                data.historyRepository.getHistory("", null, null, null).first()
            }
            assertTrue(rows.isEmpty(), "history rows must be gone after clearAll")
        } finally {
            runCatching { scope.cancel() }
            data.close()
        }
    }

    @Test
    fun updatesStoreListsShelfMangasByLatestChapterWithUnread(@TempDir dir: File) {
        val data = openData(dir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val older = insertManga(data, "https://example.test/old", "旧作品", favorite = true)
            val newer = insertManga(data, "https://example.test/new", "新作品", favorite = true)
            val empty = insertManga(data, "https://example.test/empty", "无章节作品", favorite = true)

            insertChapters(
                data,
                older.id,
                older.url,
                listOf("第 1 话" to 1_000L, "第 2 话" to 2_000L),
            )
            insertChapters(
                data,
                newer.id,
                newer.url,
                listOf("第 1 话" to 5_000L, "第 2 话" to 9_000L),
            )
            // The empty manga intentionally has no chapters: it must not appear as "updated".

            val store = SqlUpdatesStore(data, scope)
            runBlocking { store.refresh() }

            val entries = store.entries.value
            assertEquals(2, entries.size, "mangas without chapters are not updates")
            assertEquals("新作品", entries[0].title)
            assertEquals("旧作品", entries[1].title)
            assertEquals(9_000L, entries[0].latestUpload)
            assertEquals(2_000L, entries[1].latestUpload)
            assertEquals(2, entries[0].unreadCount)
            assertEquals(newer.url, entries[0].mangaUrl)
            assertEquals(newer.source.toString(), entries[0].sourceId)
            assertTrue(entries.none { it.mangaId == empty.id })
        } finally {
            runCatching { scope.cancel() }
            data.close()
        }
    }

    private companion object {
        const val SOURCE_ID = "100"
        const val SOURCE_KEY = 100L
    }
}
