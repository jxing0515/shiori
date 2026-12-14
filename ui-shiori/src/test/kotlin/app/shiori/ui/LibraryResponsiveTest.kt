package app.shiori.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.platform.LibraryGrid
import app.shiori.ui.platform.LocalWindowSizeClass
import app.shiori.ui.platform.WindowSizeClass
import app.shiori.ui.screens.LibraryScreen
import app.shiori.ui.theme.ShioriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs

/**
 * T28 — the real library layout at 800 / 1200 / 2000 widths.
 *
 * The scene is the actual window size, the shell renders its 80dp rail, and the grid uses the
 * measured content width. Columns are counted from the first row of rendered items, i.e. from what
 * the layout really produced — not from the formula in isolation (that is `ResponsiveLayoutTest`).
 * Each width also writes a screenshot for the before/after evidence table.
 */
@OptIn(ExperimentalTestApi::class)
class LibraryResponsiveTest {

    private val evidenceDir: File
        get() = File(System.getProperty("shiori.evidenceDir") ?: "build/evidence").apply { mkdirs() }

    private val buildInfo = ShioriBuildInfo(
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private val entries: List<MangaSummary> = (1..24).map { index ->
        MangaSummary(
            sourceId = "100",
            url = "https://ex.test/manga/$index",
            title = "作品 %02d".format(index),
            author = "作者 $index",
            chapterCount = 20 + index,
            unreadCount = index % 4,
            coverSeed = index,
        )
    }

    private fun ComposeUiTest.renderLibrary(windowWidth: Int) {
        setContent {
            CompositionLocalProvider(
                LocalWindowSizeClass provides WindowSizeClass.fromWidth(windowWidth.dp),
            ) {
                ShioriTheme(themeMode = app.shiori.ui.settings.ThemeMode.LIGHT) {
                    ShioriApp(
                        catalogue = DemoCatalogue(latencyMillis = 0),
                        libraryStore = DemoLibraryStore(entries),
                        buildInfo = buildInfo,
                        navigator = ShioriNavigator(ShioriRoute.Library),
                    )
                }
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.LIBRARY_GRID).fetchSemanticsNodes().isNotEmpty()
        }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.manga(entries.first().url)).fetchSemanticsNodes().isNotEmpty()
        }
        waitForIdle()
    }

    /** Number of items on the topmost rendered row = the grid's real column count. */
    private fun ComposeUiTest.firstRowCount(minTop: Float? = null): Int {
        val tops = entries.mapNotNull { manga ->
            onAllNodesWithTag(ShioriTestTags.manga(manga.url))
                .fetchSemanticsNodes()
                .firstOrNull()
                ?.boundsInRoot
                ?.top
        }
        val top = minTop ?: tops.minOrNull() ?: return 0
        return tops.count { abs(it - top) < 2f }
    }

    private fun ComposeUiTest.capture(name: String) {
        waitForIdle()
        repeat(3) {
            mainClock.advanceTimeByFrame()
            waitForIdle()
        }
        val image = onRoot().captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(evidenceDir, "$name.png"))
    }

    @Test
    fun libraryAt800UsesThreeColumns() = runSkikoComposeUiTest(size = Size(800f, 900f)) {
        renderLibrary(800)
        assertEquals(3, firstRowCount())
        assertEquals(
            "the formula and the rendered grid must agree",
            LibraryGrid.columnCountForWindow(800.dp, LibraryGrid.NavigationRailWidth, WindowSizeClass.COMPACT),
            firstRowCount(),
        )
        assertNoHorizontalOverflow(windowWidth = 800f)
        capture("t28-01-library-800")
    }

    @Test
    fun libraryAt1200UsesFiveColumns() = runSkikoComposeUiTest(size = Size(1200f, 900f)) {
        renderLibrary(1200)
        assertEquals(5, firstRowCount())
        assertNoHorizontalOverflow(windowWidth = 1200f)
        capture("t28-02-library-1200")
    }

    @Test
    fun libraryAt2000CapsAtSevenColumns() = runSkikoComposeUiTest(size = Size(2000f, 900f)) {
        renderLibrary(2000)
        val columns = firstRowCount()
        // T41: the grid content column (1440dp) caps the shelf at 7 columns; this assertion used to
        // read 9 (`>= 8`), which was the uncapped behaviour the design replaced.
        assertEquals(7, columns)
        assertTrue("wide windows must not exceed the 7-column cap, got $columns", columns <= 7)
        assertNoHorizontalOverflow(windowWidth = 2000f)
        capture("t28-03-library-2000")
    }

    @Test
    fun minimumWindowStillLaysOutWithoutBreaking() = runSkikoComposeUiTest(size = Size(640f, 480f)) {
        renderLibrary(640)
        val columns = firstRowCount()
        assertEquals(2, columns)
        assertNoHorizontalOverflow(windowWidth = 640f)
        capture("t28-04-library-min-window")
    }

    /**
     * The "before" side of the typography comparison: exactly what `MaterialTheme(colorScheme=…)`
     * without a `typography` argument used to do (default family, i.e. platform fallback).
     *
     * Both sides use the same colour scheme and the same sample content, so the only variable is
     * the typeface/weights — the comparison is about text rendering, not colour.
     */
    @Test
    fun captureTypographyBefore() = runSkikoComposeUiTest(size = Size(560f, 380f)) {
        val scheme = lightColorScheme()
        setContent {
            MaterialTheme(colorScheme = scheme, typography = Typography()) {
                Surface(color = scheme.background, contentColor = scheme.onBackground) {
                    TypographySample()
                }
            }
        }
        waitForIdle()
        capture("t28-05-typography-before")
    }

    /** The "after" side: Shiori's explicit CJK typography on the same colour scheme/content. */
    @Test
    fun captureTypographyAfter() = runSkikoComposeUiTest(size = Size(560f, 380f)) {
        val scheme = lightColorScheme()
        setContent {
            MaterialTheme(colorScheme = scheme, typography = app.shiori.ui.theme.shioriTypography()) {
                Surface(color = scheme.background, contentColor = scheme.onBackground) {
                    TypographySample()
                }
            }
        }
        waitForIdle()
        capture("t28-06-typography-after")
    }

    @Composable
    private fun TypographySample() {
        Column(
            modifier = Modifier.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "书架 · Shiori",
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = "深海图书馆 第 42 话 · 潮水的书签",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(onClick = {}) {
                Text("开始阅读 Reader")
            }
            Text(
                text = "最近检查：2025-12-19 · 新增 7 章",
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }

    /** No item may stick out of the window (that is what a horizontal scrollbar would indicate). */
    private fun ComposeUiTest.assertNoHorizontalOverflow(windowWidth: Float) {
        entries.forEach { manga ->
            onAllNodesWithTag(ShioriTestTags.manga(manga.url)).fetchSemanticsNodes().forEach { node ->
                val right = node.boundsInRoot.right
                assertTrue(
                    "item ${manga.title} overflows the ${windowWidth}px window: right=$right",
                    right <= windowWidth + 0.5f,
                )
            }
        }
    }
}
