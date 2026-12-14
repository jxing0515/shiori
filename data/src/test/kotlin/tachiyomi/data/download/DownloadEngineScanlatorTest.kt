package tachiyomi.data.download

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Chapter directory naming through the real download engine (PLAN §4.3, aligned with Komikku
 * `DownloadProvider`):
 *
 *  - a new download uses `<scanlator>_<chapterName>-<chapterId>` and is read back from that path;
 *  - a legacy `<chapterName>-<chapterId>` directory is read in place, never renamed/deleted, and
 *    its pages are not fetched again;
 *  - when both generations exist the current one wins;
 *  - a chapter without scanlator keeps exactly the old name;
 *  - a Komikku-style `<name>.cbz` chapter is read (entries extracted in page order) without
 *    touching the source host.
 *
 * Real SQLite + real files + scriptable [FakeSourceHost]; only the extension host is fake.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DownloadEngineScanlatorTest {

    private val sourceId = 100L

    @BeforeAll
    fun registerInjekt() = TestFixtures.ensureInjekt()

    // --- fixtures -----------------------------------------------------------------------------

    private suspend fun insertLibrary(
        data: ShioriDataLayer,
        name: String,
        scanlator: String?,
    ): Pair<Manga, Chapter> {
        val manga = data.mangaRepository.insertNetworkManga(
            listOf(TestFixtures.manga("https://ex.com/manga", source = sourceId, title = "One Piece")),
        ).single()
        val chapter = data.chapterRepository.addAll(
            listOf(
                TestFixtures.chapter(
                    mangaId = manga.id,
                    url = "/chapter/1",
                    name = name,
                    scanlator = scanlator,
                ),
            ),
        ).single()
        return manga to chapter
    }

    private fun configureHost(host: FakeSourceHost, chapter: Chapter, pagesPerChapter: Int) {
        val pages = (0 until pagesPerChapter).map { index ->
            TestFixtures.pageDto(index, "/img/${chapter.id}/$index", chapter.id.toInt())
        }
        host.pages[chapter.url] = pages
        pages.forEachIndexed { index, page ->
            host.images[page.url] = "page-$index-".repeat(20).toByteArray()
        }
    }

    private fun writePages(directory: File, count: Int, prefix: String) {
        directory.mkdirs()
        repeat(count) { index ->
            DownloadPaths.writeAtomically(
                File(directory, DownloadPaths.pageFileName(index, "image/jpeg")),
                "$prefix-$index".toByteArray(),
            )
        }
    }

    private fun writeCbz(target: File, entries: Map<String, ByteArray>) {
        target.parentFile?.mkdirs()
        ZipOutputStream(target.outputStream()).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    // --- tests --------------------------------------------------------------------------------

    @Test
    fun `new download uses the scanlator name and reads back through the same path after a restart`(
        @TempDir dir: File,
    ) = runBlocking {
        val downloadsRoot = File(dir, "downloads")
        val archiveCache = File(dir, "archive-cache")
        val host = FakeSourceHost(listOf(TestFixtures.sourceDto(sourceId.toString())))

        var data = TestFixtures.openDataLayer(dir)
        val (manga, chapter) = insertLibrary(data, name = "第 1 话", scanlator = "汉化组")
        configureHost(host, chapter, pagesPerChapter = 3)
        val request = TestFixtures.downloadChapter(manga, chapter)

        val writtenDirectory: File
        val engine = data.downloadEngine(host, downloadsRoot, concurrency = 2, archiveCacheRoot = archiveCache)
        try {
            assertEquals(1, engine.enqueue(listOf(request)))
            engine.awaitIdle(60_000)

            val row = engine.statusOf(chapter.id)!!
            assertEquals(DownloadState.COMPLETED, row.state)
            writtenDirectory = File(row.directory!!)
            assertEquals("汉化组_第 1 话-${chapter.id}", writtenDirectory.name)
            assertTrue(writtenDirectory.isDirectory)

            // Write -> read through the same resolved path.
            val downloaded = engine.downloadedChapter(chapter.id)!!
            assertEquals(writtenDirectory, downloaded.directory)
            assertEquals(3, downloaded.pages.size)
            downloaded.pages.forEach { page ->
                assertArrayEquals("page-${page.index}-".repeat(20).toByteArray(), page.file.readBytes())
            }

            // The legacy name was not created as a side effect of the new write.
            assertFalse(
                File(
                    writtenDirectory.parentFile,
                    DownloadPaths.legacyChapterDirName("第 1 话", chapter.id),
                ).exists(),
            )
        } finally {
            engine.close()
            data.close()
        }

        // "Restart": a fresh data layer + engine reads the same path and refetches nothing.
        data = TestFixtures.openDataLayer(dir)
        val hostAgain = FakeSourceHost(listOf(TestFixtures.sourceDto(sourceId.toString())))
        configureHost(hostAgain, chapter, pagesPerChapter = 3)
        val engineAgain =
            data.downloadEngine(hostAgain, downloadsRoot, concurrency = 2, archiveCacheRoot = archiveCache)
        try {
            assertEquals(
                0,
                engineAgain.enqueue(listOf(request)),
                "a completed chapter must not be queued again",
            )
            val downloaded = engineAgain.downloadedChapter(chapter.id)!!
            assertEquals(writtenDirectory, downloaded.directory)
            assertEquals(3, downloaded.pages.size)
            assertTrue(
                hostAgain.imageRequests.isEmpty(),
                "no page may be fetched again after restart: ${hostAgain.imageRequests}",
            )
        } finally {
            engineAgain.close()
            data.close()
        }
    }

    @Test
    fun `legacy directory is read in place and its pages are not downloaded again`(
        @TempDir dir: File,
    ) = runBlocking {
        val downloadsRoot = File(dir, "downloads")
        val data = TestFixtures.openDataLayer(dir)
        val (manga, chapter) = insertLibrary(data, name = "第 1 话", scanlator = "汉化组")
        val host = FakeSourceHost(listOf(TestFixtures.sourceDto(sourceId.toString())))
        configureHost(host, chapter, pagesPerChapter = 3)

        // Downloaded by an older Shiori: no scanlator segment, no scanlator in the name, and the
        // download queue was lost/restored without it (a backup never contains downloads).
        val mangaDir = DownloadPaths.mangaDir(downloadsRoot, sourceId, manga.title, manga.id)
        val legacyDirectory = File(mangaDir, DownloadPaths.legacyChapterDirName("第 1 话", chapter.id))
        writePages(legacyDirectory, count = 3, prefix = "old")

        val engine = data.downloadEngine(
            host,
            downloadsRoot,
            concurrency = 2,
            archiveCacheRoot = File(dir, "archive-cache"),
        )
        try {
            assertEquals(1, engine.enqueue(listOf(TestFixtures.downloadChapter(manga, chapter))))
            engine.awaitIdle(60_000)

            val row = engine.statusOf(chapter.id)!!
            assertEquals(DownloadState.COMPLETED, row.state)
            assertEquals(legacyDirectory.path, row.directory)

            assertTrue(
                host.imageRequests.isEmpty(),
                "pages already on disk must not be downloaded again: ${host.imageRequests}",
            )

            val downloaded = engine.downloadedChapter(chapter.id)!!
            assertEquals(legacyDirectory, downloaded.directory)
            assertEquals(3, downloaded.pages.size)
            assertEquals("old-0", downloaded.pages.first().file.readText())

            // Never renamed, never duplicated under the current name.
            assertTrue(legacyDirectory.isDirectory)
            assertEquals(3, legacyDirectory.listFiles().orEmpty().count { it.name.startsWith(DownloadPaths.PAGE_PREFIX) })
            assertFalse(
                File(mangaDir, DownloadPaths.chapterDirName("第 1 话", "汉化组", chapter.id)).exists(),
                "the legacy directory must not be re-created under the new name",
            )
        } finally {
            engine.close()
            data.close()
        }
    }

    @Test
    fun `current directory wins when both generations exist`(@TempDir dir: File) = runBlocking {
        val downloadsRoot = File(dir, "downloads")
        val data = TestFixtures.openDataLayer(dir)
        val (manga, chapter) = insertLibrary(data, name = "第 1 话", scanlator = "汉化组")
        val host = FakeSourceHost(listOf(TestFixtures.sourceDto(sourceId.toString())))
        configureHost(host, chapter, pagesPerChapter = 3)

        val mangaDir = DownloadPaths.mangaDir(downloadsRoot, sourceId, manga.title, manga.id)
        val legacyDirectory = File(mangaDir, DownloadPaths.legacyChapterDirName("第 1 话", chapter.id))
        val currentDirectory = File(mangaDir, DownloadPaths.chapterDirName("第 1 话", "汉化组", chapter.id))
        writePages(legacyDirectory, count = 3, prefix = "old")
        writePages(currentDirectory, count = 3, prefix = "new")

        val engine = data.downloadEngine(
            host,
            downloadsRoot,
            concurrency = 2,
            archiveCacheRoot = File(dir, "archive-cache"),
        )
        try {
            engine.enqueue(listOf(TestFixtures.downloadChapter(manga, chapter)))
            engine.awaitIdle(60_000)

            assertEquals(currentDirectory.path, engine.statusOf(chapter.id)!!.directory)
            assertTrue(host.imageRequests.isEmpty())
            val downloaded = engine.downloadedChapter(chapter.id)!!
            assertEquals(currentDirectory, downloaded.directory)
            assertEquals("new-0", downloaded.pages.first().file.readText())
            assertTrue(legacyDirectory.isDirectory, "the unused legacy directory is left alone")
        } finally {
            engine.close()
            data.close()
        }
    }

    @Test
    fun `chapter without scanlator keeps exactly the legacy-shaped name`(@TempDir dir: File) = runBlocking {
        val downloadsRoot = File(dir, "downloads")
        val data = TestFixtures.openDataLayer(dir)
        val (manga, chapter) = insertLibrary(data, name = "Chapter 1", scanlator = null)
        val host = FakeSourceHost(listOf(TestFixtures.sourceDto(sourceId.toString())))
        configureHost(host, chapter, pagesPerChapter = 2)

        val engine = data.downloadEngine(
            host,
            downloadsRoot,
            concurrency = 2,
            archiveCacheRoot = File(dir, "archive-cache"),
        )
        try {
            engine.enqueue(listOf(TestFixtures.downloadChapter(manga, chapter)))
            engine.awaitIdle(60_000)

            val directory = File(engine.statusOf(chapter.id)!!.directory!!)
            assertEquals("Chapter 1-${chapter.id}", directory.name)
            assertEquals(
                DownloadPaths.legacyChapterDirName("Chapter 1", chapter.id),
                directory.name,
                "no scanlator means no separator and no empty segment",
            )
            assertEquals(2, engine.downloadedPages(chapter.id).size)
        } finally {
            engine.close()
            data.close()
        }
    }

    @Test
    fun `chapter stored as cbz is read in page order without downloading`(@TempDir dir: File) = runBlocking {
        val downloadsRoot = File(dir, "downloads")
        val archiveCache = File(dir, "archive-cache")
        val data = TestFixtures.openDataLayer(dir)
        val (manga, chapter) = insertLibrary(data, name = "第 1 话", scanlator = "汉化组")
        val host = FakeSourceHost(listOf(TestFixtures.sourceDto(sourceId.toString())))
        configureHost(host, chapter, pagesPerChapter = 3)

        // A Komikku-style chapter: `<name>.cbz`, image entries plus archive junk.
        val mangaDir = DownloadPaths.mangaDir(downloadsRoot, sourceId, manga.title, manga.id)
        val archive = File(
            mangaDir,
            "${DownloadPaths.chapterDirName("第 1 话", "汉化组", chapter.id)}.cbz",
        )
        writeCbz(
            archive,
            linkedMapOf(
                "page-1.jpg" to "one".toByteArray(),
                "notes.txt" to "not a page".toByteArray(),
                "page-10.jpg" to "ten".toByteArray(),
                "__MACOSX/._page-2.jpg" to "junk".toByteArray(),
                "page-2.jpg" to "two".toByteArray(),
            ),
        )
        val archiveBytes = archive.readBytes()

        val engine = data.downloadEngine(host, downloadsRoot, concurrency = 2, archiveCacheRoot = archiveCache)
        try {
            assertEquals(1, engine.enqueue(listOf(TestFixtures.downloadChapter(manga, chapter))))
            engine.awaitIdle(60_000)

            val row = engine.statusOf(chapter.id)!!
            assertEquals(DownloadState.COMPLETED, row.state)
            assertEquals(archive.path, row.directory)
            assertTrue(engine.isDownloaded(chapter.id), "an archive with pages is downloaded")
            assertTrue(
                host.pageListRequests.isEmpty() && host.imageRequests.isEmpty(),
                "an archive chapter must not call the source host",
            )

            val downloaded = engine.downloadedChapter(chapter.id)!!
            assertEquals(archive, downloaded.directory)
            assertEquals(3, downloaded.pages.size, "only image entries are pages")
            // Case-insensitive natural order: page-1 < page-2 < page-10.
            assertEquals("one", downloaded.pages[0].file.readText())
            assertEquals("two", downloaded.pages[1].file.readText())
            assertEquals("ten", downloaded.pages[2].file.readText())
            assertTrue(
                downloaded.pages.all { it.file.toPath().startsWith(archiveCache.toPath()) },
                "archive pages are extracted into the archive cache: ${downloaded.pages.map { it.file }}",
            )

            // The archive is read-only from Shiori's side: never rewritten.
            assertArrayEquals(archiveBytes, archive.readBytes())
        } finally {
            engine.close()
            data.close()
        }
    }
}
