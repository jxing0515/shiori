package app.shiori.desktop.reader

import app.shiori.desktop.e2e.FakeSourceHost
import app.shiori.desktop.source.ChapterOfflineException
import app.shiori.desktop.source.ExtensionCatalogue
import app.shiori.desktop.source.ExtensionChapterPageSource
import app.shiori.desktop.source.MissingPageUrls
import app.shiori.desktop.source.OfflineFirstChapterPageSource
import app.shiori.desktop.source.SourceKeys
import app.shiori.desktop.source.SqlChapterIdResolver
import coil3.PlatformContext
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.ShioriDataLayer
import tachiyomi.data.download.DownloadChapter
import tachiyomi.data.download.DownloadEngine
import tachiyomi.data.download.DownloadPaths
import tachiyomi.data.download.DownloadState
import java.io.File
import java.net.URI
import javax.imageio.ImageIO

/**
 * T13 acceptance — offline reading, at the page-source seam.
 *
 * Everything is real except the extension host: real SQLDelight database, real T12 download
 * engine writing real page files to disk, real Coil loader for the missing-page placeholder.
 * The host is [FakeSourceHost] and can be switched to "process gone" mid-test.
 *
 * Covered (the task's four acceptance points):
 *  1. a fully downloaded chapter stays readable with the host offline, without even calling it;
 *  2. an undownloaded chapter goes through the host exactly as before;
 *  3. partial download + offline: downloaded pages readable, missing pages an explicit error;
 *  4. locally deleted/replaced files degrade gracefully (host fallback online, placeholder offline);
 *  plus the "nothing at all" case surfacing as a typed error the reader already renders.
 */
class OfflineChapterPageSourceTest {

    @TempDir
    lateinit var dir: File

    private lateinit var data: ShioriDataLayer
    private lateinit var host: FakeSourceHost
    private lateinit var engine: DownloadEngine
    private lateinit var scope: CoroutineScope
    private lateinit var source: OfflineFirstChapterPageSource

    private var mangaId: Long = -1
    private var chapterId: Long = -1

    private val chapterUrl: String get() = host.chapterUrls[0]
    private val downloadsRoot: File get() = File(dir, "downloads")

    @BeforeEach
    fun setUp() = runBlocking {
        data = ShioriDataLayer.open(dir)
        data.registerInjekt()
        // T31: chapters carry a scanlator so every desktop download exercises the current
        // (Komikku-aligned) directory name; the legacy-directory test below relies on the
        // difference between the current and legacy names.
        host = FakeSourceHost(chapterScanlator = "汉化组")
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        engine = data.downloadEngine(host, downloadsRoot, concurrency = 2, scope = scope)

        // Mirror the manga + chapters into the database exactly like the detail screen does.
        val bridge = ReaderDataBridge(data, sourceKey = SourceKeys.resolver())
        ProgressAwareCatalogue(
            ExtensionCatalogue(host, extensionListStatus = "test"),
            bridge,
        ).details(host.sourceId, host.mangaUrl)

        val sourceKey = SourceKeys.of(host.sourceId)
        mangaId = requireNotNull(data.mangaRepository.getMangaByUrlAndSourceId(host.mangaUrl, sourceKey)).id
        chapterId = requireNotNull(
            data.chapterRepository.getChapterByUrlAndMangaId(chapterUrl, mangaId),
        ).id

        source = OfflineFirstChapterPageSource(
            remote = ExtensionChapterPageSource(host),
            downloads = engine,
            chapterIds = SqlChapterIdResolver(
                mangaRepository = data.mangaRepository,
                chapterRepository = data.chapterRepository,
                sourceKey = SourceKeys.resolver(),
            ),
        )
    }

    @AfterEach
    fun tearDown() {
        runCatching { engine.close() }
        runCatching { scope.cancel() }
        runCatching { data.close() }
        runCatching { host.close() }
    }

    // --- 1. full download + host gone ------------------------------------------------------

    @Test
    fun fullyDownloadedChapterReadsFromDiskWithoutTouchingTheHost() = runBlocking {
        downloadAll()
        val hostCallsBefore = host.pageListCalls

        host.offline = true
        val pages = source.pages(host.sourceId, host.mangaUrl, chapterUrl)

        assertEquals(host.pageCount, pages.size, "all downloaded pages must be listed")
        pages.forEachIndexed { index, page ->
            assertEquals(index, page.index)
            assertEquals(index + 1, page.number)
            assertTrue(
                page.url.startsWith("file:///"),
                "downloaded page must be a local file URL, was ${page.url}",
            )
            val file = File(URI(page.url))
            assertTrue(file.isFile, "page file must exist: $file")
            assertNotNull(ImageIO.read(file), "page must be a decodable image: $file")
        }
        assertEquals(
            hostCallsBefore,
            host.pageListCalls,
            "a complete download must not ask the (offline) host for pages",
        )
    }

