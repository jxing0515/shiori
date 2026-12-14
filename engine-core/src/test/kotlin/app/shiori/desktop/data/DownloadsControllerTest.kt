package app.shiori.desktop.data

import app.shiori.desktop.e2e.FakeSourceHost
import app.shiori.desktop.reader.ProgressAwareCatalogue
import app.shiori.desktop.reader.ReaderDataBridge
import app.shiori.desktop.source.ExtensionCatalogue
import app.shiori.desktop.source.SourceKeys
import app.shiori.ui.model.DownloadStateUi
import app.shiori.ui.model.MangaDetails
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.ShioriDataLayer
import tachiyomi.data.download.DownloadEngine
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * T17: the UI download seam over the real T12 engine (JUnit 5, no network).
 *
 * Covers the acceptance points that are about the UI-facing layer rather than the engine itself:
 *  - the queue StateFlow goes QUEUING/DOWNLOADING -> COMPLETED after enqueue;
 *  - pausing before enqueue means **zero** source requests, resuming completes the chapter;
 *  - cancel leaves no page files behind (no half-written download);
 *  - removing a completed chapter clears the queue row, the downloaded group and the files;
 *  - the reported disk usage equals the actual `downloads/` directory size.
 */
class DownloadsControllerTest {

    private class Wiring(
        val dir: File,
        val downloadsRoot: File,
        val data: ShioriDataLayer,
        val host: FakeSourceHost,
        val engine: DownloadEngine,
        val controller: DownloadsController,
        val catalogue: ProgressAwareCatalogue,
        val scope: CoroutineScope,
    ) : AutoCloseable {
        override fun close() {
            runCatching { engine.close() }
            runCatching { scope.cancel() }
            runCatching { data.close() }
            runCatching { host.close() }
        }
    }

    private fun wiring(dir: File): Wiring = runBlocking {
        val data = ShioriDataLayer.open(dir)
        data.registerInjekt()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val host = FakeSourceHost()
        val downloadsRoot = File(dir, "downloads")
        val engine = data.downloadEngine(host, downloadsRoot, concurrency = 2, scope = scope)
        val bridge = ReaderDataBridge(data, sourceKey = SourceKeys.resolver())
        val catalogue = ProgressAwareCatalogue(
            ExtensionCatalogue(host, extensionListStatus = "扩展目录：memory（测试）"),
            bridge,
        )
        // Materialise manga + chapters, exactly like opening the detail screen.
        catalogue.details(host.sourceId, host.mangaUrl)
        Wiring(
            dir = dir,
            downloadsRoot = downloadsRoot,
            data = data,
            host = host,
            engine = engine,
            controller = DownloadsController(engine, data, bridge, scope),
            catalogue = catalogue,
            scope = scope,
        )
    }

    private suspend fun Wiring.details(): MangaDetails = catalogue.details(host.sourceId, host.mangaUrl)

    private suspend fun Wiring.chapterId(chapterUrl: String): Long {
        val sourceKey = SourceKeys.of(host.sourceId)
        val manga = requireNotNull(data.mangaRepository.getMangaByUrlAndSourceId(host.mangaUrl, sourceKey))
        return requireNotNull(data.chapterRepository.getChapterByUrlAndMangaId(chapterUrl, manga.id)).id
    }

    private fun dirSize(root: File): Long =
        if (!root.isDirectory) {
            0L
        } else {
            Files.walk(root.toPath()).use { stream ->
                stream.filter { path -> Files.isRegularFile(path) }
                    .mapToLong { path -> Files.size(path) }
                    .sum()
            }
        }

    private suspend fun waitUntil(timeoutMillis: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(25)
        }
        assertTrue(predicate(), "condition not met within ${timeoutMillis}ms")
    }

    @Test
    fun enqueueCompletesAndReportsRealDiskUsage(@TempDir dirPath: Path) = runBlocking {
        val wiring = wiring(dirPath.toFile())
        try {
            val details = wiring.details()
            val chapter = details.chapters.first()
            val chapterId = wiring.chapterId(chapter.url)

            assertTrue(
                wiring.controller.downloadedChapterUrls(wiring.host.sourceId, wiring.host.mangaUrl).isEmpty(),
                "downloadedChapterUrls must be empty before the first download",
            )

            assertTrue(
                wiring.controller.enqueueChapter(details, chapter),
                "enqueue must report a new download",
            )

            wiring.engine.awaitIdle(60_000)
            val state = wiring.controller.state.value
            assertEquals(1, state.completed, "chapter must reach COMPLETED, state=$state")
            assertEquals(0, state.active)

            assertTrue(
                chapter.url in wiring.controller.downloadedChapterUrls(wiring.host.sourceId, wiring.host.mangaUrl),
                "offline marker must list the chapter URL",
            )

            wiring.controller.refreshDownloaded()
            val downloaded = wiring.controller.state.value.downloaded
            assertEquals(1, downloaded.chapterCount)
            assertEquals(wiring.host.mangaTitle, downloaded.groups.single().mangaTitle)
            assertEquals(
                dirSize(wiring.downloadsRoot),
                downloaded.totalBytes,
                "UI disk usage must equal the real downloads directory size",
            )
            assertTrue(downloaded.totalBytes > 0, "a real download must occupy bytes")

            wiring.controller.remove(chapterId)
            val afterRemove = wiring.controller.state.value
            assertEquals(0, afterRemove.total)
            assertEquals(0, afterRemove.downloaded.chapterCount)
            assertEquals(0, dirSize(wiring.downloadsRoot))
        } finally {
            wiring.close()
        }
    }

    @Test
    fun pauseStopsSourceRequestsAndResumeFinishes(@TempDir dirPath: Path) = runBlocking {
        val wiring = wiring(dirPath.toFile())
        try {
            val details = wiring.details()
            val chapter = details.chapters.first()

            wiring.controller.pause()
            assertTrue(
                wiring.controller.enqueueChapter(details, chapter),
                "enqueue while paused is accepted",
            )
            delay(400)
            assertEquals(
                0,
                wiring.host.pageListCalls,
                "a paused queue must not call the source at all",
            )
            waitUntil { wiring.controller.state.value.queuing == 1 }
            assertEquals(0, wiring.host.imageCalls)

            wiring.controller.resume()
            wiring.engine.awaitIdle(60_000)
            assertEquals(1, wiring.controller.state.value.completed)
            assertTrue(wiring.host.pageListCalls > 0)
        } finally {
            wiring.close()
        }
    }

    @Test
    fun cancelQueuedChapterLeavesNoPageFiles(@TempDir dirPath: Path) = runBlocking {
        val wiring = wiring(dirPath.toFile())
        try {
            val details = wiring.details()
            val chapter = details.chapters.first()
            val chapterId = wiring.chapterId(chapter.url)

            wiring.controller.pause()
            wiring.controller.enqueueChapter(details, chapter)
            delay(300)
            wiring.controller.cancel(chapterId)

            waitUntil {
                wiring.controller.state.value.items.singleOrNull()?.state == DownloadStateUi.CANCELED
            }
            assertFalse(wiring.engine.isDownloaded(chapterId))

            val pageFiles = wiring.downloadsRoot.walkTopDown().filter { it.isFile }.toList()
            assertTrue(pageFiles.isEmpty(), "cancel must not leave page files: $pageFiles")
        } finally {
            wiring.close()
        }
    }
}
