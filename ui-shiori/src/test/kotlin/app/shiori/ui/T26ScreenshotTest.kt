package app.shiori.ui

import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.data.HistoryStore
import app.shiori.ui.data.InMemoryLibraryUpdateErrorStore
import app.shiori.ui.data.LibraryUpdateRunner
import app.shiori.ui.data.UpdatesStore
import app.shiori.ui.model.HistoryEntry
import app.shiori.ui.model.LibraryUpdateFailure
import app.shiori.ui.model.LibraryUpdateFailureReason
import app.shiori.ui.model.LibraryUpdateOutcome
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.model.UpdateEntry
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.ShioriSettings
import app.shiori.ui.theme.ShioriTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * T26 screenshot evidence: onboarding, the closable update summary, the failure list and the
 * unified empty states (书架 / 历史 / 更新 / 搜索 / 下载 / 更新失败).
 *
 * The empty-state images exist so a human can compare them side by side: every hint line must be
 * the same typography, centred, with the same padding — which is what [app.shiori.ui.components.
 * ShioriEmptyState] guarantees.
 */
@OptIn(ExperimentalTestApi::class)
class T26ScreenshotTest {

    private val evidenceDir: File
        get() = File(System.getProperty("shiori.evidenceDir") ?: "build/evidence").apply { mkdirs() }

    private val buildInfo = ShioriBuildInfo(
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private class FakeUpdatesStore : UpdatesStore {
        private val state = MutableStateFlow<List<UpdateEntry>>(emptyList())
        override val entries: StateFlow<List<UpdateEntry>> = state
        override suspend fun refresh() = Unit
    }

    private class FakeHistoryStore : HistoryStore {
        private val state = MutableStateFlow<List<HistoryEntry>>(emptyList())
        override val entries: StateFlow<List<HistoryEntry>> = state
        override suspend fun refresh() = Unit
        override suspend fun delete(historyIds: List<Long>) = Unit
        override suspend fun clearAll() = Unit
    }

    private class FakeRunner : LibraryUpdateRunner {
        override suspend fun checkLibrary(): LibraryUpdateOutcome = LibraryUpdateOutcome(
            mangaChecked = 5,
            mangaUpdated = 2,
            newChapters = 7,
            updatedChapters = 1,
            failed = 2,
            skipped = 1,
            durationMillis = 900,
        )
    }

    private val updateFailures = listOf(
        LibraryUpdateFailure(
            errorId = 1,
            mangaId = 11,
            mangaTitle = "雾港的守夜人",
            mangaUrl = "https://ex.test/1",
            sourceId = "100",
            sourceName = "拷贝漫画",
            reason = LibraryUpdateFailureReason.MANGA_GONE,
            message = "已从源下架：manga not found (HTTP 404)",
            lastUpdate = 1_766_100_000_000L,
        ),
        LibraryUpdateFailure(
            errorId = 2,
            mangaId = 12,
            mangaTitle = "第七次列车",
            mangaUrl = "https://ex.test/2",
            sourceId = "100",
            sourceName = "拷贝漫画",
            reason = LibraryUpdateFailureReason.NETWORK,
            message = "网络错误：connect to host failed: timeout",
            lastUpdate = 1_766_090_000_000L,
        ),
        LibraryUpdateFailure(
            errorId = 3,
            mangaId = 13,
            mangaTitle = "深海图书馆",
            mangaUrl = null,
            sourceId = "424242",
            sourceName = "424242",
            reason = LibraryUpdateFailureReason.SOURCE_UNAVAILABLE,
            message = "源不可用：source 424242 is not installed",
            lastUpdate = 1_766_080_000_000L,
        ),
    )

    private fun ComposeUiTest.setApp(
        initial: ShioriRoute = ShioriRoute.Library,
        settings: ShioriSettings = ShioriSettings(onboardingDone = true),
        errors: InMemoryLibraryUpdateErrorStore = InMemoryLibraryUpdateErrorStore(),
        runner: LibraryUpdateRunner = FakeRunner(),
        history: HistoryStore = FakeHistoryStore(),
    ) {
        setContent {
            ShioriTheme {
                app.shiori.ui.ShioriApp(
                    catalogue = DemoCatalogue(latencyMillis = 0),
                    libraryStore = DemoLibraryStore(),
                    buildInfo = buildInfo,
                    host = app.shiori.ui.platform.HostCapabilities.NoOp,
                    navigator = ShioriNavigator(initial),
                    historyStore = history,
                    updatesStore = FakeUpdatesStore(),
                    updateRunner = runner,
                    settingsStore = InMemorySettingsStore(settings),
                    libraryUpdateErrors = errors,
                )
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.presentFrames() {
        waitForIdle()
        repeat(3) {
            mainClock.advanceTimeByFrame()
            waitForIdle()
        }
    }

    private fun ComposeUiTest.capture(name: String) {
        presentFrames()
        val image = onRoot().captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(evidenceDir, "$name.png"))
    }

    @Test
    fun captureOnboarding() = runComposeUiTest {
        setApp(settings = ShioriSettings(onboardingDone = false))
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.ONBOARDING_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t26-01-onboarding")
    }

    @Test
    fun captureUpdateSummary() = runComposeUiTest {
        setApp(initial = ShioriRoute.Updates, errors = InMemoryLibraryUpdateErrorStore(updateFailures))
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.UPDATES_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.UPDATES_CHECK).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.UPDATES_SUMMARY).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t26-02-update-summary")
    }

    @Test
    fun captureUpdateErrorList() = runComposeUiTest {
        setApp(
            initial = ShioriRoute.LibraryUpdateErrors,
            errors = InMemoryLibraryUpdateErrorStore(updateFailures),
        )
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.LIBUPDATE_ERRORS_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t26-03-update-errors")
    }

    @Test
    fun captureUpdateErrorEmptyState() = runComposeUiTest {
        setApp(initial = ShioriRoute.LibraryUpdateErrors)
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.LIBUPDATE_ERRORS_EMPTY).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t26-04-update-errors-empty")
    }

    @Test
    fun captureLibraryEmptyState() = runComposeUiTest {
        setApp(initial = ShioriRoute.Library)
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.LIBRARY_EMPTY).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t26-05-empty-library")
    }

    @Test
    fun captureHistoryEmptyState() = runComposeUiTest {
        setApp(initial = ShioriRoute.History)
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.HISTORY_EMPTY).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t26-06-empty-history")
    }

    @Test
    fun captureUpdatesEmptyState() = runComposeUiTest {
        setApp(initial = ShioriRoute.Updates)
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.UPDATES_EMPTY).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t26-07-empty-updates")
    }

    @Test
    fun captureSearchEmptyState() = runComposeUiTest {
        setApp(initial = ShioriRoute.Search(null))
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.SEARCH_FIELD).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.SEARCH_FIELD).performTextInput("zzzz")
        onNodeWithTag(ShioriTestTags.SEARCH_FIELD).performKeyInput { pressKey(Key.Enter) }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("没有找到匹配的作品").fetchSemanticsNodes().isNotEmpty()
        }
        capture("t26-08-empty-search")
    }

    @Test
    fun captureDownloadsEmptyState() = runComposeUiTest {
        setApp(initial = ShioriRoute.Downloads)
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.DOWNLOADS_EMPTY).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t26-09-empty-downloads")

        assertTrue(File(evidenceDir, "t26-09-empty-downloads.png").exists())
    }
}
