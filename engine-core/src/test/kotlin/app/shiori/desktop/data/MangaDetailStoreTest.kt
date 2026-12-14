package app.shiori.desktop.data

import app.shiori.desktop.reader.ReaderDataBridge
import app.shiori.desktop.source.SourceKeys
import app.shiori.ui.model.ChapterItem
import app.shiori.ui.model.ChapterReadFilter
import app.shiori.ui.model.ChapterSortMode
import app.shiori.ui.model.ChapterView
import app.shiori.ui.model.LibraryRemoval
import app.shiori.ui.model.MangaDetails
import app.shiori.ui.model.MangaEdit
import app.shiori.ui.model.MangaStatus
import app.shiori.ui.model.MangaSummary
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.ShioriDataLayer
import java.io.File

/**
 * T24 acceptance against the real SQLite database + the real `edits.json`.
 *
 * What is proved here (the UI tests can only prove the seam call):
 *
 *  - an edit is written to `CustomMangaRepository` (`edits.json`) and **survives a restart**,
 *    while the source's `og_*` columns are untouched — the "源数据 vs 用户覆盖" split;
 *  - batch read/unread goes through `ChapterRepository` and is what the detail/reader read back;
 *  - the chapter sort/filter is persisted in `manga.chapter_flags` and decoded again after a
 *    restart (no new storage was invented);
 *  - "remove from library" teardown only does what the user checked: downloaded files and/or
 *    chapter rows, never the manga row itself (the shelf flag is `LibraryStore`'s job).
 */
class MangaDetailStoreTest {

    private val sourceKey = SourceKeys.of(SOURCE_ID)

    private val summary = MangaSummary(
        sourceId = SOURCE_ID,
        url = MANGA_URL,
        title = "源标题",
        author = "源作者",
        description = "源简介",
        genres = listOf("奇幻"),
        status = MangaStatus.ONGOING,
    )

    private val chapters = listOf(
        chapter("ch1", "第 1 话", 1f, 1_000L),
        chapter("ch2", "第 2 话", 2f, 2_000L),
        chapter("ch3", "第 3 话", 3f, 3_000L),
    )

    private val details = MangaDetails(
        manga = summary.copy(chapterCount = chapters.size),
        chapters = chapters,
    )

    private fun chapter(url: String, name: String, number: Float, uploadedAt: Long) = ChapterItem(
        url = "$MANGA_URL/$url",
        name = name,
        chapterNumber = number,
        uploadedAt = uploadedAt,
        read = false,
        pageCount = 12,
    )

    private fun openData(dir: File): ShioriDataLayer =
        ShioriDataLayer.open(dir).also { it.registerInjekt() }

    private fun bridge(data: ShioriDataLayer) = ReaderDataBridge(data, sourceKey = SourceKeys.resolver())

    /** Mirrors what the detail screen sees today: the same row/chapters the bridge writes. */
    private suspend fun seed(data: ShioriDataLayer): Long {
        bridge(data).decorate(details)
        return data.mangaRepository.getMangaByUrlAndSourceId(MANGA_URL, sourceKey)!!.id
    }

    @Test
    fun `edit is stored as an override and survives a restart without touching the source`(
        @TempDir dir: File,
    ) = runBlocking {
        var data = openData(dir)
        val mangaId: Long
        try {
            mangaId = seed(data)
            SqlMangaDetailStore(data).saveEdit(
                SOURCE_ID,
                MANGA_URL,
                MangaEdit(title = "自定义标题", status = MangaStatus.COMPLETED),
            )

            val row = data.mangaRepository.getMangaById(mangaId)
            // The source's own columns are exactly what the source said.
            assertEquals("源标题", row.ogTitle)
            assertEquals("源作者", row.ogAuthor)
            assertEquals("源简介", row.ogDescription)
            assertEquals(MangaStatus.ONGOING.ordinal.toLong(), row.ogStatus)
            // The override lives in the separate custom-info record.
            assertEquals("自定义标题", data.customMangaRepository.get(mangaId)?.title)
        } finally {
            data.close()
        }

        // New process: reopen the same data directory.
        data = openData(dir)
        try {
            val decorated = bridge(data).decorate(details)
            assertEquals("自定义标题", decorated.manga.title)
            assertEquals(MangaStatus.COMPLETED, decorated.manga.status)
            // The source values are still available for the edit dialog's hints / reset.
            assertEquals("源标题", decorated.sourceManga.title)
            assertEquals(MangaStatus.ONGOING, decorated.sourceManga.status)
            assertEquals("自定义标题", decorated.edit.title)

            // And a source refresh cannot clobber the source's own data, nor the override:
            val row = data.mangaRepository.getMangaById(mangaId)
            assertEquals("源标题", row.ogTitle)
        } finally {
            data.close()
        }
    }

