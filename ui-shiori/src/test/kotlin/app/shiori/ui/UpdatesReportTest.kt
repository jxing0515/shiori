package app.shiori.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.data.InMemoryLibraryUpdateErrorStore
import app.shiori.ui.data.LibraryUpdateRunner
import app.shiori.ui.data.UpdatesStore
import app.shiori.ui.model.LibraryUpdateFailure
import app.shiori.ui.model.LibraryUpdateFailureReason
import app.shiori.ui.model.LibraryUpdateOutcome
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.model.UpdateEntry
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.theme.ShioriTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T26 — the closable update summary and the path into 更新失败列表, at the app-shell level.
 *
 * The summary lives in `ShioriApp` (not in the screen), and these tests are what proves the
 * acceptance item: after closing it, switching tabs and coming back does **not** bring it back;
 * the next check opens a new one. They also cover both entries to the failure list: the summary's
 * "查看失败项" and the persistent "N 本漫画更新失败" banner.
 */
@OptIn(ExperimentalTestApi::class)
class UpdatesReportTest {

    private val buildInfo = ShioriBuildInfo(
        version = "1.0.0",
        upstreamBaseCommit = "test",
        dataDirectory = "build/test",
    )

    private class FakeUpdatesStore : UpdatesStore {
        private val state = MutableStateFlow<List<UpdateEntry>>(emptyList())
        override val entries: StateFlow<List<UpdateEntry>> = state
        override suspend fun refresh() = Unit
    }

    private class FakeRunner(
        private val outcome: LibraryUpdateOutcome = LibraryUpdateOutcome(
            mangaChecked = 4,
            mangaUpdated = 2,
            newChapters = 5,
            updatedChapters = 0,
            failed = 1,
            skipped = 1,
            durationMillis = 120,
        ),
    ) : LibraryUpdateRunner {
        var calls: Int = 0
            private set

        override suspend fun checkLibrary(): LibraryUpdateOutcome {
            calls++
            return outcome
        }
    }

    private val failure = LibraryUpdateFailure(
        errorId = 7,
        mangaId = 11,
        mangaTitle = "失败作品",
        mangaUrl = "https://ex.test/a",
        sourceId = "100",
        sourceName = "测试源",
        reason = LibraryUpdateFailureReason.NETWORK,
        message = "网络错误：timeout",
        lastUpdate = 1_700_000_000_000L,
    )

    private fun androidx.compose.ui.test.ComposeUiTest.setApp(
        runner: LibraryUpdateRunner,
        errors: InMemoryLibraryUpdateErrorStore,
        initial: ShioriRoute = ShioriRoute.Updates,
    ) {
        setContent {
            ShioriTheme {
                app.shiori.ui.ShioriApp(
                    catalogue = DemoCatalogue(latencyMillis = 0),
                    libraryStore = DemoLibraryStore(),
                    buildInfo = buildInfo,
                    navigator = ShioriNavigator(initial),
                    updatesStore = FakeUpdatesStore(),
                    updateRunner = runner,
                    libraryUpdateErrors = errors,
                )
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.UPDATES_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun androidx.compose.ui.test.ComposeUiTest.runCheck() {
        onNodeWithTag(ShioriTestTags.UPDATES_CHECK).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.UPDATES_SUMMARY).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun summaryShowsCountsAndStaysClosedAcrossTabsUntilTheNextCheck() = runComposeUiTest {
        val runner = FakeRunner()
        setApp(runner, InMemoryLibraryUpdateErrorStore())

        runCheck()
        // Totals: new chapters / failed / skipped.
        assertTrue(
            onAllNodesWithText("新增 5 章 · 失败 1 本 · 跳过 1 本").fetchSemanticsNodes().isNotEmpty(),
        )

        onNodeWithTag(ShioriTestTags.UPDATES_SUMMARY_DISMISS).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.UPDATES_SUMMARY).fetchSemanticsNodes().isEmpty()
        }

        // Tab away and back: a screen-local `remember` would re-show it, the shell state must not.
        onNodeWithTag(ShioriTestTags.railItem("library")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.LIBRARY_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.railItem("updates")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.UPDATES_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "a closed summary must not come back on tab re-entry",
            onAllNodesWithTag(ShioriTestTags.UPDATES_SUMMARY).fetchSemanticsNodes().isEmpty(),
        )

        // A new check opens a new summary.
        runCheck()
        assertEquals(2, runner.calls)
    }

    @Test
    fun summaryViewErrorsOpensTheFailureList() = runComposeUiTest {
        val runner = FakeRunner()
        val errors = InMemoryLibraryUpdateErrorStore(listOf(failure))
        setApp(runner, errors)

        runCheck()
        onNodeWithTag(ShioriTestTags.UPDATES_SUMMARY_VIEW_ERRORS).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.LIBUPDATE_ERRORS_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.libUpdateErrorRow(7)).assertIsDisplayed()
        assertTrue(onAllNodesWithText("失败作品").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun persistentErrorsEntryOpensTheFailureListWithoutACheck() = runComposeUiTest {
        val runner = FakeRunner()
        val errors = InMemoryLibraryUpdateErrorStore(listOf(failure))
        setApp(runner, errors)

        onNodeWithTag(ShioriTestTags.UPDATES_ERRORS_ENTRY).assertIsDisplayed()
        assertTrue(onAllNodesWithText("1 本漫画更新失败").fetchSemanticsNodes().isNotEmpty())

        onNodeWithTag(ShioriTestTags.UPDATES_ERRORS_ENTRY).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.LIBUPDATE_ERRORS_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.libUpdateErrorRow(7)).assertIsDisplayed()
    }

    @Test
    fun successfulCheckShowsNoErrorJump() = runComposeUiTest {
        val runner = FakeRunner(
            LibraryUpdateOutcome(
                mangaChecked = 2,
                mangaUpdated = 1,
                newChapters = 3,
                updatedChapters = 0,
                failed = 0,
                skipped = 0,
                durationMillis = 50,
            ),
        )
        setApp(runner, InMemoryLibraryUpdateErrorStore())

        runCheck()
        assertTrue(onAllNodesWithText("新增 3 章").fetchSemanticsNodes().isNotEmpty())
        assertTrue(
            "no failure means no '查看失败项' action",
            onAllNodesWithTag(ShioriTestTags.UPDATES_SUMMARY_VIEW_ERRORS).fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            "no failures means no error banner",
            onAllNodesWithTag(ShioriTestTags.UPDATES_ERRORS_ENTRY).fetchSemanticsNodes().isEmpty(),
        )
    }
}
