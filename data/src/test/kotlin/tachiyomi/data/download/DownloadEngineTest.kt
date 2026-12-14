package tachiyomi.data.download

import app.shiori.sourcehost.api.SourceHostException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.ShioriDataLayer
import tachiyomi.data.TestFixtures
import tachiyomi.data.updates.FakeSourceHost
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import java.io.File

/**
 * T12 acceptance for the download engine.
 *
 * Real SQLite (queue persistence) + real files (atomic page writes) + a scriptable
 * [FakeSourceHost] standing in for the IPC host. Covers the acceptance list:
 * three chapters complete with exact bytes, cancel leaves no partial file and resumes, restart
 * resumes without redownloading completed chapters, a deleted page is the only one refetched,
 * concurrency 1 vs 3, plus failure classification and pause/resume.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DownloadEngineTest {

    private val sourceId = 100L

    @BeforeAll
    fun registerInjekt() = TestFixtures.ensureInjekt()

    // --- fixtures -----------------------------------------------------------------------------

    private suspend fun insertLibrary(
        data: ShioriDataLayer,
        chapterCount: Int,
        title: String = "One Piece",
    ): Pair<Manga, List<Chapter>> {
        val manga = data.mangaRepository.insertNetworkManga(
            listOf(TestFixtures.manga("https://ex.com/manga", source = sourceId, title = title)),
        ).single()
        val chapters = data.chapterRepository.addAll(
            (1..chapterCount).map { index ->
                TestFixtures.chapter(
                    mangaId = manga.id,
                    url = "/chapter/$index",
                    name = "Chapter $index",
                    number = index.toDouble(),
                )
            },
        )
        return manga to chapters
    }

    private fun configureHost(
        host: FakeSourceHost,
        chapters: List<Chapter>,
        pagesPerChapter: Int,
        imageDelayMillis: Long = 0,
    ) {
        host.imageDelayMillis = imageDelayMillis
        chapters.forEachIndexed { chapterIndex, chapter ->
            val pages = (0 until pagesPerChapter).map { pageIndex ->
                TestFixtures.pageDto(pageIndex, "/img/$chapterIndex/$pageIndex", chapter.id.toInt())
            }
            host.pages[chapter.url] = pages
            pages.forEach { page ->
                host.images[page.url] = "chapter-$chapterIndex-page-${page.index}-".repeat(40).toByteArray()
            }
        }
    }

    private suspend fun awaitState(
        engine: DownloadEngine,
        chapterId: Long,
        state: DownloadState,
        timeoutMillis: Long = 30_000,
    ) {
        withTimeout(timeoutMillis) {
            while (true) {
                if (engine.statusOf(chapterId)?.state == state) return@withTimeout
                delay(10)
            }
        }
    }

    private fun downloadsDir(dir: File): File = File(dir, "downloads")

    // --- tests --------------------------------------------------------------------------------

    @Test
    fun `enqueue three chapters downloads every page with exact bytes`(@TempDir dir: File) = runBlocking {
        val data = TestFixtures.openDataLayer(dir)
        val (manga, chapters) = insertLibrary(data, chapterCount = 3)
        val host = FakeSourceHost(listOf(TestFixtures.sourceDto(sourceId.toString())))
        configureHost(host, chapters, pagesPerChapter = 3)

        val engine = data.downloadEngine(host, downloadsDir(dir), concurrency = 3)
        try {
            val queued = engine.enqueue(chapters.map { TestFixtures.downloadChapter(manga, it) })
            assertEquals(3, queued)

            engine.awaitIdle(60_000)

            val snapshot = engine.snapshot.value
            assertEquals(3, snapshot.completed)
            assertEquals(0, snapshot.errors)
            assertEquals(0, snapshot.active)

            chapters.forEachIndexed { chapterIndex, chapter ->
                assertTrue(engine.isDownloaded(chapter.id), "chapter ${chapter.id} should be complete")
                val pages = engine.downloadedPages(chapter.id)
                assertEquals(3, pages.size)
                pages.forEach { page ->
                    val expected = host.images["/img/$chapterIndex/${page.index}"]!!
                    assertEquals(expected.size.toLong(), page.size, "page ${page.index} size")
                    assertArrayEquals(expected, page.file.readBytes())
                }
            }

            val downloaded = engine.downloadedChapter(chapters[0].id)!!
            assertTrue(downloaded.directory.isDirectory)
            assertTrue(downloaded.directory.path.replace('\\', '/').contains("/downloads/$sourceId/"))
        } finally {
            engine.close()
            data.close()
        }
    }

    @Test
    fun `cancel mid chapter leaves no partial files and resumes`(@TempDir dir: File) = runBlocking {
        val data = TestFixtures.openDataLayer(dir)
        val (manga, chapters) = insertLibrary(data, chapterCount = 1)
        val chapter = chapters.single()
        val host = FakeSourceHost(listOf(TestFixtures.sourceDto(sourceId.toString())))
        configureHost(host, chapters, pagesPerChapter = 5, imageDelayMillis = 80)

        val engine = data.downloadEngine(host, downloadsDir(dir), concurrency = 1)
        try {
            engine.enqueue(listOf(TestFixtures.downloadChapter(manga, chapter)))
            awaitState(engine, chapter.id, DownloadState.DOWNLOADING)

            // Let at least one page land, then cancel while the next one is in flight.
            withTimeout(10_000) {
                while (host.imageRequests.isEmpty()) delay(5)
            }
            engine.cancel(chapter.id)
            awaitState(engine, chapter.id, DownloadState.CANCELED)

            val directory = engine.downloadedChapter(chapter.id)?.directory
            assertNotNull(directory, "pages written before cancel stay on disk")
            val files = directory!!.listFiles().orEmpty()
            assertTrue(files.none { it.name.endsWith(".tmp") }, "no .tmp leftovers: ${files.map { it.name }}")
            files.filter { it.name.startsWith(DownloadPaths.PAGE_PREFIX) }.forEach { file ->
                assertTrue(file.length() > 0, "no zero-length page: ${file.name}")
            }

            // Re-enqueue: only the missing pages are fetched, every page ends up on disk once.
            assertEquals(1, engine.enqueue(listOf(TestFixtures.downloadChapter(manga, chapter))))
            engine.awaitIdle(60_000)

            assertEquals(DownloadState.COMPLETED, engine.statusOf(chapter.id)!!.state)
            assertEquals(5, engine.downloadedPages(chapter.id).size)
            assertEquals(5, host.imageRequests.distinct().size, "each page fetched at most once after resume")
        } finally {
            engine.close()
            data.close()
        }
    }

    @Test
    fun `restart resumes unfinished chapters and does not redownload completed ones`(@TempDir dir: File) = runBlocking {
        val downloads = downloadsDir(dir)

        var data = TestFixtures.openDataLayer(dir)
        val (manga, chapters) = insertLibrary(data, chapterCount = 2)
        val host1 = FakeSourceHost(listOf(TestFixtures.sourceDto(sourceId.toString())))
        configureHost(host1, chapters, pagesPerChapter = 4, imageDelayMillis = 40)

        val engine1 = data.downloadEngine(host1, downloads, concurrency = 1)
        try {
            engine1.enqueue(chapters.map { TestFixtures.downloadChapter(manga, it) })
            // First chapter completes; the second is still queued/downloading when the "process dies".
            awaitState(engine1, chapters[0].id, DownloadState.COMPLETED, 60_000)
            engine1.close()
        } finally {
            data.close()
        }
        delay(150)

        data = TestFixtures.openDataLayer(dir)
        val host2 = FakeSourceHost(listOf(TestFixtures.sourceDto(sourceId.toString())))
        configureHost(host2, chapters, pagesPerChapter = 4)
        val engine2 = data.downloadEngine(host2, downloads, concurrency = 1)
        try {
            assertEquals(1, engine2.restore(), "the unfinished chapter must be restored")
            engine2.awaitIdle(60_000)

            assertEquals(DownloadState.COMPLETED, engine2.statusOf(chapters[0].id)!!.state)
            assertEquals(DownloadState.COMPLETED, engine2.statusOf(chapters[1].id)!!.state)
            assertEquals(4, engine2.downloadedPages(chapters[0].id).size)
            assertEquals(4, engine2.downloadedPages(chapters[1].id).size)

            // The completed chapter was not downloaded again after the restart.
            assertTrue(
                host2.imageRequests.none { it.startsWith("/img/0/") },
                "completed chapter refetched after restart: ${host2.imageRequests}",
            )
        } finally {
            engine2.close()
            data.close()
        }
    }

    @Test
    fun `deleting one page then re-enqueue only downloads that page`(@TempDir dir: File) = runBlocking {
        val data = TestFixtures.openDataLayer(dir)
        val (manga, chapters) = insertLibrary(data, chapterCount = 1)
        val chapter = chapters.single()
        val host = FakeSourceHost(listOf(TestFixtures.sourceDto(sourceId.toString())))
        configureHost(host, chapters, pagesPerChapter = 5)

        val engine = data.downloadEngine(host, downloadsDir(dir), concurrency = 1)
        try {
            engine.enqueue(listOf(TestFixtures.downloadChapter(manga, chapter)))
            engine.awaitIdle(60_000)
            assertTrue(engine.isDownloaded(chapter.id))

            val pages = engine.downloadedPages(chapter.id)
            val victim = pages.first { it.index == 2 }
            assertTrue(victim.file.delete(), "delete page 2")
            assertFalse(engine.isDownloaded(chapter.id), "missing page makes the chapter incomplete")

            val requestsBefore = host.imageRequests.size
            assertEquals(1, engine.enqueue(listOf(TestFixtures.downloadChapter(manga, chapter))))
            engine.awaitIdle(60_000)

            val newRequests = host.imageRequests.drop(requestsBefore)
            assertEquals(listOf("/img/0/2"), newRequests, "only the deleted page is fetched again")
            assertEquals(5, engine.downloadedPages(chapter.id).size)
            assertTrue(engine.isDownloaded(chapter.id))
        } finally {
            engine.close()
            data.close()
        }
    }

    @Test
    fun `concurrency 1 serializes image downloads`(@TempDir dir: File) = runBlocking {
        val data = TestFixtures.openDataLayer(dir)
        val (manga, chapters) = insertLibrary(data, chapterCount = 3)
        val host = FakeSourceHost(listOf(TestFixtures.sourceDto(sourceId.toString())))
        configureHost(host, chapters, pagesPerChapter = 2, imageDelayMillis = 25)

        val engine = data.downloadEngine(host, downloadsDir(dir), concurrency = 1)
        try {
            engine.enqueue(chapters.map { TestFixtures.downloadChapter(manga, it) })
            engine.awaitIdle(60_000)

            assertEquals(1, engine.snapshot.value.concurrency)
            assertEquals(1, host.maxConcurrentImages, "concurrency=1 must never overlap image downloads")
            assertEquals(3, engine.snapshot.value.completed)
        } finally {
            engine.close()
            data.close()
        }
    }

    @Test
    fun `concurrency 3 downloads multiple chapters in parallel`(@TempDir dir: File) = runBlocking {
        val data = TestFixtures.openDataLayer(dir)
        val (manga, chapters) = insertLibrary(data, chapterCount = 3)
        val host = FakeSourceHost(listOf(TestFixtures.sourceDto(sourceId.toString())))
        configureHost(host, chapters, pagesPerChapter = 3, imageDelayMillis = 40)

        val engine = data.downloadEngine(host, downloadsDir(dir), concurrency = 3)
        try {
            engine.enqueue(chapters.map { TestFixtures.downloadChapter(manga, it) })
            engine.awaitIdle(60_000)

            assertEquals(3, engine.snapshot.value.concurrency)
            assertTrue(host.maxConcurrentImages <= 3, "must respect the limit: ${host.maxConcurrentImages}")
            assertTrue(host.maxConcurrentImages >= 2, "three chapters should overlap: ${host.maxConcurrentImages}")
            assertEquals(3, engine.snapshot.value.completed)
        } finally {
            engine.close()
            data.close()
        }
    }

    @Test
    fun `pausing holds the queue and resuming finishes it`(@TempDir dir: File) = runBlocking {
        val data = TestFixtures.openDataLayer(dir)
        val (manga, chapters) = insertLibrary(data, chapterCount = 2)
        val host = FakeSourceHost(listOf(TestFixtures.sourceDto(sourceId.toString())))
        configureHost(host, chapters, pagesPerChapter = 2)

        val engine = data.downloadEngine(host, downloadsDir(dir), concurrency = 2)
        try {
            engine.pause()
            engine.enqueue(chapters.map { TestFixtures.downloadChapter(manga, it) })
            delay(300)

            assertTrue(engine.snapshot.value.paused)
            assertEquals(2, engine.snapshot.value.queuing, "paused queue must not start")
            assertEquals(0, host.pageListRequests.size, "no source calls while paused")

            engine.resume()
            engine.awaitIdle(60_000)

            assertFalse(engine.snapshot.value.paused)
            assertEquals(2, engine.snapshot.value.completed)
        } finally {
            engine.close()
            data.close()
        }
    }

    @Test
    fun `host failure is source unavailable and does not stop other chapters`(@TempDir dir: File) = runBlocking {
        val data = TestFixtures.openDataLayer(dir)
        val (manga, chapters) = insertLibrary(data, chapterCount = 2)
        val host = FakeSourceHost(listOf(TestFixtures.sourceDto(sourceId.toString())))
        configureHost(host, chapters, pagesPerChapter = 3)
        host.imageErrors["/img/0/1"] = SourceHostException("扩展宿主已断开：下一次请求会自动重启")

        val engine = data.downloadEngine(host, downloadsDir(dir), concurrency = 2)
        try {
            engine.enqueue(chapters.map { TestFixtures.downloadChapter(manga, it) })
            engine.awaitIdle(60_000)

            val failed = engine.statusOf(chapters[0].id)!!
            assertEquals(DownloadState.ERROR, failed.state)
            assertEquals(DownloadErrorKind.SOURCE_UNAVAILABLE, failed.errorKind)
            assertNotNull(failed.errorMessage)

            val ok = engine.statusOf(chapters[1].id)!!
            assertEquals(DownloadState.COMPLETED, ok.state, "a failing chapter must not stop the queue")
        } finally {
            engine.close()
            data.close()
        }
    }

    @Test
    fun `unwritable downloads path is classified as storage`(@TempDir dir: File) = runBlocking {
        val data = TestFixtures.openDataLayer(dir)
        val (manga, chapters) = insertLibrary(data, chapterCount = 1)
        val chapter = chapters.single()
        val host = FakeSourceHost(listOf(TestFixtures.sourceDto(sourceId.toString())))
        configureHost(host, chapters, pagesPerChapter = 2)

        // Make the downloads root a file so directory creation/writes cannot succeed.
        val bogusRoot = File(dir, "downloads")
        bogusRoot.writeText("not a directory")

        val engine = data.downloadEngine(host, bogusRoot, concurrency = 1)
        try {
            engine.enqueue(listOf(TestFixtures.downloadChapter(manga, chapter)))
            engine.awaitIdle(60_000)

            val row = engine.statusOf(chapter.id)!!
            assertEquals(DownloadState.ERROR, row.state)
            assertEquals(DownloadErrorKind.STORAGE, row.errorKind, "message: ${row.errorMessage}")
            assertFalse(engine.isDownloaded(chapter.id))
        } finally {
            engine.close()
            data.close()
        }
    }

    @Test
    fun `retry re-queues a failed chapter after the source recovers`(@TempDir dir: File) = runBlocking {
        val data = TestFixtures.openDataLayer(dir)
        val (manga, chapters) = insertLibrary(data, chapterCount = 1)
        val chapter = chapters.single()
        val host = FakeSourceHost(listOf(TestFixtures.sourceDto(sourceId.toString())))
        configureHost(host, chapters, pagesPerChapter = 2)
        host.imageErrors["/img/0/0"] = SourceHostException("read timed out")

        val engine = data.downloadEngine(host, downloadsDir(dir), concurrency = 1)
        try {
            engine.enqueue(listOf(TestFixtures.downloadChapter(manga, chapter)))
            engine.awaitIdle(60_000)

            val failed = engine.statusOf(chapter.id)!!
            assertEquals(DownloadState.ERROR, failed.state)
            assertEquals(DownloadErrorKind.NETWORK, failed.errorKind)

            host.imageErrors.clear()
            engine.retry(chapter.id)
            engine.awaitIdle(60_000)

            assertEquals(DownloadState.COMPLETED, engine.statusOf(chapter.id)!!.state)
            assertEquals(2, engine.downloadedPages(chapter.id).size)
            assertTrue(engine.isDownloaded(chapter.id))
        } finally {
            engine.close()
            data.close()
        }
    }

    @Test
    fun `remove deletes row and files`(@TempDir dir: File) = runBlocking {
        val data = TestFixtures.openDataLayer(dir)
        val (manga, chapters) = insertLibrary(data, chapterCount = 1)
        val chapter = chapters.single()
        val host = FakeSourceHost(listOf(TestFixtures.sourceDto(sourceId.toString())))
        configureHost(host, chapters, pagesPerChapter = 2)

        val engine = data.downloadEngine(host, downloadsDir(dir), concurrency = 1)
        try {
            engine.enqueue(listOf(TestFixtures.downloadChapter(manga, chapter)))
            engine.awaitIdle(60_000)
            val directory = engine.downloadedChapter(chapter.id)!!.directory

            engine.remove(chapter.id)

            assertEquals(null, engine.statusOf(chapter.id))
            assertFalse(directory.exists())
            assertFalse(engine.isDownloaded(chapter.id))
        } finally {
            engine.close()
            data.close()
        }
    }
}
