package app.shiori.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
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
import app.shiori.ui.screens.DownloadQueueScreen
import app.shiori.ui.theme.ShioriTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T17 download-queue UI tests (JUnit4, Compose harness).
 *
 * The screen is driven only through [Downloads.state]; these tests prove that:
 *  - queue rows, per-chapter progress and the summary render from the StateFlow;
 *  - pause/resume/cancel/retry/remove/cancel-all/clear-completed reach the seam;
 *  - a StateFlow update (as the engine would emit) is reflected without any manual refresh;
 *  - the downloaded section groups by manga, shows disk usage and deletes a chapter.
 */
@OptIn(ExperimentalTestApi::class)
class DownloadQueueScreenTest {

    private class FakeDownloads(initial: DownloadQueueState) : Downloads {
        val queue = MutableStateFlow(initial)
        override val state: StateFlow<DownloadQueueState> = queue
        val calls = mutableListOf<String>()

        override suspend fun enqueueChapter(details: MangaDetails, chapter: ChapterItem): Boolean {
            calls += "enqueue:${chapter.url}"
            return true
        }

        override suspend fun downloadedChapterUrls(sourceId: String, mangaUrl: String): Set<String> {
            calls += "downloadedUrls"
            return emptySet()
        }

        override suspend fun pause() {
            calls += "pause"
            queue.value = queue.value.copy(paused = true)
        }

        override suspend fun resume() {
            calls += "resume"
            queue.value = queue.value.copy(paused = false)
        }

        override suspend fun cancel(chapterId: Long) {
            calls += "cancel:$chapterId"
            queue.value = queue.value.copy(
                items = queue.value.items.map {
                    if (it.chapterId == chapterId) it.copy(state = DownloadStateUi.CANCELED) else it
                },
            )
        }

        override suspend fun retry(chapterId: Long) {
            calls += "retry:$chapterId"
            queue.value = queue.value.copy(
                items = queue.value.items.map {
                    if (it.chapterId == chapterId) it.copy(state = DownloadStateUi.QUEUING) else it
                },
            )
        }

        override suspend fun remove(chapterId: Long) {
            calls += "remove:$chapterId"
            queue.value = queue.value.copy(
                items = queue.value.items.filterNot { it.chapterId == chapterId },
                downloaded = queue.value.downloaded.copy(
                    groups = queue.value.downloaded.groups.mapNotNull { group ->
                        val remaining = group.chapters.filterNot { it.chapterId == chapterId }
                        if (remaining.isEmpty()) null else group.copy(chapters = remaining)
                    },
                ),
            )
        }

        override suspend fun cancelAll() {
            calls += "cancelAll"
            queue.value = queue.value.copy(
                items = queue.value.items.map { it.copy(state = DownloadStateUi.CANCELED) },
            )
        }

        override suspend fun removeCompleted() {
            calls += "removeCompleted"
            queue.value = queue.value.copy(items = queue.value.items.filterNot { it.isComplete })
        }

        override suspend fun refreshDownloaded() {
            calls += "refreshDownloaded"
        }

        override suspend fun setConcurrency(concurrency: Int) {
            calls += "setConcurrency:$concurrency"
            queue.value = queue.value.copy(concurrency = concurrency)
        }
    }

    private val item = DownloadQueueItem(
        chapterId = 101,
        mangaId = 7,
        sourceId = 424242,
        mangaTitle = "海贼王",
        chapterName = "第 1 话",
        state = DownloadStateUi.DOWNLOADING,
        downloadedPages = 2,
        totalPages = 4,
    )

    private val completedItem = item.copy(
        chapterId = 102,
        chapterName = "第 2 话",
        state = DownloadStateUi.COMPLETED,
        downloadedPages = 4,
    )

    private val downloaded = DownloadedLibraryUi(
        groups = listOf(
            DownloadedMangaUi(
                mangaId = 7,
                mangaTitle = "海贼王",
                chapters = listOf(
                    DownloadedChapterUi(chapterId = 102, chapterName = "第 2 话", pageCount = 4, bytes = 2048),
                ),
                totalBytes = 2048,
            ),
        ),
        totalBytes = 2048,
        chapterCount = 1,
    )

    private fun queue(vararg items: DownloadQueueItem, paused: Boolean = false) = DownloadQueueState(
        paused = paused,
        concurrency = 3,
        items = items.toList(),
        downloaded = if (items.any { it.isComplete }) downloaded else DownloadedLibraryUi.EMPTY,
    )

