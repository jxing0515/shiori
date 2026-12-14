package app.shiori.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.data.HistoryStore
import app.shiori.ui.data.LibraryUpdateRunner
import app.shiori.ui.data.UpdatesStore
import app.shiori.ui.model.HistoryEntry
import app.shiori.ui.model.LibraryUpdateOutcome
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.model.UpdateEntry
import app.shiori.ui.theme.ShioriTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T10 acceptance: the five main tabs and the two new data-driven screens.
 *
 * Fakes live here on purpose — production wiring uses the SQLite-backed stores
 * (`SqlHistoryStore`/`SqlUpdatesStore`), whose mapping/sorting is covered by
 * `desktop/src/test/.../HistoryUpdatesStoresTest.kt`. These tests are about interaction:
 * tab switching + selected state, newest-first ordering, long-press multi-select, single delete,
 * delete-selected, clear-all, unread badges, the update-check waiting/result states, and empty
 * states.
 */
@OptIn(ExperimentalTestApi::class)
class MainTabsTest {

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    // --- fakes -------------------------------------------------------------------------

    private class FakeHistoryStore(initial: List<HistoryEntry>) : HistoryStore {
        private val state = MutableStateFlow(initial.sortedByDescending { it.readAt })
        override val entries: StateFlow<List<HistoryEntry>> = state.asStateFlow()

        override suspend fun refresh() = Unit

        override suspend fun delete(historyIds: List<Long>) {
            state.update { rows -> rows.filterNot { it.id in historyIds } }
        }

        override suspend fun clearAll() {
            state.value = emptyList()
        }
    }

    private class FakeUpdatesStore(initial: List<UpdateEntry>) : UpdatesStore {
        private val state = MutableStateFlow(initial.sortedByDescending { it.latestUpload })
        override val entries: StateFlow<List<UpdateEntry>> = state.asStateFlow()

        override suspend fun refresh() = Unit
    }

    /** Suspends until the test releases it, so the waiting state can be asserted deterministically. */
    private class BlockingUpdateRunner : LibraryUpdateRunner {
        val gate = CompletableDeferred<Unit>()
        var calls = 0

        override suspend fun checkLibrary(): LibraryUpdateOutcome {
            calls += 1
            gate.await()
            return LibraryUpdateOutcome(
                mangaChecked = 4,
                mangaUpdated = 2,
                newChapters = 3,
                updatedChapters = 1,
                failed = 1,
                skipped = 1,
                durationMillis = 1_200,
                failureSummaries = listOf("某作品: FAILED (timeout)"),
            )
        }
    }

    private fun historyEntry(
        id: Long,
        title: String,
        readAt: Long,
        chapterName: String = "第 1 话",
        lastPageRead: Long = 3,
    ) = HistoryEntry(
        id = id,
        mangaId = id * 10,
        sourceId = "100",
        mangaUrl = "https://example.test/manga/$id",
        title = title,
        chapterName = chapterName,
        readAt = readAt,
        thumbnailUrl = null,
        coverSeed = title.hashCode(),
        read = true,
        lastPageRead = lastPageRead,
    )

    private fun updateEntry(
        mangaId: Long,
        title: String,
        latestUpload: Long,
        unreadCount: Int,
    ) = UpdateEntry(
        mangaId = mangaId,
        sourceId = "100",
        mangaUrl = "https://example.test/manga/$mangaId",
        title = title,
        latestUpload = latestUpload,
        unreadCount = unreadCount,
        chapterCount = 12,
        thumbnailUrl = null,
        coverSeed = title.hashCode(),
    )

    @Composable
    private fun App(
        historyStore: HistoryStore? = null,
        updatesStore: UpdatesStore? = null,
        updateRunner: LibraryUpdateRunner? = null,
    ) {
        ShioriTheme {
            ShioriApp(
                catalogue = DemoCatalogue(latencyMillis = 0),
                libraryStore = DemoLibraryStore(),
                buildInfo = buildInfo,
                historyStore = historyStore,
                updatesStore = updatesStore,
                updateRunner = updateRunner,
            )
        }
    }

    // --- tab skeleton ------------------------------------------------------------------

