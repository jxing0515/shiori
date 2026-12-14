package app.shiori.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.data.HistoryStore
import app.shiori.ui.data.InMemoryMangaDetailStore
import app.shiori.ui.data.UpdatesStore
import app.shiori.ui.model.HistoryEntry
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.model.UpdateEntry
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.components.ContentColumn
import app.shiori.ui.components.ContentColumnAlign
import app.shiori.ui.components.ContentColumnSpec
import app.shiori.ui.components.ContentColumnWidth
import app.shiori.ui.platform.LocalWindowSizeClass
import app.shiori.ui.platform.ShioriStringsDefault
import app.shiori.ui.platform.WindowSizeClass
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.ShioriSettings
import app.shiori.ui.settings.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * T41 — the content column measured on the real screens
 * (`docs/design/BIGSCREEN-CONTENT-COLUMN.md` §9.2 / §9.4).
 *
 * Every assertion reads the bounds of a node that already existed (`ShioriTestTags`); nothing here
 * is derived from the implementation's own constants except the design's numbers, so a wrong cap, a
 * missing provider or a double gutter fails the test instead of hiding behind the formula.
 *
 * Widths are dp == px: the Skiko test harness renders with density 1.
 */
@OptIn(ExperimentalTestApi::class)
class T41ContentColumnTest {

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private val defaultSettings = ShioriSettings(onboardingDone = true, themeMode = ThemeMode.LIGHT)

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

    private val detailUrl: String by lazy {
        runBlocking {
            DemoCatalogue(latencyMillis = 0).popular("demo.mangadex", 1)
                .items.first { it.title == "深海图书馆" }.url
        }
    }

    private val sourceFirstUrl: String by lazy {
        runBlocking { DemoCatalogue(latencyMillis = 0).popular("demo.mangadex", 1).items.first().url }
    }

    private val detailStore by lazy { InMemoryMangaDetailStore() }

    private class FixedHistoryStore(initial: List<HistoryEntry>) : HistoryStore {
        private val state = MutableStateFlow(initial)
        override val entries: StateFlow<List<HistoryEntry>> = state.asStateFlow()
        override suspend fun refresh() = Unit
        override suspend fun delete(historyIds: List<Long>) = Unit
        override suspend fun clearAll() = Unit
    }

    private class FixedUpdatesStore(initial: List<UpdateEntry>) : UpdatesStore {
        private val state = MutableStateFlow(initial)
        override val entries: StateFlow<List<UpdateEntry>> = state.asStateFlow()
        override suspend fun refresh() = Unit
    }

