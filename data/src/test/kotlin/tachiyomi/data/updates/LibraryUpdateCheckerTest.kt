package tachiyomi.data.updates

import app.shiori.sourcehost.api.SourceHostException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.ShioriDataLayer
import tachiyomi.data.TestFixtures
import java.io.File
import kotlinx.coroutines.runBlocking

/**
 * T11 acceptance for the library update check.
 *
 * Everything runs on the real SQLite file through [ShioriDataLayer]; the source is a scriptable
 * [FakeSourceHost]. Covered: empty library, one source with several chapters, idempotent repeat,
 * metadata-only change, per-manga failure isolation, missing source, manga removed from source,
 * whole-host failure, duplicate chapter URLs.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LibraryUpdateCheckerTest {

    @BeforeAll
    fun registerInjekt() = TestFixtures.ensureInjekt()

    private suspend fun insertManga(
        data: ShioriDataLayer,
        url: String,
        source: Long,
        title: String = "Test Manga",
    ) = data.mangaRepository.insertNetworkManga(
        listOf(TestFixtures.manga(url = url, source = source, title = title)),
    ).single()

    private suspend fun withLayer(dir: File, block: suspend (ShioriDataLayer) -> Unit) {
        val data = TestFixtures.openDataLayer(dir)
        try {
            block(data)
        } finally {
            data.close()
        }
    }

    @Test
    fun `empty library returns an empty report`(@TempDir dir: File) = runBlocking {
        withLayer(dir) { data ->
            val report = data.libraryUpdateChecker(FakeSourceHost(emptyList())).checkLibrary()

            assertEquals(0, report.mangaChecked)
            assertEquals(0, report.mangaUpdated)
            assertEquals(0, report.newChapters)
            assertEquals(0, report.failed)
            assertEquals(0, report.skipped)
            assertTrue(report.entries.isEmpty())
            assertTrue(!report.hasChanges)
        }
    }

    @Test
    fun `one source with several chapters inserts them all as unread`(@TempDir dir: File) = runBlocking {
        withLayer(dir) { data ->
            val manga = insertManga(data, "https://ex.com/a", source = 100)
            val host = FakeSourceHost(listOf(TestFixtures.sourceDto("100"))).apply {
                details["https://ex.com/a"] = TestFixtures.mangaDto("100", "https://ex.com/a")
                chapters["https://ex.com/a"] = listOf(
                    TestFixtures.chapterDto("/chapter/1", "Chapter 1", 1f),
                    TestFixtures.chapterDto("/chapter/2", "Chapter 2", 2f),
                    TestFixtures.chapterDto("/chapter/3", "Chapter 3", 3f),
                )
            }

            val report = data.libraryUpdateChecker(host).checkLibrary()

            assertEquals(1, report.mangaChecked)
            assertEquals(1, report.mangaUpdated)
            assertEquals(3, report.newChapters)
            assertEquals(0, report.updatedChapters)
            assertEquals(0, report.failed)
            assertTrue(report.hasChanges)

            val chapters = data.chapterRepository.getChapterByMangaId(manga.id)
            assertEquals(3, chapters.size)
            assertTrue(chapters.all { !it.read }, "new chapters must be unread: $chapters")
            assertTrue(chapters.all { it.lastPageRead == 0L }, "new chapters start at page 0")
            assertEquals(setOf(1.0, 2.0, 3.0), chapters.map { it.chapterNumber }.toSet())

            // The manga row is stamped so the UI can show "last checked".
            val refreshed = data.mangaRepository.getMangaById(manga.id)
            assertTrue(refreshed.lastUpdate > 0L)
            assertEquals(true, refreshed.initialized)
        }
    }

    @Test
    fun `checking twice is idempotent and creates no duplicate rows`(@TempDir dir: File) = runBlocking {
        withLayer(dir) { data ->
            val manga = insertManga(data, "https://ex.com/a", source = 100)
            val host = FakeSourceHost(listOf(TestFixtures.sourceDto("100"))).apply {
                details["https://ex.com/a"] = TestFixtures.mangaDto("100", "https://ex.com/a")
                chapters["https://ex.com/a"] = listOf(
                    TestFixtures.chapterDto("/chapter/1", "Chapter 1", 1f),
                    TestFixtures.chapterDto("/chapter/2", "Chapter 2", 2f),
                )
            }

            val first = data.libraryUpdateChecker(host).checkLibrary()
            val second = data.libraryUpdateChecker(host).checkLibrary()

            assertEquals(2, first.newChapters)
            assertEquals(0, second.newChapters)
            assertEquals(0, second.updatedChapters)
            assertEquals(0, second.mangaUpdated)
            assertEquals(1, second.succeeded)
            assertEquals(2, data.chapterRepository.getChapterByMangaId(manga.id).size)
        }
    }

    @Test
    fun `changed chapter metadata is updated in place and only new urls are inserted`(@TempDir dir: File) = runBlocking {
        withLayer(dir) { data ->
            val manga = insertManga(data, "https://ex.com/a", source = 100)
            data.chapterRepository.addAll(
                listOf(TestFixtures.chapter(manga.id, "/chapter/1", name = "Old title", number = 1.0)),
            )

            val host = FakeSourceHost(listOf(TestFixtures.sourceDto("100"))).apply {
                details["https://ex.com/a"] = TestFixtures.mangaDto("100", "https://ex.com/a")
                chapters["https://ex.com/a"] = listOf(
                    TestFixtures.chapterDto("/chapter/1", "Retitled chapter", 1f),
                    TestFixtures.chapterDto("/chapter/2", "Chapter 2", 2f),
                )
            }

            val report = data.libraryUpdateChecker(host).checkLibrary()

            assertEquals(1, report.newChapters, "only /chapter/2 is new")
            assertEquals(1, report.updatedChapters, "/chapter/1 changed its name")

            val chapters = data.chapterRepository.getChapterByMangaId(manga.id)
            assertEquals(2, chapters.size, "no duplicate row for /chapter/1")
            assertEquals("Retitled chapter", chapters.first { it.url == "/chapter/1" }.name)
        }
    }

    @Test
    fun `duplicate chapter urls from a source are collapsed`(@TempDir dir: File) = runBlocking {
        withLayer(dir) { data ->
            val manga = insertManga(data, "https://ex.com/a", source = 100)
            val host = FakeSourceHost(listOf(TestFixtures.sourceDto("100"))).apply {
                details["https://ex.com/a"] = TestFixtures.mangaDto("100", "https://ex.com/a")
                chapters["https://ex.com/a"] = listOf(
                    TestFixtures.chapterDto("/chapter/1", "Chapter 1", 1f),
                    TestFixtures.chapterDto("/chapter/1", "Chapter 1 duplicate", 1f),
                )
            }

            val report = data.libraryUpdateChecker(host).checkLibrary()

            assertEquals(1, report.newChapters)
            assertEquals(1, data.chapterRepository.getChapterByMangaId(manga.id).size)
        }
    }

    @Test
    fun `a failing source does not abort the batch`(@TempDir dir: File) = runBlocking {
        withLayer(dir) { data ->
            insertManga(data, "https://ex.com/a", source = 100, title = "Alpha")
            insertManga(data, "https://ex.com/b", source = 200, title = "Beta")

            val host = FakeSourceHost(
                listOf(TestFixtures.sourceDto("100"), TestFixtures.sourceDto("200")),
            ).apply {
                details["https://ex.com/a"] = TestFixtures.mangaDto("100", "https://ex.com/a", "Alpha")
                chapters["https://ex.com/a"] = listOf(TestFixtures.chapterDto("/a/1", "Chapter 1", 1f))
                details["https://ex.com/b"] = TestFixtures.mangaDto("200", "https://ex.com/b", "Beta")
                chapterErrors["https://ex.com/b"] = SourceHostException("network timeout talking to source")
            }

            val report = data.libraryUpdateChecker(host).checkLibrary()

            assertEquals(2, report.mangaChecked)
            assertEquals(1, report.mangaUpdated)
            assertEquals(1, report.newChapters, "only Alpha contributed chapters")
            assertEquals(1, report.failed, "Beta failed but was recorded")
            assertEquals(1, report.succeeded, "Alpha still succeeded")
            assertEquals(2, host.mangaDetailsCalls, "both mangas were visited")

            val beta = report.entries.first { it.title == "Beta" }
            assertEquals(MangaUpdateStatus.FAILED, beta.status)
            assertNotNull(beta.error)
            assertTrue(beta.error!!.contains("network timeout"))
        }
    }

    @Test
    fun `a missing source is reported as unavailable instead of failing the batch`(@TempDir dir: File) = runBlocking {
        withLayer(dir) { data ->
            insertManga(data, "https://ex.com/a", source = 300, title = "Orphan")

            val host = FakeSourceHost(listOf(TestFixtures.sourceDto("100")))

            val report = data.libraryUpdateChecker(host).checkLibrary()

            assertEquals(1, report.mangaChecked)
            assertEquals(1, report.skipped)
            assertEquals(0, report.failed)
            assertEquals(MangaUpdateStatus.SOURCE_UNAVAILABLE, report.entries.single().status)
            assertTrue(report.entries.single().error!!.contains("not installed"))
            assertEquals(0, host.mangaDetailsCalls, "no call for a source the host does not have")
        }
    }

    @Test
    fun `a manga removed from its source is reported as gone`(@TempDir dir: File) = runBlocking {
        withLayer(dir) { data ->
            insertManga(data, "https://ex.com/deleted", source = 100)

            val host = FakeSourceHost(listOf(TestFixtures.sourceDto("100"))).apply {
                detailErrors["https://ex.com/deleted"] = SourceHostException("HTTP 404 Not Found")
            }

            val report = data.libraryUpdateChecker(host).checkLibrary()

            assertEquals(1, report.mangaChecked)
            assertEquals(1, report.failed)
            assertEquals(MangaUpdateStatus.MANGA_GONE, report.entries.single().status)
            assertTrue(report.entries.single().error!!.contains("404"))
        }
    }

    @Test
    fun `an unreachable host marks every manga unavailable`(@TempDir dir: File) = runBlocking {
        withLayer(dir) { data ->
            insertManga(data, "https://ex.com/a", source = 100)
            insertManga(data, "https://ex.com/b", source = 100)

            val host = FakeSourceHost(emptyList()).apply {
                listSourcesError = SourceHostException("host pipe broken")
            }

            val report = data.libraryUpdateChecker(host).checkLibrary()

            assertEquals(2, report.mangaChecked)
            assertEquals(2, report.skipped)
            assertEquals(0, report.newChapters)
            assertTrue(report.entries.all { it.status == MangaUpdateStatus.SOURCE_UNAVAILABLE })
            assertTrue(report.entries.all { it.error!!.contains("extension host unavailable") })
        }
    }

    @Test
    fun `only shelf mangas are checked, not every manga row`(@TempDir dir: File) = runBlocking {
        withLayer(dir) { data ->
            data.mangaRepository.insertNetworkManga(
                listOf(TestFixtures.manga(url = "https://ex.com/not-favorite", source = 100, favorite = false)),
            )
            insertManga(data, "https://ex.com/a", source = 100)

            val host = FakeSourceHost(listOf(TestFixtures.sourceDto("100"))).apply {
                details["https://ex.com/a"] = TestFixtures.mangaDto("100", "https://ex.com/a")
                chapters["https://ex.com/a"] = listOf(TestFixtures.chapterDto("/a/1", "Chapter 1", 1f))
            }

            val report = data.libraryUpdateChecker(host).checkLibrary()

            assertEquals(1, report.mangaChecked)
            assertEquals(listOf("Test Manga"), report.entries.map { it.title })
            assertEquals(1, report.newChapters)
        }
    }
}