    @Test
    fun fiveMainTabsSwitchAndTrackSelectedState() = runComposeUiTest {
        setContent { App(historyStore = FakeHistoryStore(emptyList()), updatesStore = FakeUpdatesStore(emptyList())) }

        listOf("library", "updates", "history", "browse", "more").forEach { key ->
            onNodeWithTag(ShioriTestTags.railItem(key)).assertIsDisplayed()
        }
        // About moved under More: the rail is exactly the upstream five tabs.
        onNodeWithTag(ShioriTestTags.railItem("about")).assertDoesNotExist()
        onNodeWithTag(ShioriTestTags.railItem("library")).assertIsSelected()

        onNodeWithTag(ShioriTestTags.railItem("updates")).performClick()
        onNodeWithTag(ShioriTestTags.UPDATES_SCREEN).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.railItem("updates")).assertIsSelected()

        onNodeWithTag(ShioriTestTags.railItem("history")).performClick()
        onNodeWithTag(ShioriTestTags.HISTORY_SCREEN).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.railItem("history")).assertIsSelected()

        onNodeWithTag(ShioriTestTags.railItem("more")).performClick()
        onNodeWithTag(ShioriTestTags.MORE_SCREEN).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.railItem("more")).assertIsSelected()

        onNodeWithTag(ShioriTestTags.railItem("browse")).performClick()
        onNodeWithTag(ShioriTestTags.BROWSE_SCREEN).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.railItem("browse")).assertIsSelected()

        onNodeWithTag(ShioriTestTags.railItem("library")).performClick()
        onNodeWithTag(ShioriTestTags.LIBRARY_SCREEN).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.railItem("library")).assertIsSelected()
    }

    // --- history -----------------------------------------------------------------------

    @Test
    fun historyShowsNewestFirstAndDeletesASingleEntry() = runComposeUiTest {
        val oldest = historyEntry(id = 1, title = "较早的作品", readAt = 1_000L)
        val newest = historyEntry(id = 2, title = "最新的作品", readAt = 3_000L)
        val middle = historyEntry(id = 3, title = "中间的作品", readAt = 2_000L)
        setContent { App(historyStore = FakeHistoryStore(listOf(oldest, newest, middle))) }

        onNodeWithTag(ShioriTestTags.railItem("history")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.historyRow(1)).fetchSemanticsNodes().isNotEmpty()
        }

        // Newest read at the top (fails if the screen stops sorting by readAt).
        val yNewest = onNodeWithTag(ShioriTestTags.historyRow(2)).fetchSemanticsNode().boundsInRoot.top
        val yMiddle = onNodeWithTag(ShioriTestTags.historyRow(3)).fetchSemanticsNode().boundsInRoot.top
        val yOldest = onNodeWithTag(ShioriTestTags.historyRow(1)).fetchSemanticsNode().boundsInRoot.top
        assertTrue("newest row must be above the middle row", yNewest < yMiddle)
        assertTrue("middle row must be above the oldest row", yMiddle < yOldest)

        // Single delete through the row's trailing action, no selection mode involved.
        onNodeWithTag(ShioriTestTags.historyDelete(3)).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.historyRow(3)).fetchSemanticsNodes().isEmpty()
        }
        assertTrue(onAllNodesWithTag(ShioriTestTags.historyRow(2)).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun historyLongPressSelectsAndDeletesSelected() = runComposeUiTest {
        val first = historyEntry(id = 11, title = "甲", readAt = 2_000L)
        val second = historyEntry(id = 12, title = "乙", readAt = 1_000L)
        setContent { App(historyStore = FakeHistoryStore(listOf(first, second))) }

        onNodeWithTag(ShioriTestTags.railItem("history")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.historyRow(11)).fetchSemanticsNodes().isNotEmpty()
        }

        onNodeWithTag(ShioriTestTags.historyRow(11)).performTouchInput { longClick() }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("已选择 1 项").fetchSemanticsNodes().isNotEmpty()
        }

        // While selecting, a normal click toggles instead of opening the manga.
        onNodeWithTag(ShioriTestTags.historyRow(12)).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("已选择 2 项").fetchSemanticsNodes().isNotEmpty()
        }

        onNodeWithTag(ShioriTestTags.HISTORY_DELETE_SELECTED).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.HISTORY_CONFIRM_ACTION).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.HISTORY_CONFIRM_ACTION).performClick()

        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.HISTORY_EMPTY).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(onAllNodesWithText("还没有阅读记录").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun historyClearAllEmptiesTheList() = runComposeUiTest {
        val entries = listOf(
            historyEntry(id = 21, title = "丙", readAt = 2_000L),
            historyEntry(id = 22, title = "丁", readAt = 1_000L),
        )
        setContent { App(historyStore = FakeHistoryStore(entries)) }

        onNodeWithTag(ShioriTestTags.railItem("history")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.historyRow(21)).fetchSemanticsNodes().isNotEmpty()
        }

        onNodeWithTag(ShioriTestTags.HISTORY_CLEAR_ALL).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.HISTORY_CONFIRM_ACTION).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.HISTORY_CONFIRM_ACTION).performClick()

        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.HISTORY_EMPTY).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun historyEmptyStateRenders() = runComposeUiTest {
        setContent { App(historyStore = FakeHistoryStore(emptyList())) }

        onNodeWithTag(ShioriTestTags.railItem("history")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.HISTORY_EMPTY).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(onAllNodesWithText("还没有阅读记录").fetchSemanticsNodes().isNotEmpty())
        // Nothing to clear -> the clear-all action is disabled, but the tab is still usable.
        onNodeWithTag(ShioriTestTags.HISTORY_REFRESH).assertIsDisplayed()
    }

    // --- updates -----------------------------------------------------------------------

    @Test
    fun updatesShowUnreadBadgesNewestFirst() = runComposeUiTest {
        val older = updateEntry(mangaId = 31, title = "旧更新", latestUpload = 1_000_000L, unreadCount = 0)
        val newer = updateEntry(mangaId = 32, title = "新更新", latestUpload = 5_000_000L, unreadCount = 3)
        setContent { App(updatesStore = FakeUpdatesStore(listOf(older, newer))) }

        onNodeWithTag(ShioriTestTags.railItem("updates")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.updateRow(31)).fetchSemanticsNodes().isNotEmpty()
        }

        onNodeWithTag(ShioriTestTags.updateUnread(32), useUnmergedTree = true).assertIsDisplayed()
        assertTrue(onAllNodesWithText("3 章未读").fetchSemanticsNodes().isNotEmpty())
        assertTrue(onAllNodesWithText("已读完").fetchSemanticsNodes().isNotEmpty())

        val yNewer = onNodeWithTag(ShioriTestTags.updateRow(32)).fetchSemanticsNode().boundsInRoot.top
        val yOlder = onNodeWithTag(ShioriTestTags.updateRow(31)).fetchSemanticsNode().boundsInRoot.top
        assertTrue("newest update must be above the older one", yNewer < yOlder)
    }

    @Test
    fun updatesCheckShowsWaitingStateAndFailureCounts() = runComposeUiTest {
        val runner = BlockingUpdateRunner()
        setContent {
            App(
                updatesStore = FakeUpdatesStore(
                    listOf(updateEntry(mangaId = 41, title = "检查用作品", latestUpload = 2_000_000L, unreadCount = 1)),
                ),
                updateRunner = runner,
            )
        }

        onNodeWithTag(ShioriTestTags.railItem("updates")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.updateRow(41)).fetchSemanticsNodes().isNotEmpty()
        }

        onNodeWithTag(ShioriTestTags.UPDATES_CHECK).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.UPDATES_CHECKING).fetchSemanticsNodes().isNotEmpty()
        }

        runner.gate.complete(Unit)
        // T26: the persistent strip became the closable summary card; the counts are the same.
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.UPDATES_SUMMARY).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, runner.calls)
        assertTrue(
            "result must mention failures, not only the success count",
            onAllNodesWithText("失败 1 本", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(onAllNodesWithText("跳过 1 本", substring = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun updatesEmptyStateRenders() = runComposeUiTest {
        setContent { App(updatesStore = FakeUpdatesStore(emptyList())) }

        onNodeWithTag(ShioriTestTags.railItem("updates")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.UPDATES_EMPTY).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(onAllNodesWithText("书架里还没有可显示的更新").fetchSemanticsNodes().isNotEmpty())
    }

    // --- more --------------------------------------------------------------------------

    @Test
    fun moreShellOpensAboutAndKeepsPlaceholdersHonest() = runComposeUiTest {
        setContent { App(historyStore = FakeHistoryStore(emptyList()), updatesStore = FakeUpdatesStore(emptyList())) }

        onNodeWithTag(ShioriTestTags.railItem("more")).performClick()
        onNodeWithTag(ShioriTestTags.MORE_SETTINGS_ENTRY).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.MORE_CATEGORIES_ENTRY).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.MORE_STATISTICS_ENTRY).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.MORE_DOWNLOADS_ENTRY).assertIsDisplayed()

        onNodeWithTag(ShioriTestTags.MORE_ABOUT_ENTRY).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.ABOUT_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
