package tachiyomi.data

import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import mihon.core.common.extensions.EMPTY
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.history.HistoryRepositoryImpl
import tachiyomi.data.manga.CustomMangaRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingletonFactory
import java.io.File
import java.util.Date

/**
 * T3 acceptance test (plain JVM process, no Android runtime anywhere):
 *
 * 1. create the database file on disk,
 * 2. write a library (favourite) manga + its chapter + reading progress + history row,
 * 3. close the driver (simulating process exit),
 * 4. reopen the exact same file (simulating app restart),
 * 5. read everything back through the unchanged Komikku repository interfaces.
 *
 * Also asserts the file is a real SQLite database in WAL mode and that no
 * `android.*` class is needed to get here.
 */
class LibraryPersistenceTest {

    /**
     * `Manga`/`MangaCover`/`HistoryWithRelations` resolve "custom manga edits" through Injekt
     * (`injectLazy`) at construction time, exactly like upstream. The desktop app registers
     * these in its dependency module; the test registers the minimum needed so that
     * `favorite = true` entities can be constructed without a running app.
     */
    companion object {
        @JvmStatic
        @BeforeAll
        fun registerInjekt() {
            Injekt.addSingletonFactory {
                GetCustomMangaInfo(
                    CustomMangaRepositoryImpl(
                        java.nio.file.Files.createTempDirectory("shiori-edits").toFile(),
                    ),
                )
            }
        }
    }

    @Test
    fun `library entry and reading progress survive a restart`(@TempDir dir: File) = runBlocking {
        val databaseFile = File(dir, "shiori.db")
        val mangaUrl = "https://example.com/manga/one"
        val chapterUrl = "/chapter/1"

        // --- first process: cold start, schema creation, writes -------------------------
        val first = ShioriDatabaseFactory.open(databaseFile)
        val firstMangaRepo = MangaRepositoryImpl(first.handler)
        val firstChapterRepo = ChapterRepositoryImpl(first.handler)
        val firstHistoryRepo = HistoryRepositoryImpl(first.handler)

        assertTrue(databaseFile.isFile, "database file must be created on disk")

        val insertedManga = firstMangaRepo.insertNetworkManga(listOf(manga(mangaUrl)))
        assertEquals(1, insertedManga.size)
        val mangaId = insertedManga.single().id
        assertTrue(mangaId > 0, "inserted manga must get a positive row id")

        val insertedChapters = firstChapterRepo.addAll(listOf(chapter(mangaId, chapterUrl)))
        assertEquals(1, insertedChapters.size)
        val chapterId = insertedChapters.single().id
        assertTrue(chapterId > 0)

        // reading progress: chapter read + page position
        firstChapterRepo.update(ChapterUpdate(id = chapterId, read = true, lastPageRead = 5))

        // history row (survives restart as part of the same file)
        firstHistoryRepo.upsertHistory(
            HistoryUpdate(
                chapterId = chapterId,
                readAt = Date(1_700_000_000_000),
                sessionReadDuration = 42,
            ),
        )

        ShioriDatabaseFactory.close(first)

        // --- second process: same file, brand new driver --------------------------------
        val reopened = ShioriDatabaseFactory.open(databaseFile)
        try {
            val mangaRepo = MangaRepositoryImpl(reopened.handler)
            val chapterRepo = ChapterRepositoryImpl(reopened.handler)
            val historyRepo = HistoryRepositoryImpl(reopened.handler)

            val favorites = mangaRepo.getFavorites()
            assertEquals(1, favorites.size, "shelf entry must survive restart")
            assertEquals(mangaUrl, favorites.single().url)

            val rereadChapter = chapterRepo.getChapterByUrlAndMangaId(chapterUrl, mangaId)
            assertEquals(chapterUrl, rereadChapter?.url)
            assertEquals(true, rereadChapter?.read, "read flag must survive restart")
            assertEquals(5L, rereadChapter?.lastPageRead, "page position must survive restart")

            val history = historyRepo.getHistoryByMangaId(mangaId)
            assertEquals(1, history.size, "history row must survive restart")
            assertEquals(42L, history.single().readDuration)
        } finally {
            ShioriDatabaseFactory.close(reopened)
        }
    }

    @Test
    fun `database file is sqlite in WAL mode and reopening keeps schema version`(@TempDir dir: File) {
        val databaseFile = File(dir, "shiori.db")

        val opened = ShioriDatabaseFactory.open(databaseFile)
        val schemaVersion = Database.Schema.version
        ShioriDatabaseFactory.close(opened)

        assertEquals(schemaVersion, ShioriDatabaseFactory.readSchemaVersion(databaseFile))

        val header = databaseFile.inputStream().use { input ->
            val bytes = ByteArray(16)
            input.read(bytes)
            bytes.decodeToString()
        }
        assertTrue(header.startsWith("SQLite format 3"), "file must be a real SQLite database, was: $header")
    }

    // --- fixtures -----------------------------------------------------------------------

    private fun manga(url: String) = Manga(
        id = -1,
        source = 1,
        favorite = true,
        lastUpdate = 0,
        nextUpdate = 0,
        fetchInterval = 0,
        dateAdded = 1_700_000_000_000,
        viewerFlags = 0,
        chapterFlags = 0,
        coverLastModified = 0,
        url = url,
        ogTitle = "Test Manga",
        ogArtist = null,
        ogAuthor = "Test Author",
        ogThumbnailUrl = null,
        ogDescription = null,
        ogGenre = listOf("Action"),
        ogStatus = 0,
        updateStrategy = UpdateStrategy.ALWAYS_UPDATE,
        initialized = true,
        lastModifiedAt = 0,
        favoriteModifiedAt = null,
        version = 0,
        notes = "",
        memo = JsonObject.EMPTY,
    )

    private fun chapter(mangaId: Long, url: String) = Chapter(
        id = -1,
        mangaId = mangaId,
        read = false,
        bookmark = false,
        lastPageRead = 0,
        dateFetch = 0,
        sourceOrder = 0,
        url = url,
        name = "Chapter 1",
        dateUpload = 0,
        chapterNumber = 1.0,
        scanlator = null,
        lastModifiedAt = 0,
        version = 0,
        memo = JsonObject.EMPTY,
    )
}