    @Test
    fun `clearing the override restores the source values`(@TempDir dir: File) = runBlocking {
        val data = openData(dir)
        try {
            val mangaId = seed(data)
            val store = SqlMangaDetailStore(data)
            store.saveEdit(SOURCE_ID, MANGA_URL, MangaEdit(title = "自定义标题"))
            assertEquals("自定义标题", bridge(data).decorate(details).manga.title)

            store.clearEdit(SOURCE_ID, MANGA_URL)
            assertEquals("源标题", bridge(data).decorate(details).manga.title)
            assertEquals(null, data.customMangaRepository.get(mangaId))
        } finally {
            data.close()
        }
    }

    @Test
    fun `batch read and unread go through ChapterRepository`(@TempDir dir: File) = runBlocking {
        val data = openData(dir)
        try {
            val mangaId = seed(data)
            val store = SqlMangaDetailStore(data)

            val changed = store.setChaptersRead(
                SOURCE_ID,
                MANGA_URL,
                listOf("$MANGA_URL/ch1", "$MANGA_URL/ch2"),
                read = true,
            )
            assertEquals(2, changed)

            val rows = data.chapterRepository.getChapterByMangaId(mangaId)
            assertEquals(
                setOf("$MANGA_URL/ch1", "$MANGA_URL/ch2"),
                rows.filter { it.read }.map { it.url }.toSet(),
            )

            // The detail screen (and the reader) read the flag back from the same column.
            val decorated = bridge(data).decorate(details)
            assertTrue(decorated.chapters.first { it.url == "$MANGA_URL/ch1" }.read)
            assertEquals(false, decorated.chapters.first { it.url == "$MANGA_URL/ch3" }.read)

            // URLs the database does not know are skipped, not invented.
            assertEquals(
                0,
                store.setChaptersRead(SOURCE_ID, MANGA_URL, listOf("$MANGA_URL/missing"), read = true),
            )

            store.setChaptersRead(SOURCE_ID, MANGA_URL, listOf("$MANGA_URL/ch1"), read = false)
            assertEquals(
                false,
                bridge(data).decorate(details).chapters.first { it.url == "$MANGA_URL/ch1" }.read,
            )
        } finally {
            data.close()
        }
    }

    @Test
    fun `chapter view is persisted in chapter flags and survives a restart`(@TempDir dir: File) =
        runBlocking {
            val view = ChapterView(
                sort = ChapterSortMode.UPLOADED,
                descending = true,
                readFilter = ChapterReadFilter.UNREAD,
            )
            var data = openData(dir)
            val mangaId: Long
            try {
                mangaId = seed(data)
                // A fresh row must not be reinterpreted as "descending": flags 0 = UI default.
                assertEquals(
                    ChapterView(),
                    ChapterFlags.decode(data.mangaRepository.getMangaById(mangaId).chapterFlags),
                )

                SqlMangaDetailStore(data).saveChapterView(SOURCE_ID, MANGA_URL, view)
                assertEquals(view, ChapterFlags.decode(data.mangaRepository.getMangaById(mangaId).chapterFlags))
            } finally {
                data.close()
            }

            data = openData(dir)
            try {
                assertEquals(
                    view,
                    ChapterFlags.decode(data.mangaRepository.getMangaById(mangaId).chapterFlags),
                )
                assertEquals(view, bridge(data).decorate(details).chapterView)
                // The flags column still carries the manga's other bits untouched.
                assertEquals(false, ChapterFlags.isUntouched(data.mangaRepository.getMangaById(mangaId).chapterFlags))
            } finally {
                data.close()
            }
        }

    @Test
    fun `remove manga data deletes only what the user checked`(@TempDir dir: File) = runBlocking {
        val data = openData(dir)
        try {
            val mangaId = seed(data)
            val deletedDownloads = mutableListOf<Long>()
            val store = SqlMangaDetailStore(
                data = data,
                deleteDownloadedChapter = { deletedDownloads += it },
            )

            // Downloads only: chapter rows stay, the shelf row is untouched.
            store.removeMangaData(SOURCE_ID, MANGA_URL, LibraryRemoval(deleteDownloads = true))
            assertEquals(3, deletedDownloads.size)
            assertEquals(3, data.chapterRepository.getChapterByMangaId(mangaId).size)

            // Chapter rows: they are gone, the manga row remains (LibraryStore clears `favorite`).
            store.removeMangaData(SOURCE_ID, MANGA_URL, LibraryRemoval(deleteChapters = true))
            assertEquals(0, data.chapterRepository.getChapterByMangaId(mangaId).size)
            assertNotNull(data.mangaRepository.getMangaByUrlAndSourceId(MANGA_URL, sourceKey))

            // Nothing checked: nothing happens.
            store.removeMangaData(SOURCE_ID, MANGA_URL, LibraryRemoval())
            assertEquals(3, deletedDownloads.size)
        } finally {
            data.close()
        }
    }

    private companion object {
        const val SOURCE_ID = "100"
        const val MANGA_URL = "https://ex.test/manga/1"
    }
}
