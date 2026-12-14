package app.shiori.ui

import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.data.Downloads
import app.shiori.ui.model.ChapterItem
import app.shiori.ui.model.DownloadQueueItem
import app.shiori.ui.model.DownloadQueueState
import app.shiori.ui.model.DownloadStateUi
import app.shiori.ui.model.DownloadedChapterUi
import app.shiori.ui.model.DownloadedLibraryUi
import app.shiori.ui.model.DownloadedMangaUi
import app.shiori.ui.model.MangaDetails
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.theme.ShioriTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * T17 screenshot evidence: the download queue in progress and after completion.
 *
 * Written to `docs/evidence/t17/` (`t17-01-downloads-active.png`,
 * `t17-02-downloads-completed.png`). The states are the same models the real engine emits, so the
 * screenshots show exactly what a user sees while downloading and afterwards.
 */
@OptIn(ExperimentalTestApi::class)
class DownloadScreenshotTest {

    private val evidenceDir: File
        get() = File(System.getProperty("shiori.evidenceDir") ?: "build/evidence", "t17").apply { mkdirs() }

    private class FakeDownloads(initial: DownloadQueueState) : Downloads {
        val queue = MutableStateFlow(initial)
        override val state: StateFlow<DownloadQueueState> = queue
        override suspend fun enqueueChapter(details: MangaDetails, chapter: ChapterItem) = true
        override suspend fun downloadedChapterUrls(sourceId: String, mangaUrl: String): Set<String> = emptySet()
        override suspend fun pause() { queue.value = queue.value.copy(paused = true) }
        override suspend fun resume() { queue.value = queue.value.copy(paused = false) }
        override suspend fun cancel(chapterId: Long) = Unit
        override suspend fun retry(chapterId: Long) = Unit
        override suspend fun remove(chapterId: Long) = Unit
        override suspend fun cancelAll() = Unit
        override suspend fun removeCompleted() = Unit
        override suspend fun refreshDownloaded() = Unit
        override suspend fun setConcurrency(concurrency: Int) = Unit
    }

    private val active = DownloadQueueState(
        concurrency = 3,
        items = listOf(
            DownloadQueueItem(
                chapterId = 1, mangaId = 11, sourceId = 424242,
                mangaTitle = "海贼王", chapterName = "第 1198 话",
                state = DownloadStateUi.DOWNLOADING, downloadedPages = 6, totalPages = 13,
            ),
            DownloadQueueItem(
                chapterId = 2, mangaId = 11, sourceId = 424242,
                mangaTitle = "海贼王", chapterName = "第 1197 话",
                state = DownloadStateUi.QUEUING, downloadedPages = 0, totalPages = 13,
            ),
            DownloadQueueItem(
                chapterId = 3, mangaId = 12, sourceId = 6286738698187452081,
                mangaTitle = "深海图书馆", chapterName = "第 4 话",
                state = DownloadStateUi.QUEUING, downloadedPages = 0, totalPages = 8,
            ),
            DownloadQueueItem(
                chapterId = 4, mangaId = 12, sourceId = 6286738698187452081,
                mangaTitle = "深海图书馆", chapterName = "第 3 话",
                state = DownloadStateUi.ERROR, downloadedPages = 2, totalPages = 8,
                errorKind = "NETWORK", errorMessage = "Connection reset",
            ),
        ),
    )

    private val completedState = DownloadQueueState(
        concurrency = 3,
        items = active.items.map { it.copy(state = DownloadStateUi.COMPLETED, downloadedPages = it.totalPages) },
        downloaded = DownloadedLibraryUi(
            groups = listOf(
                DownloadedMangaUi(
                    mangaId = 11, mangaTitle = "海贼王",
                    chapters = listOf(
                        DownloadedChapterUi(1, "第 1198 话", 13, 7_340_032),
                        DownloadedChapterUi(2, "第 1197 话", 13, 6_812_160),
                    ),
                    totalBytes = 14_152_192,
                ),
                DownloadedMangaUi(
                    mangaId = 12, mangaTitle = "深海图书馆",
                    chapters = listOf(DownloadedChapterUi(3, "第 4 话", 8, 3_145_728)),
                    totalBytes = 3_145_728,
                ),
            ),
            totalBytes = 17_297_920,
            chapterCount = 3,
        ),
    )

    @Test
    fun captureActiveAndCompletedQueues() = runComposeUiTest {
        val fake = FakeDownloads(active)
        setContent {
            ShioriTheme {
                ShioriApp(
                    catalogue = DemoCatalogue(latencyMillis = 0),
                    libraryStore = DemoLibraryStore(),
                    buildInfo = ShioriBuildInfo(
                        version = "1.0.0",
                        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
                        dataDirectory = "build/t17-profile",
                    ),
                    navigator = ShioriNavigator(ShioriRoute.Downloads),
                    downloads = fake,
                )
            }
        }
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(ShioriTestTags.DOWNLOADS_SUMMARY).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(onAllNodesWithText("下载中", substring = true).fetchSemanticsNodes().isNotEmpty())
        capture("t17-01-downloads-active")

        fake.queue.value = completedState
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(ShioriTestTags.DOWNLOADS_DOWNLOADED_SECTION).fetchSemanticsNodes().isNotEmpty()
        }
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithText("已完成 4 / 4").fetchSemanticsNodes().isNotEmpty()
        }
        capture("t17-02-downloads-completed")

        val written = listOf("t17-01-downloads-active.png", "t17-02-downloads-completed.png")
            .map { File(evidenceDir, it) }
        assertTrue("screenshots must be written: $written", written.all { it.isFile && it.length() > 0 })
    }

    private fun androidx.compose.ui.test.ComposeUiTest.capture(name: String) {
        val image = onRoot().captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(evidenceDir, "$name.png"))
    }
}