    @Test
    fun deletedLastPageFallsBackToHostWhenOnline() = runBlocking {
        downloadAll()
        deletePage(index = host.pageCount - 1)

        host.offline = false
        val pages = source.pages(host.sourceId, host.mangaUrl, chapterUrl)

        assertEquals(host.pageCount, pages.size)
        pages.dropLast(1).forEach {
            assertTrue(it.url.startsWith("file:///"), "still-downloaded page should be local: ${it.url}")
        }
        assertTrue(
            pages.last().url.startsWith("shiori-host://"),
            "the deleted page must come from the host when it is reachable, was ${pages.last().url}",
        )
    }

    // --- 2. no download --------------------------------------------------------------------

    @Test
    fun undownloadedChapterGoesThroughTheHostAsBefore() = runBlocking {
        val pages = source.pages(host.sourceId, host.mangaUrl, host.chapterUrls[1])

        assertEquals(host.pageCount, pages.size)
        pages.forEach {
            assertTrue(
                it.url.startsWith("shiori-host://"),
                "an undownloaded chapter must use host URLs, was ${it.url}",
            )
        }
    }

    @Test
    fun chapterMissingFromTheDatabaseAlsoFallsBackToTheHost() = runBlocking {
        val unknownUrl = "test://manga/full-chain/chapter/not-in-db"
        val pages = source.pages(host.sourceId, host.mangaUrl, unknownUrl)

        assertEquals(host.pageCount, pages.size)
        assertTrue(pages.all { it.url.startsWith("shiori-host://") })
    }

    // --- 3. partial download + offline ------------------------------------------------------

    @Test
    fun partialDownloadOfflineKeepsReadablePagesAndMarksTheGap() = runBlocking {
        downloadAll()
        deletePage(index = 1)
        host.offline = true

        val pages = source.pages(host.sourceId, host.mangaUrl, chapterUrl)

        assertEquals(
            host.pageCount,
            pages.size,
            "a partial download must still expose the chapter's real page count",
        )
        pages.filterIndexed { index, _ -> index != 1 }.forEach {
            assertTrue(it.url.startsWith("file:///"), "readable page must be local, was ${it.url}")
            assertTrue(File(URI(it.url)).isFile)
        }

        val gap = pages[1]
        assertEquals(
            2,
            MissingPageUrls.parse(gap.url),
            "the missing page must be an explicit placeholder, was ${gap.url}",
        )
        assertEquals(chapterUrl, MissingPageUrls.chapterOf(gap.url), "the placeholder must name its chapter")
    }

