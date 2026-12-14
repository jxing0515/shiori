package app.shiori.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.Catalogue
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.model.CataloguePage
import app.shiori.ui.model.MangaDetails
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.model.SourceRef
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.platform.LocalWindowSizeClass
import app.shiori.ui.platform.WindowSizeClass
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.ShioriSettings
import app.shiori.ui.theme.ShioriTheme
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T36 — the settings page structure.
 *
 * Covers the acceptance points that can be asserted on the real Compose tree:
 *  - EXPANDED (> 1200dp) renders the two panes; clicking a category swaps the right pane and does
 *    **not** navigate (the back stack stays put — proven by the single back arrow and the page tag
 *    that the pushed pages would add);
 *  - MEDIUM / COMPACT keep the single-column list (no category pane) and a row pushes a page;
 *  - the four new categories are reachable in both layouts;
 *  - every category row carries icon + title + subtitle;
 *  - the progress page offers no switch, the privacy page offers exactly the real incognito switch
 *    and no app-lock control;
 *  - the 全局搜索 concurrency setting really bounds the fan-out of `SearchScreen`.
 */
@OptIn(ExperimentalTestApi::class)
class T36SettingsTwoPaneTest {

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    @Composable
    private fun App(
        tier: WindowSizeClass,
        route: ShioriRoute = ShioriRoute.Settings,
        catalogue: Catalogue = DemoCatalogue(latencyMillis = 0),
        settings: ShioriSettings = ShioriSettings(onboardingDone = true),
        store: InMemorySettingsStore = InMemorySettingsStore(settings),
    ) {
        CompositionLocalProvider(LocalWindowSizeClass provides tier) {
            ShioriTheme {
                ShioriApp(
                    catalogue = catalogue,
                    libraryStore = DemoLibraryStore(),
                    buildInfo = buildInfo,
                    navigator = ShioriNavigator(route),
                    settingsStore = store,
                )
            }
        }
    }

