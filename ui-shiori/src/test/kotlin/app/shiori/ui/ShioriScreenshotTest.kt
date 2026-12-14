package app.shiori.ui

import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.data.HistoryStore
import app.shiori.ui.data.UpdatesStore
import app.shiori.ui.model.HistoryEntry
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.model.UpdateEntry
import app.shiori.ui.theme.ShioriTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * Renders every main screen through the real Compose tree and writes PNGs to
 * `docs/evidence/` — visual evidence without needing a human at the window. Sizes come from the
 * Compose test scene, so nothing here depends on the host display.
 */
@OptIn(ExperimentalTestApi::class)
class ShioriScreenshotTest {

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
        portedFiles = listOf(
            "ActionButton", "Badges", "CollapsibleBox", "LabeledCheckbox", "LazyColumnWithAction",
            "LazyGrid", "LazyList", "LinkIcon", "ListGroupHeader", "Pill", "material/AlertDialog",
            "material/Constants", "material/IconToggleButton", "material/NavigationBar",
            "material/NavigationRail", "material/PullRefresh", "material/Scaffold",
            "material/Surface", "material/Tabs", "screens/LoadingScreen", "theme/Color",
            "theme/Typography", "util/LazyListState", "util/PaddingValues",
        ),
        adaptedFiles = listOf(
            "components/CircularProgressIndicator", "components/VerticalFastScroller",
            "screens/EmptyScreen", "screens/InfoScreen", "util/Modifier", "util/Scrollbar",
        ),
    )

    private val evidenceDir: File
        get() = File(System.getProperty("shiori.evidenceDir") ?: "build/evidence").apply { mkdirs() }

    private class ScreenshotHistoryStore(initial: List<HistoryEntry>) : HistoryStore {
        private val state = MutableStateFlow(initial.sortedByDescending { it.readAt })
        override val entries: StateFlow<List<HistoryEntry>> = state.asStateFlow()
        override suspend fun refresh() = Unit
        override suspend fun delete(historyIds: List<Long>) = Unit
        override suspend fun clearAll() = Unit
    }

    private class ScreenshotUpdatesStore(initial: List<UpdateEntry>) : UpdatesStore {
        private val state = MutableStateFlow(initial.sortedByDescending { it.latestUpload })
        override val entries: StateFlow<List<UpdateEntry>> = state.asStateFlow()
        override suspend fun refresh() = Unit
    }

    private val screenshotHistory = listOf(
        HistoryEntry(
            id = 1,
            mangaId = 11,
            sourceId = "100",
            mangaUrl = "https://example.test/manga/1",
            title = "深海图书馆",
            chapterName = "第 42 话 · 潮水的书签",
            readAt = 1_795_400_000_000L,
            coverSeed = "深海图书馆".hashCode(),
            read = true,
            lastPageRead = 18,
        ),
        HistoryEntry(
            id = 2,
            mangaId = 12,
            sourceId = "100",
            mangaUrl = "https://example.test/manga/2",
            title = "第七次列车",
            chapterName = "第 13 话",
            readAt = 1_795_300_000_000L,
            coverSeed = "第七次列车".hashCode(),
            read = true,
            lastPageRead = 7,
        ),
        HistoryEntry(
            id = 3,
            mangaId = 13,
            sourceId = "100",
            mangaUrl = "https://example.test/manga/3",
            title = "猫在图书馆上班",
            chapterName = "第 8 话",
            readAt = 1_795_200_000_000L,
            coverSeed = "猫在图书馆上班".hashCode(),
            read = true,
            lastPageRead = 0,
        ),
    )

    private val screenshotUpdates = listOf(
        UpdateEntry(
            mangaId = 11,
            sourceId = "100",
            mangaUrl = "https://example.test/manga/1",
            title = "深海图书馆",
            latestUpload = 1_795_400_000_000L,
            unreadCount = 3,
            chapterCount = 80,
            coverSeed = "深海图书馆".hashCode(),
        ),
        UpdateEntry(
            mangaId = 12,
            sourceId = "100",
            mangaUrl = "https://example.test/manga/2",
            title = "第七次列车",
            latestUpload = 1_795_300_000_000L,
            unreadCount = 0,
            chapterCount = 61,
            coverSeed = "第七次列车".hashCode(),
        ),
        UpdateEntry(
            mangaId = 13,
            sourceId = "100",
            mangaUrl = "https://example.test/manga/3",
            title = "猫在图书馆上班",
            latestUpload = 1_795_200_000_000L,
            unreadCount = 1,
            chapterCount = 28,
            coverSeed = "猫在图书馆上班".hashCode(),
        ),
    )

    @Test
    fun captureAllMainScreens() = runComposeUiTest {
        val catalogue = DemoCatalogue(latencyMillis = 0)
        val library = DemoLibraryStore()
        val laterChapter = runBlocking {
            val url = catalogue.popular("demo.mangadex", 1).items.first { it.title == "深海图书馆" }.url
            catalogue.details("demo.mangadex", url).chapters[10]
        }

        setContent {
            ShioriTheme {
                ShioriApp(
                    catalogue = catalogue,
                    libraryStore = library,
                    buildInfo = buildInfo,
                    historyStore = ScreenshotHistoryStore(screenshotHistory),
                    updatesStore = ScreenshotUpdatesStore(screenshotUpdates),
                )
            }
        }

        onNodeWithTag(ShioriTestTags.NAV_RAIL).assertIsDisplayed()
        capture("t4-01-library-empty")

        onNodeWithTag(ShioriTestTags.railItem("browse")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.source("demo.mangadex")).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t4-02-browse-sources")

        onNodeWithTag(ShioriTestTags.source("demo.mangadex")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("深海图书馆").fetchSemanticsNodes().isNotEmpty()
        }
        capture("t4-03-source-catalogue")

        onNodeWithContentDescription("搜索").performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.SEARCH_FIELD).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.SEARCH_FIELD).performTextInput("深海")
        onNodeWithTag(ShioriTestTags.SEARCH_FIELD).performKeyInput { pressKey(Key.Enter) }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.SEARCH_RESULTS).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t4-04-search-results")

        onNodeWithText("深海图书馆").performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.MANGA_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t4-05-manga-detail")

        onNodeWithTag(ShioriTestTags.MANGA_CONTENT).performScrollToNode(
            hasTestTag(ShioriTestTags.CHAPTER_HEADER),
        )
        onNodeWithTag(ShioriTestTags.CHAPTER_HEADER).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.MANGA_CONTENT).performScrollToNode(
            hasTestTag(ShioriTestTags.chapter(laterChapter.url)),
        )
        onNodeWithTag(ShioriTestTags.chapter(laterChapter.url)).assertIsDisplayed()
        capture("t4-06-chapter-list")

        onNodeWithTag(ShioriTestTags.BOOKMARK_TOGGLE).performClick()
        waitUntil(timeoutMillis = 5_000) { library.entries.value.isNotEmpty() }

        onNodeWithTag(ShioriTestTags.railItem("library")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("1 部作品").fetchSemanticsNodes().isNotEmpty()
        }
        capture("t4-07-library-filled")

        // --- T10: the three new main tabs ---------------------------------------------
        onNodeWithTag(ShioriTestTags.railItem("updates")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.updateRow(11)).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t10-01-updates")

        onNodeWithTag(ShioriTestTags.railItem("history")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.historyRow(1)).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t10-02-history")

        onNodeWithTag(ShioriTestTags.historyRow(1)).performTouchInput { longClick() }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("已选择 1 项").fetchSemanticsNodes().isNotEmpty()
        }
        capture("t10-03-history-selection")
        onNodeWithContentDescription("返回").performClick()

        onNodeWithTag(ShioriTestTags.railItem("more")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.MORE_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t10-04-more")

        onNodeWithTag(ShioriTestTags.MORE_ABOUT_ENTRY).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.ABOUT_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t4-08-about")

        val written = evidenceDir.listFiles { file -> file.name.endsWith(".png") }.orEmpty()
        assertTrue("expected at least 12 screenshots in ${evidenceDir.path}", written.size >= 12)
    }

    private fun ComposeUiTest.capture(name: String) {
        val image = onRoot().captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(evidenceDir, "$name.png"))
    }
}
