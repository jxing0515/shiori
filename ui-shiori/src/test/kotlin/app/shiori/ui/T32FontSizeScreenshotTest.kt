package app.shiori.ui

import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.data.HistoryStore
import app.shiori.ui.model.HistoryEntry
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.theme.ShioriTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * T32 — font-size patch evidence.
 *
 * Two pages are captured on the same scene (same window, same demo data) so the before/after
 * pictures differ only by the typography: the library (grid, titles + author lines) and the
 * history list (bodyMedium title + bodySmall subtitle). Row heights are printed so the density
 * change is measured, not estimated.
 *
 * The "before" images were captured on the pre-T32 build; this class now captures the "after"
 * images of the same two pages.
 */
@OptIn(ExperimentalTestApi::class)
class T32FontSizeScreenshotTest {

    private val evidenceDir: File
        get() = File(
            System.getProperty("shiori.evidenceDir") ?: "build/evidence",
            "t32",
        ).apply { mkdirs() }

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private val libraryEntries = listOf(
        MangaSummary(
            sourceId = "100",
            url = "https://example.test/manga/1",
            title = "深海图书馆",
            author = "夜航员",
            unreadCount = 3,
        ),
        MangaSummary(
            sourceId = "100",
            url = "https://example.test/manga/2",
            title = "第七次列车",
            author = "月台管理员",
            unreadCount = 0,
        ),
        MangaSummary(
            sourceId = "100",
            url = "https://example.test/manga/3",
            title = "猫在图书馆上班",
            author = "馆长",
            unreadCount = 1,
        ),
        MangaSummary(
            sourceId = "100",
            url = "https://example.test/manga/4",
            title = "雾港的守夜人 · 一个很长很长的中文标题用来观察折行",
            author = "灯塔",
            unreadCount = 7,
        ),
    )

    private val historyEntries = listOf(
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
            chapterName = "第 8 话 · 借阅登记处",
            readAt = 1_795_200_000_000L,
            coverSeed = "猫在图书馆上班".hashCode(),
            read = true,
            lastPageRead = 0,
        ),
    )

    private class FixedHistoryStore(initial: List<HistoryEntry>) : HistoryStore {
        private val state = MutableStateFlow(initial.sortedByDescending { it.readAt })
        override val entries: StateFlow<List<HistoryEntry>> = state
        override suspend fun refresh() = Unit
        override suspend fun delete(historyIds: List<Long>) = Unit
        override suspend fun clearAll() = Unit
    }

    @Test
    fun captureLibrary() = runComposeUiTest {
        setContent {
            ShioriTheme {
                ShioriApp(
                    catalogue = DemoCatalogue(latencyMillis = 0),
                    libraryStore = DemoLibraryStore(libraryEntries),
                    buildInfo = buildInfo,
                    navigator = ShioriNavigator(ShioriRoute.Library),
                )
            }
        }
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithText("深海图书馆").fetchSemanticsNodes().isNotEmpty()
        }
        val title = onAllNodesWithText("深海图书馆").fetchSemanticsNodes().first()
        println("T32 library-title-height=${title.boundsInRoot.height}")
        capture("t32-01-library-after")
    }

    @Test
    fun captureHistoryList() = runComposeUiTest {
        setContent {
            ShioriTheme {
                ShioriApp(
                    catalogue = DemoCatalogue(latencyMillis = 0),
                    libraryStore = DemoLibraryStore(),
                    buildInfo = buildInfo,
                    navigator = ShioriNavigator(ShioriRoute.History),
                    historyStore = FixedHistoryStore(historyEntries),
                )
            }
        }
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(ShioriTestTags.historyRow(1)).fetchSemanticsNodes().isNotEmpty()
        }
        val rowHeight = onNodeWithTag(ShioriTestTags.historyRow(1))
            .fetchSemanticsNode().boundsInRoot.height
        println("T32 history-row-height=$rowHeight")
        capture("t32-02-history-after")
    }

    private fun ComposeUiTest.capture(name: String) {
        waitForIdle()
        repeat(3) {
            mainClock.advanceTimeByFrame()
            waitForIdle()
        }
        ImageIO.write(
            onRoot().captureToImage().toAwtImage(),
            "png",
            File(evidenceDir, "$name.png"),
        )
    }
}


