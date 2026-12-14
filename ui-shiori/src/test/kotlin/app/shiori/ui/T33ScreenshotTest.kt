package app.shiori.ui

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.model.LibraryDisplayMode
import app.shiori.ui.model.LibrarySort
import app.shiori.ui.model.LibrarySortType
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.ShioriSettings
import app.shiori.ui.settings.ThemeMode
import app.shiori.ui.theme.ShioriTheme
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * T33 evidence: the five display modes really render five layouts, plus the panel's open state.
 *
 * Same window, same demo shelf, same typography — only the persisted display mode changes, so the
 * screenshots are a fair comparison of the layouts and not of the data.
 */
@OptIn(ExperimentalTestApi::class)
class T33ScreenshotTest {

    private val evidenceDir: File
        get() = File(
            System.getProperty("shiori.evidenceDir") ?: "build/evidence",
            "t33",
        ).apply { mkdirs() }

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private val titles = listOf(
        "深海图书馆",
        "第七次列车",
        "猫在图书馆上班",
        "雾港的守夜人",
        "春日部的旧书店",
        "最后一班电车",
        "云端邮差",
        "琥珀色的夏天",
        "无人的电影院",
        "钟楼下的约定",
        "海边的旧相机",
        "夜航西飞",
    )

    private val entries: List<MangaSummary> = titles.mapIndexed { index, title ->
        MangaSummary(
            sourceId = "100",
            url = "https://ex.test/manga/${index + 1}",
            title = title,
            author = "作者 %02d".format(index + 1),
            chapterCount = 12 + index,
            unreadCount = index % 4,
            lastUpdate = 1_795_400_000_000L - index * 86_400_000L,
            dateAdded = 1_700_000_000_000L + index * 86_400_000L,
            trackerScore = if (index % 3 == 0) null else 6.0 + index % 4,
            coverSeed = title.hashCode(),
        )
    }

    private fun openShelf(
        test: ComposeUiTest,
        mode: LibraryDisplayMode,
        columns: Int,
        sort: LibrarySort = LibrarySort.default,
    ) {
        test.setContent {
            ShioriTheme(themeMode = ThemeMode.LIGHT) {
                ShioriApp(
                    catalogue = DemoCatalogue(latencyMillis = 0),
                    libraryStore = DemoLibraryStore(entries),
                    buildInfo = buildInfo,
                    navigator = ShioriNavigator(ShioriRoute.Library),
                    settingsStore = InMemorySettingsStore(
                        ShioriSettings(
                            onboardingDone = true,
                            libraryDisplayMode = mode,
                            libraryColumns = columns,
                            librarySort = sort,
                        ),
                    ),
                )
            }
        }
        test.waitUntil(timeoutMillis = 10_000) {
            test.onAllNodesWithTag(ShioriTestTags.manga(entries.first().url))
                .fetchSemanticsNodes().isNotEmpty()
        }
        test.waitForIdle()
    }

    @Test
    fun captureCompactGrid() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openShelf(this, LibraryDisplayMode.COMPACT_GRID, columns = 5)
        capture("t33-01-compact-grid")
    }

    @Test
    fun captureComfortableGrid() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openShelf(this, LibraryDisplayMode.COMFORTABLE_GRID, columns = 5)
        capture("t33-02-comfortable-grid")
    }

    @Test
    fun captureList() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openShelf(this, LibraryDisplayMode.LIST, columns = 0)
        capture("t33-03-list")
    }

    @Test
    fun captureCoverOnlyGrid() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openShelf(this, LibraryDisplayMode.COVER_ONLY_GRID, columns = 6)
        capture("t33-04-cover-only-grid")
    }

    @Test
    fun capturePanoramaGrid() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openShelf(this, LibraryDisplayMode.COMFORTABLE_GRID_PANORAMA, columns = 4)
        capture("t33-05-panorama-grid")
    }

    @Test
    fun capturePanelOpen() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openShelf(
            this,
            LibraryDisplayMode.COMPACT_GRID,
            columns = 4,
            sort = LibrarySort(LibrarySortType.LAST_UPDATE, ascending = false),
        )
        onNodeWithTag(ShioriTestTags.LIBRARY_FILTER_SORT).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.LIBRARY_PANEL).fetchSemanticsNodes().isNotEmpty()
        }
        waitForIdle()
        capture("t33-06-panel-open")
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