    @Test
    fun queueRendersSummaryProgressRowsAndDownloadedSection() = runComposeUiTest {
        val fake = FakeDownloads(queue(item, completedItem))
        setContent { ShioriTheme { DownloadQueueScreen(downloads = fake, onBack = {}) } }

        onNodeWithTag(ShioriTestTags.DOWNLOADS_SCREEN).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.DOWNLOADS_SUMMARY).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.DOWNLOADS_PROGRESS).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.downloadRow(101)).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.downloadProgress(101)).assertIsDisplayed()
        // Below the fold in the test viewport: existence is what matters, not visibility.
        onNodeWithTag(ShioriTestTags.DOWNLOADS_DOWNLOADED_SECTION).assertExists()
        onNodeWithTag(ShioriTestTags.DOWNLOADS_DISK_USAGE).assertExists()
        onNodeWithTag(ShioriTestTags.downloadGroup(7)).assertExists()
        onNodeWithTag(ShioriTestTags.downloadGroupRemove(102)).assertExists()
        assertTrue(onAllNodesWithText("已完成 1 / 2").fetchSemanticsNodes().isNotEmpty())
        assertTrue(onAllNodesWithText("2 / 4 页", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(onAllNodesWithText("磁盘占用 2.0 KB", substring = true).fetchSemanticsNodes().isNotEmpty())

        // T21: labels carry one unit each — the section header summarises chapters + size, the
        // manga row counts chapters, and a chapter row reports pages (never "chapters").
        assertTrue(
            "section header should read \"1 章 · 磁盘占用 2.0 KB\"",
            onAllNodesWithText("1 章 · 磁盘占用 2.0 KB", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "chapter row should report pages",
            onAllNodesWithText("4 页 · 2.0 KB", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "a chapter row must not claim a chapter count (was: \"4 章 · 2.0 KB\")",
            onAllNodesWithText("4 章", substring = true).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun pauseResumeCancelRetryRemoveReachTheSeam() = runComposeUiTest {
        val errorItem = item.copy(chapterId = 103, chapterName = "第 3 话", state = DownloadStateUi.ERROR, errorKind = "NETWORK", errorMessage = "timeout")
        val secondCompleted = completedItem.copy(chapterId = 104, chapterName = "第 4 话")
        val fake = FakeDownloads(queue(item, completedItem, secondCompleted, errorItem))
        setContent { ShioriTheme { DownloadQueueScreen(downloads = fake, onBack = {}) } }

        onNodeWithTag(ShioriTestTags.DOWNLOADS_PAUSE).performClick()
        waitUntil(timeoutMillis = 5_000) { "pause" in fake.calls }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.DOWNLOADS_RESUME).fetchSemanticsNodes().isNotEmpty()
        }

        onNodeWithTag(ShioriTestTags.DOWNLOADS_RESUME).performClick()
        waitUntil(timeoutMillis = 5_000) { "resume" in fake.calls }

        onNodeWithTag(ShioriTestTags.downloadCancel(101)).performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { "cancel:101" in fake.calls }

        onNodeWithTag(ShioriTestTags.downloadRetry(103)).performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { "retry:103" in fake.calls }

        onNodeWithTag(ShioriTestTags.downloadRemove(102)).performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { "remove:102" in fake.calls }

        // One completed row (104) is still there, so the "clear completed" action is available.
        onNodeWithTag(ShioriTestTags.DOWNLOADS_CLEAR_COMPLETED).performClick()
        waitUntil(timeoutMillis = 5_000) { "removeCompleted" in fake.calls }

        onNodeWithTag(ShioriTestTags.DOWNLOADS_CANCEL_ALL).performClick()
        waitUntil(timeoutMillis = 5_000) { "cancelAll" in fake.calls }
    }

    @Test
    fun stateFlowUpdatesAreVisibleWithoutRefresh() = runComposeUiTest {
        val fake = FakeDownloads(queue(item))
        setContent { ShioriTheme { DownloadQueueScreen(downloads = fake, onBack = {}) } }
        assertTrue(onAllNodesWithText("第 1 话").fetchSemanticsNodes().isNotEmpty())

        // The engine would now report completion + the downloaded aggregate.
        fake.queue.value = queue(item.copy(state = DownloadStateUi.COMPLETED, downloadedPages = 4), completedItem)
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.DOWNLOADS_DOWNLOADED_SECTION).fetchSemanticsNodes().isNotEmpty()
        }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("已完成 2 / 2").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun emptyQueueShowsTheEmptyState() = runComposeUiTest {
        val fake = FakeDownloads(DownloadQueueState())
        setContent { ShioriTheme { DownloadQueueScreen(downloads = fake, onBack = {}) } }
        onNodeWithTag(ShioriTestTags.DOWNLOADS_EMPTY).assertIsDisplayed()
        assertEquals(emptyList<String>(), fake.calls.filterNot { it == "refreshDownloaded" })
    }

    @Test
    fun moreEntryOpensTheDownloadQueueRoute() = runComposeUiTest {
        val fake = FakeDownloads(queue(item))
        val navigator = ShioriNavigator(ShioriRoute.More)
        setContent {
            ShioriTheme {
                app.shiori.ui.ShioriApp(
                    catalogue = app.shiori.ui.data.DemoCatalogue(latencyMillis = 0),
                    libraryStore = app.shiori.ui.data.DemoLibraryStore(),
                    buildInfo = app.shiori.ui.model.ShioriBuildInfo(
                        version = "1.0.0",
                        upstreamBaseCommit = "test",
                        dataDirectory = "build/test",
                    ),
                    navigator = navigator,
                    downloads = fake,
                )
            }
        }
        onNodeWithTag(ShioriTestTags.MORE_DOWNLOADS_ENTRY).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.DOWNLOADS_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.downloadRow(101)).assertIsDisplayed()
    }
}