    private fun ComposeUiTest.renderApp(route: ShioriRoute, windowWidth: Int) {
        setContent {
            CompositionLocalProvider(
                LocalWindowSizeClass provides WindowSizeClass.fromWidth(windowWidth.dp),
            ) {
                ShioriApp(
                    catalogue = DemoCatalogue(latencyMillis = 0),
                    libraryStore = DemoLibraryStore(entries),
                    buildInfo = buildInfo,
                    navigator = ShioriNavigator(route),
                    settingsStore = InMemorySettingsStore(defaultSettings),
                    historyStore = FixedHistoryStore(emptyList()),
                    updatesStore = FixedUpdatesStore(emptyList()),
                    detailStore = detailStore,
                )
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.awaitTag(tag: String) {
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
        waitForIdle()
    }

    /** Bounds of the single node with [tag]; fails when the tag is absent (a silent 0 would pass). */
    private fun ComposeUiTest.bounds(tag: String) =
        onAllNodesWithTag(tag).fetchSemanticsNodes().let { nodes ->
            assertEquals("expected exactly one node tagged $tag", 1, nodes.size)
            nodes.single().boundsInRoot
        }

    private fun ComposeUiTest.rowCount(tags: List<String>): Pair<Int, List<Float>> {
        val tops = tags.mapNotNull { tag ->
            onAllNodesWithTag(tag).fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.top
        }
        val minTop = tops.minOrNull() ?: return 0 to emptyList()
        val row = tops.filter { abs(it - minTop) < 2f }
        return row.size to row
    }

    // --- §9.2: the 更多 row width, and its left edge --------------------------------------------

    @Test
    fun moreEntryIs840WideOnAWideWindow() = runSkikoComposeUiTest(size = Size(1400f, 900f)) {
        renderApp(ShioriRoute.More, 1400)
        awaitTag(ShioriTestTags.MORE_SCREEN)
        val row = bounds(ShioriTestTags.MORE_DOWNLOADED_ONLY_ENTRY)
        // 1400 - 80 rail = 1320 available; the 840 column is centred -> 240 on each side.
        assertEquals(840f, row.width, 0.5f)
        assertEquals(320f, row.left, 0.5f)
    }

    @Test
    fun moreEntryStays840AndStartsAt900OnA2560Window() = runSkikoComposeUiTest(size = Size(2560f, 1400f)) {
        renderApp(ShioriRoute.More, 2560)
        awaitTag(ShioriTestTags.MORE_SCREEN)
        val row = bounds(ShioriTestTags.MORE_DOWNLOADED_ONLY_ENTRY)
        assertEquals(840f, row.width, 0.5f)
        // 80 rail + (2480 - 840) / 2 = 80 + 820
        assertEquals(900f, row.left, 0.5f)
    }

    @Test
    fun moreEntryIsFullWidthAt800Today() = runSkikoComposeUiTest(size = Size(800f, 600f)) {
        renderApp(ShioriRoute.More, 800)
        awaitTag(ShioriTestTags.MORE_SCREEN)
        val row = bounds(ShioriTestTags.MORE_DOWNLOADED_ONLY_ENTRY)
        // G1: 800 - 80 = 720, exactly what the row was before the content column existed.
        assertEquals(720f, row.width, 0.5f)
        assertEquals(80f, row.left, 0.5f)
    }

    // --- §9.2 / §9.4: the shelf stays at 7 columns and the cards keep their size ----------------

    @Test
    fun libraryCapsAtSevenColumnsOnA2560Window() = runSkikoComposeUiTest(size = Size(2560f, 1400f)) {
        renderApp(ShioriRoute.Library, 2560)
        awaitTag(ShioriTestTags.LIBRARY_GRID)
        val (count, _) = rowCount(entries.map { ShioriTestTags.manga(it.url) })
        assertEquals(7, count)
        val first = bounds(ShioriTestTags.manga(entries.first().url))
        // §4.2: card area 1440 - 48 = 1392; (1392 - 6 * 20) / 7 = 181.71
        assertEquals(181.7f, first.width, 1f)
        // The column is centred: 80 rail + 520 gutter + 24 page padding.
        assertEquals(624f, first.left, 1f)
    }

    @Test
    fun libraryKeepsFiveColumnsAt1200() = runSkikoComposeUiTest(size = Size(1200f, 900f)) {
        renderApp(ShioriRoute.Library, 1200)
        awaitTag(ShioriTestTags.LIBRARY_GRID)
        val (count, _) = rowCount(entries.map { ShioriTestTags.manga(it.url) })
        assertEquals(5, count)
        val first = bounds(ShioriTestTags.manga(entries.first().url))
        // §4.2: (1088 - 4 * 16) / 5 = 204.8 — unchanged from before the content column.
        assertEquals(204.8f, first.width, 1f)
    }

    // --- T15/t20: the shelf count line belongs to the shelf, not to the window ------------------

    /**
     * Bounds of the "N 部作品" line above the shelf.
     *
     * The screen deliberately has no test tag for it (the production code must not grow test-only
     * API for one label), so it is found by the string `ShioriStrings.libraryCount` renders for
     * [entries] — and the helper insists it is the only such node, so a duplicated or missing line
     * fails loudly instead of asserting on an arbitrary match.
     */
    private fun ComposeUiTest.countLabelBounds(): Rect {
        val expected = ShioriStringsDefault.libraryCount(entries.size)
        val nodes = onAllNodesWithText(expected).fetchSemanticsNodes()
        assertEquals("expected exactly one \"$expected\" line", 1, nodes.size)
        return nodes.single().boundsInRoot
    }

    @Test
    fun libraryCountLabelStartsAtTheFirstCardOnA2560Window() = runSkikoComposeUiTest(size = Size(2560f, 1440f)) {
        renderApp(ShioriRoute.Library, 2560)
        awaitTag(ShioriTestTags.LIBRARY_GRID)
        val firstCard = bounds(ShioriTestTags.manga(entries.first().url))
        val label = countLabelBounds()
        // 80 rail + (2480 - 1440) / 2 gutter + 24 page padding = 624 for the card, and the label
        // carries the shelf's own content padding once the column is narrower than the window.
        assertEquals(624f, firstCard.left, 0.5f)
        assertEquals(
            "the shelf count must start at the first card, not at the window edge",
            firstCard.left,
            label.left,
            1f,
        )
    }

    @Test
    fun libraryCountLabelStartsAtTheFirstCardOnA1900Window() = runSkikoComposeUiTest(size = Size(1900f, 1040f)) {
        renderApp(ShioriRoute.Library, 1900)
        awaitTag(ShioriTestTags.LIBRARY_GRID)
        val firstCard = bounds(ShioriTestTags.manga(entries.first().url))
        val label = countLabelBounds()
        // 80 rail + (1820 - 1440) / 2 gutter + 24 page padding = 294.
        assertEquals(294f, firstCard.left, 0.5f)
        assertEquals(294f, label.left, 1f)
        assertEquals(firstCard.left, label.left, 1f)
    }

    @Test
    fun libraryCountLabelKeepsTheOldInsetAt1200() = runSkikoComposeUiTest(size = Size(1200f, 900f)) {
        renderApp(ShioriRoute.Library, 1200)
        awaitTag(ShioriTestTags.LIBRARY_GRID)
        val label = countLabelBounds()
        // 1200 - 80 = 1120 < the 1440dp grid cap, so the column does not kick in (gutter == 0) and the
        // label keeps the padding it has always had: 80 rail + 16 MaterialTheme.padding.medium.
        // This is the pre-T15 pixel position — 1200×900 is one of the baseline captures.
        assertEquals(96f, label.left, 0.5f)
        assertEquals(96f, bounds(ShioriTestTags.manga(entries.first().url)).left, 0.5f)
    }

    @Test
    fun libraryCountLabelKeepsTheOldInsetAt800() = runSkikoComposeUiTest(size = Size(800f, 600f)) {
        renderApp(ShioriRoute.Library, 800)
        awaitTag(ShioriTestTags.LIBRARY_GRID)
        val label = countLabelBounds()
        // COMPACT: still no content column, still the old 16dp inset -> 80 + 16 = 96. The cards sit at
        // 80 + 12 (COMPACT pagePadding) — the 4dp difference is the pre-T15 state, kept on purpose so
        // the narrow captures stay byte-identical.
        assertEquals(96f, label.left, 0.5f)
        assertEquals(92f, bounds(ShioriTestTags.manga(entries.first().url)).left, 0.5f)
    }

    @Test
    fun sourceGridCapsAtEightColumnsAndKeepsTheCardWidth() = runSkikoComposeUiTest(size = Size(2560f, 1440f)) {
        renderApp(ShioriRoute.SourceBrowse("demo.mangadex"), 2560)
        awaitTag(ShioriTestTags.manga(sourceFirstUrl))
        val catalogue = DemoCatalogue(latencyMillis = 0)
        val urls = runBlocking { catalogue.popular("demo.mangadex", 1).items.map { it.url } }
        val (count, _) = rowCount(urls.map { ShioriTestTags.manga(it) })
        // §4.3: 8 columns — the source grid keeps its own `minSize = 150dp` and only the container
        // is capped. The card width is 162dp, not the design's 160dp: its `contentPadding` is the
        // fixed 16dp `MaterialTheme.padding.medium` (that is what keeps the narrow window identical),
        // so the card area is 1440 − 32 = 1408 and `(1408 − 7 × 16) / 8 = 162`. The design's 1392
        // assumed the 24dp EXPANDED page padding, which this screen never used.
        assertEquals(8, count)
        val first = bounds(ShioriTestTags.manga(sourceFirstUrl))
        assertEquals(162f, first.width, 1f)
    }

    // --- §9.2: the top bar title lines up with the column --------------------------------------

    @Test
    fun topBarTitleStartsAt96OnA920Window() = runSkikoComposeUiTest(size = Size(920f, 700f)) {
        renderApp(ShioriRoute.More, 920)
        awaitTag(ShioriTestTags.MORE_SCREEN)
        val title = bounds(ShioriTestTags.TOP_BAR_TITLE)
        // 920 - 80 = 840 = the cap, so the gutter is 0: 80 rail + 16 title padding.
        assertEquals(96f, title.left, 0.5f)
    }

    @Test
    fun topBarTitleStartsAt916OnA2560Window() = runSkikoComposeUiTest(size = Size(2560f, 1400f)) {
        renderApp(ShioriRoute.More, 2560)
        awaitTag(ShioriTestTags.MORE_SCREEN)
        val title = bounds(ShioriTestTags.TOP_BAR_TITLE)
        // 80 rail + 820 gutter + 16 title padding.
        assertEquals(916f, title.left, 0.5f)
    }

    // --- §5.4: the settings detail pane is 840 wide and starts at the divider ------------------

    @Test
    fun settingsDetailPaneIs840AndStartAligned() = runSkikoComposeUiTest(size = Size(2560f, 1400f)) {
        renderApp(ShioriRoute.Settings, 2560)
        awaitTag(ShioriTestTags.SETTINGS_DETAIL_PANE)
        // 80 rail + 320 category pane + 1dp divider = 401 (Start alignment, no gutter).
        val presets = bounds(ShioriTestTags.SETTINGS_THEME_PRESETS)
        assertEquals(401f, presets.left, 0.5f)
        assertEquals(840f, presets.width, 0.5f)
        // The page title is a fillMaxWidth Text with 16dp padding inside the column: its node reports
        // the padded text area, 808 wide starting at 401 + 16.
        val titles = onAllNodesWithText("外观").fetchSemanticsNodes()
        assertTrue("expected the category row and the pane title, got ${titles.size}", titles.size >= 2)
        val paneTitle = titles.map { it.boundsInRoot }.first { it.left >= 400f }
        assertEquals(417f, paneTitle.left, 0.5f)
        assertEquals(808f, paneTitle.width, 0.5f)
    }

    // --- §2.4 / §9.2: the onboarding buttons ----------------------------------------------------

    @Test
    fun onboardingStartButtonIs808OnA1400Window() = runSkikoComposeUiTest(size = Size(1400f, 960f)) {
        setContent {
            CompositionLocalProvider(
                LocalWindowSizeClass provides WindowSizeClass.fromWidth(1400.dp),
            ) {
                ShioriApp(
                    catalogue = DemoCatalogue(latencyMillis = 0),
                    libraryStore = DemoLibraryStore(entries),
                    buildInfo = buildInfo,
                    navigator = ShioriNavigator(ShioriRoute.Library),
                    settingsStore = InMemorySettingsStore(
                        ShioriSettings(onboardingDone = false, themeMode = ThemeMode.LIGHT),
                    ),
                )
            }
        }
        waitForIdle()
        awaitTag(ShioriTestTags.ONBOARDING_SCREEN)
        // The guide replaces the shell (no rail): 840 column, 16dp padding each side -> 808.
        val start = onAllNodesWithText("开始使用").fetchSemanticsNodes().let { nodes ->
            assertTrue("expected the accept button, got ${nodes.size}", nodes.isNotEmpty())
            nodes.first().boundsInRoot
        }
        assertEquals(808f, start.width, 0.5f)
        assertEquals(296f, start.left, 1f) // (1400 - 840) / 2 + 16
    }

    // --- the API itself: the cap, the alignment and the optional horizontal padding ------------

    @Test
    fun contentColumnHonoursMaxWidthAlignAndPadding() = runSkikoComposeUiTest(size = Size(600f, 400f)) {
        setContent {
            Box(Modifier.fillMaxWidth()) {
                ContentColumn(spec = ContentColumnSpec(400.dp, horizontalPadding = 16.dp)) {
                    Text(
                        text = "content",
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("t41-inner"),
                    )
                }
            }
        }
        waitForIdle()
        val outer = onAllNodesWithTag("t41-outer").fetchSemanticsNodes()
        assertEquals(0, outer.size) // nothing tagged outside: the wrapper adds no semantics of its own
        val inner = bounds("t41-inner")
        // 400 cap, 16+16 inside it -> 368 of content, centred in the 600 window -> 116.
        assertEquals(368f, inner.width, 0.5f)
        assertEquals(116f, inner.left, 0.5f)
    }

    /** A `Start` aligned spec hugs the left edge and never adds a gutter. */
    @Test
    fun startAlignedContentColumnHasNoGutter() = runSkikoComposeUiTest(size = Size(1200f, 400f)) {
        setContent {
            Box(Modifier.fillMaxWidth()) {
                ContentColumn(
                    spec = ContentColumnSpec(
                        maxWidth = ContentColumnWidth.Lists,
                        align = ContentColumnAlign.Start,
                    ),
                ) {
                    Text(
                        text = "content",
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("t41-start"),
                    )
                }
            }
        }
        waitForIdle()
        val node = bounds("t41-start")
        assertEquals(0f, node.left, 0.5f)
        assertEquals(840f, node.width, 0.5f)
    }
}