    private fun ComposeUiTest.waitForTag(tag: String) {
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun ComposeUiTest.waitForTagGone(tag: String) {
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun expandedTierRendersTwoPanesAndSwitchesInPlace() = runComposeUiTest {
        setContent { App(WindowSizeClass.EXPANDED) }

        waitForTag(ShioriTestTags.SETTINGS_SCREEN)
        onNodeWithTag(ShioriTestTags.SETTINGS_CATEGORY_PANE).assertExists()
        onNodeWithTag(ShioriTestTags.SETTINGS_DETAIL_PANE).assertExists()
        // The default selection is the first category, rendered in the right pane.
        waitForTag(ShioriTestTags.SETTINGS_APPEARANCE_SCREEN)

        // Switch to 阅读器: the right pane changes, the page itself does not.
        onNodeWithTag(ShioriTestTags.settingsCategoryRow("reader")).performClick()
        waitForTag(ShioriTestTags.SETTINGS_READER_SCREEN)
        waitForTagGone(ShioriTestTags.SETTINGS_APPEARANCE_SCREEN)
        onNodeWithTag(ShioriTestTags.SETTINGS_DETAIL_PANE).assertExists()

        // Exactly one back arrow: the left rail's. A pushed page would add a second one.
        assertEquals(
            "switching categories must not push a page",
            1,
            onAllNodesWithContentDescription("返回").fetchSemanticsNodes().size,
        )

        // 隐私 in the same right pane.
        onNodeWithTag(ShioriTestTags.settingsCategoryRow("privacy")).performClick()
        waitForTag(ShioriTestTags.SETTINGS_PRIVACY_SCREEN)
        waitForTagGone(ShioriTestTags.SETTINGS_READER_SCREEN)
        assertEquals(
            1,
            onAllNodesWithContentDescription("返回").fetchSemanticsNodes().size,
        )
    }

    @Test
    fun mediumTierKeepsTheSinglePaneLayout() = runComposeUiTest {
        setContent { App(WindowSizeClass.MEDIUM) }

        waitForTag(ShioriTestTags.SETTINGS_SCREEN)
        assertTrue(
            "MEDIUM must not split into two panes",
            onAllNodesWithTag(ShioriTestTags.SETTINGS_CATEGORY_PANE).fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            onAllNodesWithTag(ShioriTestTags.SETTINGS_DETAIL_PANE).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun compactTierKeepsTheSinglePaneLayoutAndPushesPages() = runComposeUiTest {
        setContent { App(WindowSizeClass.COMPACT) }

        waitForTag(ShioriTestTags.SETTINGS_SCREEN)
        assertTrue(
            "COMPACT must not split into two panes",
            onAllNodesWithTag(ShioriTestTags.SETTINGS_CATEGORY_PANE).fetchSemanticsNodes().isEmpty(),
        )

        onNodeWithTag(ShioriTestTags.SETTINGS_ROW_PRIVACY).performScrollTo().performClick()
        waitForTag(ShioriTestTags.SETTINGS_PRIVACY_SCREEN)
        // A pushed page has its own back arrow *and* the settings list is gone.
        waitForTagGone(ShioriTestTags.SETTINGS_SCREEN)
        onNodeWithContentDescription("返回").assertExists()
    }

    @Test
    fun allFourNewCategoriesAreReachableInTheTwoPaneLayout() = runComposeUiTest {
        setContent { App(WindowSizeClass.EXPANDED) }
        waitForTag(ShioriTestTags.SETTINGS_CATEGORY_PANE)

        val expected = listOf(
            "progress" to ShioriTestTags.SETTINGS_PROGRESS_SCREEN,
            "browse" to ShioriTestTags.SETTINGS_BROWSE_SCREEN,
            "data-and-storage" to ShioriTestTags.DATA_STORAGE_SCREEN,
            "privacy" to ShioriTestTags.SETTINGS_PRIVACY_SCREEN,
        )
        expected.forEach { (key, screenTag) ->
            onNodeWithTag(ShioriTestTags.settingsCategoryRow(key)).performClick()
            waitForTag(screenTag)
            onNodeWithTag(ShioriTestTags.SETTINGS_DETAIL_PANE).assertExists()
        }
    }

    @Test
    fun everyCategoryRowHasIconTitleAndSubtitleInTheTwoPaneList() = runComposeUiTest {
        setContent { App(WindowSizeClass.EXPANDED) }
        waitForTag(ShioriTestTags.SETTINGS_CATEGORY_PANE)

        val expected = mapOf(
            "appearance" to "主题、主题预设、纯黑模式、漫画信息",
            "library" to "网格列数、未读角标、默认分类",
            "reader" to "默认阅读模式、方向、缩放上限、点击翻页区域",
            "downloads" to "下载目录、并发数",
            "progress" to "阅读进度同步、本地备份",
            "browse" to "扩展源、全局搜索",
            "data-and-storage" to "目录、磁盘占用、备份",
            "privacy" to "应用锁、无痕模式",
            "advanced" to "数据/日志目录、清空历史与缓存、版本信息",
            "about" to "版本、上游基准、组件来源",
        )
        expected.forEach { (key, subtitle) ->
            onNodeWithTag(ShioriTestTags.settingsCategoryRow(key)).assertExists()
            onNodeWithTag(ShioriTestTags.settingsCategoryIcon(key), useUnmergedTree = true)
                .assertExists()
            assertTrue(
                "missing subtitle for $key",
                onAllNodesWithText(subtitle, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
            )
        }
    }

    @Test
    fun progressPageInTheTwoPaneLayoutHasNoControls() = runComposeUiTest {
        setContent { App(WindowSizeClass.EXPANDED) }
        waitForTag(ShioriTestTags.SETTINGS_CATEGORY_PANE)
        onNodeWithTag(ShioriTestTags.settingsCategoryRow("progress")).performClick()
        waitForTag(ShioriTestTags.SETTINGS_PROGRESS_SCREEN)

        assertTrue(
            "the progress page must state why sync is unsupported",
            onAllNodesWithText("不是同步", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "no toggle may exist on the progress page",
            onAllNodes(androidx.compose.ui.test.isToggleable()).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun privacyPageInTheTwoPaneLayoutHasNoFakeLock() = runComposeUiTest {
        val store = InMemorySettingsStore(ShioriSettings(onboardingDone = true))
        setContent { App(WindowSizeClass.EXPANDED, store = store) }
        waitForTag(ShioriTestTags.SETTINGS_CATEGORY_PANE)
        onNodeWithTag(ShioriTestTags.settingsCategoryRow("privacy")).performClick()
        waitForTag(ShioriTestTags.SETTINGS_PRIVACY_SCREEN)

        onNodeWithTag(ShioriTestTags.SETTINGS_PRIVACY_APP_LOCK).assertExists()
        // The only toggle on the page is 无痕模式 (a real consumer), not an app lock.
        assertEquals(
            1,
            onAllNodes(androidx.compose.ui.test.isToggleable()).fetchSemanticsNodes().size,
        )
        assertTrue(
            "app lock must not be a switch",
            onAllNodesWithText("本版本未提供", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )

        onNodeWithTag(ShioriTestTags.SETTINGS_PRIVACY_INCOGNITO_SWITCH).performClick()
        assertTrue(store.settings.value.incognitoMode)
    }

    @Test
    fun searchConcurrencyOneSerialisesTheGlobalSearch() = runComposeUiTest {
        val probe = ConcurrencyProbeCatalogue(sourceCount = 5, delayMs = 60)
        setContent {
            App(
                tier = WindowSizeClass.EXPANDED,
                route = ShioriRoute.Search(null),
                catalogue = probe,
                settings = ShioriSettings(onboardingDone = true, searchConcurrency = 1),
            )
        }
        waitForTag(ShioriTestTags.SEARCH_FIELD)
        onNodeWithTag(ShioriTestTags.SEARCH_FIELD).performTextInput("probe")

        waitUntil(timeoutMillis = 10_000) { probe.started.get() >= 5 }
        assertEquals("searchConcurrency=1 must never run two source searches at once", 1, probe.maxConcurrent.get())
    }

    @Test
    fun searchConcurrencyRaisesTheGlobalSearchFanOut() = runComposeUiTest {
        val probe = ConcurrencyProbeCatalogue(sourceCount = 5, delayMs = 120)
        setContent {
            App(
                tier = WindowSizeClass.EXPANDED,
                route = ShioriRoute.Search(null),
                catalogue = probe,
                settings = ShioriSettings(onboardingDone = true, searchConcurrency = 3),
            )
        }
        waitForTag(ShioriTestTags.SEARCH_FIELD)
        onNodeWithTag(ShioriTestTags.SEARCH_FIELD).performTextInput("probe")

        waitUntil(timeoutMillis = 10_000) { probe.maxConcurrent.get() >= 3 }
        assertTrue(
            "searchConcurrency=3 must actually fan out",
            probe.maxConcurrent.get() in 3..5,
        )
        assertTrue(probe.maxConcurrent.get() <= 5)
    }

    /**
     * A catalogue with N sources that records how many `search` calls overlap. It is the direct
     * consumer probe for [app.shiori.ui.settings.SettingsKeys.SEARCH_CONCURRENCY].
     */
    private class ConcurrencyProbeCatalogue(
        private val sourceCount: Int,
        private val delayMs: Long,
    ) : Catalogue {
        override val description: String = "concurrency probe"
        override val isDemo: Boolean = true

        private val inFlight = java.util.concurrent.atomic.AtomicInteger(0)
        val maxConcurrent = java.util.concurrent.atomic.AtomicInteger(0)
        val started = java.util.concurrent.atomic.AtomicInteger(0)

        override suspend fun sources(): List<SourceRef> = (1..sourceCount).map { index ->
            SourceRef(
                id = "probe.$index",
                name = "探针源 $index",
                lang = "zh",
                extension = "probe",
                supportsLatest = true,
            )
        }

        override suspend fun popular(sourceId: String, page: Int): CataloguePage =
            CataloguePage(items = emptyList(), hasNextPage = false)

        override suspend fun latest(sourceId: String, page: Int): CataloguePage =
            CataloguePage(items = emptyList(), hasNextPage = false)

        override suspend fun search(sourceId: String, query: String, page: Int): CataloguePage {
            started.incrementAndGet()
            val current = inFlight.incrementAndGet()
            maxConcurrent.updateAndGet { previous -> maxOf(previous, current) }
            try {
                delay(delayMs)
                return CataloguePage(
                    items = listOf(
                        MangaSummary(
                            sourceId = sourceId,
                            url = "https://probe.test/$sourceId/$query",
                            title = "$sourceId:$query",
                            coverSeed = 1,
                        ),
                    ),
                    hasNextPage = false,
                )
            } finally {
                inFlight.decrementAndGet()
            }
        }

        override suspend fun details(sourceId: String, mangaUrl: String): MangaDetails =
            error("not used by the search screen")
    }
}