    @Test
    fun missingPagePlaceholderFailsWithAReadableMessageInsteadOfHanging() {
        val url = MissingPageUrls.encode(chapterUrl, 3)
        val loader = ShioriImageLoaders.build(cacheDir = File(dir, "cache/images"))
        try {
            val result = runBlocking {
                loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(url).build())
            }
            assertTrue(result is ErrorResult, "missing page must fail, was $result")
            val message = (result as ErrorResult).throwable.message.orEmpty()
            assertTrue(
                message.contains("未下载") && message.contains("离线"),
                "the failure must explain the offline gap, was: $message",
            )
        } finally {
            loader.shutdown()
        }
    }

    @Test
    fun fullyDownloadedPagesDecodeThroughTheProductionCoilLoader() = runBlocking {
        downloadAll()
        host.offline = true
        val first = source.pages(host.sourceId, host.mangaUrl, chapterUrl).first()
        assertFalse(isMissingPageUrl(first.url), "a downloaded page must not be a placeholder")

        val loader = ShioriImageLoaders.build(cacheDir = File(dir, "cache/images"))
        try {
            val result = loader.execute(
                ImageRequest.Builder(PlatformContext.INSTANCE).data(first.url).build(),
            )
            assertTrue(result is SuccessResult, "local page must decode, was $result")
            assertEquals(300, (result as SuccessResult).image.width)
        } finally {
            loader.shutdown()
        }
    }

    // --- 4. deleted / replaced local files --------------------------------------------------

    @Test
    fun allPagesDeletedWithHostOfflineSurfacesATypedError() = runBlocking {
        downloadAll()
        chapterDirectory().listFiles().orEmpty()
            .filter { it.isFile }
            .forEach { assertTrue(it.delete(), "failed to delete $it") }
        host.offline = true

        assertThrows(ChapterOfflineException::class.java) {
            runBlocking { source.pages(host.sourceId, host.mangaUrl, chapterUrl) }
        }
    }

    @Test
    fun externallyReplacedPageFileStaysReadable() = runBlocking {
        downloadAll()
        val pageFile = chapterDirectory().listFiles().orEmpty()
            .first { DownloadPaths.pageIndex(it.name) == 0 }
        // Someone overwrote the page with a different (still valid) image.
        writePng(pageFile)
        host.offline = true

        val pages = source.pages(host.sourceId, host.mangaUrl, chapterUrl)
        assertEquals(host.pageCount, pages.size)
        val replaced = pages.first()
        assertTrue(replaced.url.startsWith("file:///"), "replaced page must still be local")
        assertNotNull(ImageIO.read(File(URI(replaced.url))), "replaced page must still decode")
    }

    // --- 5. legacy directory names (older Shiori) -------------------------------------------

    /**
     * A chapter downloaded before the scanlator segment existed lives in
     * `<chapterName>-<chapterId>`; a backup/restore drops the download queue but keeps the files.
     * Enqueueing it again must adopt that directory (no re-download, no rename) and the reader
     * must serve its pages with the host offline.
     */
    @Test
    fun legacyNamedDirectoryReadsOfflineInsteadOfBeingDownloadedAgain() = runBlocking {
        val sourceKey = SourceKeys.of(host.sourceId)
        val manga = requireNotNull(data.mangaRepository.getMangaByUrlAndSourceId(host.mangaUrl, sourceKey))
        val chapter = requireNotNull(data.chapterRepository.getChapterByUrlAndMangaId(chapterUrl, manga.id))

        val mangaDir = DownloadPaths.mangaDir(downloadsRoot, sourceKey, manga.title, manga.id)
        val legacyDirectory = File(
            mangaDir,
            DownloadPaths.legacyChapterDirName(host.chapterNames[0], chapter.id),
        )
        legacyDirectory.mkdirs()
        repeat(host.pageCount) { index ->
            writePng(File(legacyDirectory, DownloadPaths.pageFileName(index, "image/png")))
        }

        val imagesBefore = host.imageCalls
        assertEquals(
            1,
            engine.enqueue(
                listOf(
                    DownloadChapter(
                        chapterId = chapter.id,
                        mangaId = manga.id,
                        sourceId = sourceKey,
                        chapterUrl = chapterUrl,
                        chapterName = host.chapterNames[0],
                        mangaTitle = host.mangaTitle,
                    ),
                ),
            ),
        )
        engine.awaitIdle()

        assertEquals(imagesBefore, host.imageCalls, "existing legacy pages must not be downloaded again")
        val row = requireNotNull(engine.statusOf(chapter.id))
        assertEquals(DownloadState.COMPLETED, row.state)
        assertEquals(legacyDirectory.path, row.directory)
        assertFalse(
            File(
                mangaDir,
                DownloadPaths.chapterDirName(host.chapterNames[0], "汉化组", chapter.id),
            ).exists(),
            "the chapter must not be re-created under the new name",
        )

        host.offline = true
        val pages = source.pages(host.sourceId, host.mangaUrl, chapterUrl)
        assertEquals(host.pageCount, pages.size)
        pages.forEach { page ->
            assertTrue(page.url.startsWith("file:///"), "legacy page must be a local file: ${page.url}")
            assertTrue(
                File(URI(page.url)).toPath().startsWith(legacyDirectory.toPath()),
                "page must come from the legacy directory: ${page.url}",
            )
        }
    }

    // --- helpers ---------------------------------------------------------------------------

    private suspend fun downloadAll() {
        val queued = engine.enqueue(
            listOf(
                DownloadChapter(
                    chapterId = chapterId,
                    mangaId = mangaId,
                    sourceId = SourceKeys.of(host.sourceId),
                    chapterUrl = chapterUrl,
                    chapterName = host.chapterNames[0],
                    mangaTitle = host.mangaTitle,
                ),
            ),
        )
        assertEquals(1, queued)
        engine.awaitIdle()
        assertTrue(engine.isDownloaded(chapterId), "setup: chapter must be fully downloaded")
    }

    private fun chapterDirectory(): File {
        val row = runBlocking { engine.statusOf(chapterId) }
        assertNotNull(row)
        return requireNotNull(row?.directory?.let(::File)) { "download row has no directory" }
    }

    private fun deletePage(index: Int) {
        val target = chapterDirectory().listFiles().orEmpty()
            .firstOrNull { DownloadPaths.pageIndex(it.name) == index }
        requireNotNull(target) { "no page file for index $index in ${chapterDirectory()}" }
        assertTrue(target.delete(), "failed to delete $target")
    }

    private fun writePng(target: File) {
        val image = java.awt.image.BufferedImage(120, 180, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        try {
            g.color = java.awt.Color(200, 30, 90)
            g.fillRect(0, 0, 120, 180)
        } finally {
            g.dispose()
        }
        ImageIO.write(image, "png", target)
    }
}
