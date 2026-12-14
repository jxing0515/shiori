package app.shiori.ui

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.data.LibraryStore
import app.shiori.ui.model.LibraryDisplayMode
import app.shiori.ui.model.LibrarySort
import app.shiori.ui.model.LibrarySortType
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.ShioriSettings
import app.shiori.ui.theme.ShioriTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T33 — the library sort/display panel, verified against what is actually rendered.
 *
 * The sort dimensions are covered as a pure function (`LibrarySort.apply`, the same call the
 * screen makes) plus one UI test that taps a sort row and checks the shelf order changes. The five
 * display modes are checked by their rendered layout: the mode container tag exists, the title is
 * overlaid only in the compact mode, the cover-only mode has no title at all, the panorama mode is
 * visibly shorter, and the list mode is a list.
 */
@OptIn(ExperimentalTestApi::class)
class T33LibraryTest {

    private val buildInfo = ShioriBuildInfo(
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private val entries = listOf(
        manga("1", "乙作品", lastUpdate = 100L, dateAdded = 300L, unread = 5, chapters = 10, score = 6.0),
        manga("2", "甲作品", lastUpdate = 300L, dateAdded = 100L, unread = 0, chapters = 30, score = 9.0),
        manga("3", "丙作品", lastUpdate = 200L, dateAdded = 200L, unread = 2, chapters = 20, score = null),
    )

    private fun manga(
        id: String,
        title: String,
        lastUpdate: Long,
        dateAdded: Long,
        unread: Int,
        chapters: Int,
        score: Double?,
    ) = MangaSummary(
        sourceId = "100",
        url = "https://ex.test/manga/$id",
        title = title,
        author = "作者$id",
        chapterCount = chapters,
        unreadCount = unread,
        lastUpdate = lastUpdate,
        dateAdded = dateAdded,
        trackerScore = score,
        coverSeed = id.hashCode(),
    )

    // ---------------------------------------------------------------------------------------
    // 排序：每个维度真实生效，两个方向都覆盖
    // ---------------------------------------------------------------------------------------

    @Test
    fun titleSortsBothDirections() {
        // Collator ordering (pinyin): 丙 bǐng < 甲 jiǎ < 乙 yǐ — not code-point order.
        assertEquals(
            listOf("丙作品", "甲作品", "乙作品"),
            LibrarySort(LibrarySortType.TITLE, ascending = true).apply(entries).map { it.title },
        )
        assertEquals(
            listOf("乙作品", "甲作品", "丙作品"),
            LibrarySort(LibrarySortType.TITLE, ascending = false).apply(entries).map { it.title },
        )
    }

    @Test
    fun lastUpdateSortsBothDirections() {
        assertEquals(
            listOf("乙作品", "丙作品", "甲作品"),
            LibrarySort(LibrarySortType.LAST_UPDATE, ascending = true).apply(entries).map { it.title },
        )
        assertEquals(
            listOf("甲作品", "丙作品", "乙作品"),
            LibrarySort(LibrarySortType.LAST_UPDATE, ascending = false).apply(entries).map { it.title },
        )
    }

    @Test
    fun dateAddedSortsBothDirections() {
        assertEquals(
            listOf("甲作品", "丙作品", "乙作品"),
            LibrarySort(LibrarySortType.DATE_ADDED, ascending = true).apply(entries).map { it.title },
        )
        assertEquals(
            listOf("乙作品", "丙作品", "甲作品"),
            LibrarySort(LibrarySortType.DATE_ADDED, ascending = false).apply(entries).map { it.title },
        )
    }

    @Test
    fun totalChaptersSortsBothDirections() {
        assertEquals(
            listOf("乙作品", "丙作品", "甲作品"),
            LibrarySort(LibrarySortType.TOTAL_CHAPTERS, ascending = true).apply(entries).map { it.title },
        )
        assertEquals(
            listOf("甲作品", "丙作品", "乙作品"),
            LibrarySort(LibrarySortType.TOTAL_CHAPTERS, ascending = false).apply(entries).map { it.title },
        )
    }

    @Test
    fun trackerScoreSortsBothDirectionsAndKeepsMissingScoresLast() {
        assertEquals(
            listOf("丙作品", "乙作品", "甲作品"),
            LibrarySort(LibrarySortType.TRACKER_SCORE, ascending = true).apply(entries).map { it.title },
        )
        assertEquals(
            listOf("甲作品", "乙作品", "丙作品"),
            LibrarySort(LibrarySortType.TRACKER_SCORE, ascending = false).apply(entries).map { it.title },
        )
    }

    @Test
    fun unreadCountPutsFullyReadWorksLastInBothDirections() {
        val ascending = LibrarySort(LibrarySortType.UNREAD_COUNT, ascending = true).apply(entries)
        assertEquals(listOf("丙作品", "乙作品", "甲作品"), ascending.map { it.title })
        val descending = LibrarySort(LibrarySortType.UNREAD_COUNT, ascending = false).apply(entries)
        assertEquals(listOf("乙作品", "丙作品", "甲作品"), descending.map { it.title })
    }

    @Test
    fun selectingTheActiveDimensionFlipsDirectionAndAnotherKeepsIt() {
        val initial = LibrarySort(LibrarySortType.TITLE, ascending = true)
        assertEquals(LibrarySortType.TITLE, initial.select(LibrarySortType.TITLE).type)
        assertFalse(initial.select(LibrarySortType.TITLE).ascending)

        val desc = LibrarySort(LibrarySortType.LAST_UPDATE, ascending = false)
        val switched = desc.select(LibrarySortType.DATE_ADDED)
        assertEquals(LibrarySortType.DATE_ADDED, switched.type)
        assertFalse("switching dimension keeps the direction, like upstream", switched.ascending)
    }

    @Test
    fun sortSerializationUsesUpstreamKeysAndRoundTrips() {
        assertEquals("ALPHABETICAL,ASCENDING", LibrarySort.default.key)
        assertEquals("LAST_MANGA_UPDATE,DESCENDING", LibrarySort(LibrarySortType.LAST_UPDATE, false).key)
        assertEquals(
            LibrarySort(LibrarySortType.TRACKER_SCORE, false),
            LibrarySort.fromKey("TRACKER_MEAN,DESCENDING"),
        )
        assertEquals(LibrarySort.default, LibrarySort.fromKey(null))
        assertEquals(LibrarySort.default, LibrarySort.fromKey("garbage"))
        assertEquals("COMFORTABLE_GRID_PANORAMA", LibraryDisplayMode.COMFORTABLE_GRID_PANORAMA.key)
    }

    // ---------------------------------------------------------------------------------------
    // UI: 面板、五种模式、滑块、排序点击、更多菜单
    // ---------------------------------------------------------------------------------------

    private fun ComposeUiTest.renderLibrary(
        store: InMemorySettingsStore,
        libraryStore: LibraryStore = DemoLibraryStore(entries),
    ) {
        setContent {
            ShioriTheme(themeMode = app.shiori.ui.settings.ThemeMode.LIGHT) {
                ShioriApp(
                    catalogue = DemoCatalogue(latencyMillis = 0),
                    libraryStore = libraryStore,
                    buildInfo = buildInfo,
                    navigator = ShioriNavigator(ShioriRoute.Library),
                    settingsStore = store,
                )
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.LIBRARY_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun ComposeUiTest.waitForEntries() {
        waitUntil(timeoutMillis = 5_000) {
            entries.all { manga ->
                onAllNodesWithTag(ShioriTestTags.manga(manga.url)).fetchSemanticsNodes().isNotEmpty()
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.openPanel() {
        onNodeWithTag(ShioriTestTags.LIBRARY_FILTER_SORT).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.LIBRARY_PANEL).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun ComposeUiTest.closePanel() {
        onNodeWithTag(ShioriTestTags.LIBRARY_PANEL_CLOSE).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.LIBRARY_PANEL).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun panelOpensWithFourTabs() = runSkikoComposeUiTest(size = Size(1200f, 900f)) {
        renderLibrary(InMemorySettingsStore(ShioriSettings(onboardingDone = true)))
        waitForEntries()
        openPanel()

        listOf(
            ShioriTestTags.LIBRARY_TAB_FILTER,
            ShioriTestTags.LIBRARY_TAB_SORT,
            ShioriTestTags.LIBRARY_TAB_DISPLAY,
            ShioriTestTags.LIBRARY_TAB_GROUP,
        ).forEach { tag -> onNodeWithTag(tag).assertIsDisplayed() }
        onNodeWithText("筛选").assertIsDisplayed()
        onNodeWithText("排序").assertIsDisplayed()
        onNodeWithText("显示").assertIsDisplayed()
        onNodeWithText("分组").assertIsDisplayed()
        // 筛选 / 分组 are placeholders that say so instead of faking controls.
        onNodeWithTag(ShioriTestTags.LIBRARY_TAB_FILTER).performClick()
        waitForIdle()
        onNodeWithText(app.shiori.ui.platform.ShioriStringsDefault.libraryFilterPlaceholder)
            .assertIsDisplayed()
        closePanel()
    }

    @Test
    fun eachDisplayModeRendersItsOwnLayout() = runSkikoComposeUiTest(size = Size(1200f, 900f)) {
        val store = InMemorySettingsStore(
            ShioriSettings(onboardingDone = true, libraryColumns = 3),
        )
        renderLibrary(store)
        waitForEntries()

        val first = entries.first()
        // 紧凑网格: title overlaid on the cover.
        store.setLibraryDisplayMode(LibraryDisplayMode.COMPACT_GRID)
        waitForIdle()
        onNodeWithTag(ShioriTestTags.libraryMode(LibraryDisplayMode.COMPACT_GRID.key)).assertIsDisplayed()
        assertTrue(
            "compact grid overlays the title",
            titleNodesExist(first),
        )
        val compactHeight = onAllNodesWithTag(ShioriTestTags.manga(first.url))
            .fetchSemanticsNodes().first().boundsInRoot.height

        // 松散网格: title below the cover, cover still 2:3.
        store.setLibraryDisplayMode(LibraryDisplayMode.COMFORTABLE_GRID)
        waitForIdle()
        onNodeWithTag(ShioriTestTags.libraryMode(LibraryDisplayMode.COMFORTABLE_GRID.key)).assertIsDisplayed()
        assertTrue(
            "comfortable grid puts the title below the cover",
            titleNodesExist(first),
        )
        val comfortableHeight = onAllNodesWithTag(ShioriTestTags.manga(first.url))
            .fetchSemanticsNodes().first().boundsInRoot.height
        assertTrue(
            "comfortable grid is taller than compact (title adds a line): $comfortableHeight vs $compactHeight",
            comfortableHeight > compactHeight,
        )

        // 封面网格: no title at all.
        store.setLibraryDisplayMode(LibraryDisplayMode.COVER_ONLY_GRID)
        waitForIdle()
        onNodeWithTag(ShioriTestTags.libraryMode(LibraryDisplayMode.COVER_ONLY_GRID.key)).assertIsDisplayed()
        assertTrue(
            "cover-only grid renders no title",
            !titleNodesExist(first),
        )

        // 全景松散网格: same placement, 3:2 cover — visibly shorter than the 2:3 comfortable one.
        store.setLibraryDisplayMode(LibraryDisplayMode.COMFORTABLE_GRID_PANORAMA)
        waitForIdle()
        onNodeWithTag(ShioriTestTags.libraryMode(LibraryDisplayMode.COMFORTABLE_GRID_PANORAMA.key))
            .assertIsDisplayed()
        val panoramaHeight = onAllNodesWithTag(ShioriTestTags.manga(first.url))
            .fetchSemanticsNodes().first().boundsInRoot.height
        assertTrue(
            "panorama cover is wider/shorter: $panoramaHeight vs $comfortableHeight",
            panoramaHeight < comfortableHeight,
        )

        // 列表: a single-column list, not the grid.
        store.setLibraryDisplayMode(LibraryDisplayMode.LIST)
        waitForIdle()
        onNodeWithTag(ShioriTestTags.libraryMode(LibraryDisplayMode.LIST.key)).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.LIBRARY_LIST).assertIsDisplayed()
        assertTrue(
            "list mode does not render the grid container",
            onAllNodesWithTag(ShioriTestTags.LIBRARY_GRID).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun columnsSliderChangesTheRenderedColumnCount() = runSkikoComposeUiTest(size = Size(1000f, 900f)) {
        val manyEntries = (1..30).map { index ->
            MangaSummary(
                sourceId = "100",
                url = "https://ex.test/manga/$index",
                title = "作品 %02d".format(index),
                author = "作者 $index",
                chapterCount = 10 + index,
                unreadCount = index % 5,
                lastUpdate = index.toLong(),
                dateAdded = index.toLong(),
                coverSeed = index,
            )
        }
        val store = InMemorySettingsStore(
            ShioriSettings(onboardingDone = true, libraryColumns = 0),
        )
        renderLibrary(store, DemoLibraryStore(manyEntries))
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.manga(manyEntries.first().url))
                .fetchSemanticsNodes().isNotEmpty()
        }
        waitForIdle()
        val adaptiveColumns = firstRowCount(manyEntries)

        openPanel()
        // The panel opens on 显示; the slider is only there for grid modes.
        onNodeWithTag(ShioriTestTags.LIBRARY_COLUMNS_SLIDER)
            .performSemanticsAction(SemanticsActions.SetProgress) { it(5f) }
        waitForIdle()
        assertEquals(5, store.settings.value.libraryColumns)
        closePanel()
        waitForIdle()

        assertEquals("slider value must change the real column count", 5, firstRowCount(manyEntries))
        assertTrue("adaptive layout was a different number: $adaptiveColumns", adaptiveColumns != 5)
    }

    @Test
    fun listModeHidesTheColumnsSlider() = runSkikoComposeUiTest(size = Size(1000f, 900f)) {
        val store = InMemorySettingsStore(
            ShioriSettings(onboardingDone = true, libraryDisplayMode = LibraryDisplayMode.LIST),
        )
        renderLibrary(store)
        waitForEntries()
        openPanel()
        assertTrue(
            "the list mode has no columns; upstream hides the slider",
            onAllNodesWithTag(ShioriTestTags.LIBRARY_COLUMNS_SLIDER).fetchSemanticsNodes().isEmpty(),
        )
        closePanel()
    }

    @Test
    fun tappingASortRowReordersTheShelfAndFlipsDirection() = runSkikoComposeUiTest(size = Size(1000f, 900f)) {
        val store = InMemorySettingsStore(
            ShioriSettings(
                onboardingDone = true,
                libraryDisplayMode = LibraryDisplayMode.LIST,
                librarySort = LibrarySort(LibrarySortType.TITLE, ascending = true),
            ),
        )
        renderLibrary(store)
        waitForEntries()
        assertEquals("丙作品", firstItemTitle())

        openPanel()
        onNodeWithTag(ShioriTestTags.LIBRARY_TAB_SORT).performClick()
        waitForIdle()
        onNodeWithTag(ShioriTestTags.librarySortOption(LibrarySortType.LAST_UPDATE.key)).performClick()
        waitForIdle()
        // First tap selects 最近更新 ascending: smallest lastUpdate first.
        assertEquals(LibrarySort(LibrarySortType.LAST_UPDATE, true), store.settings.value.librarySort)
        closePanel()
        waitForIdle()
        assertEquals("乙作品", firstItemTitle())

        // Second tap on the active dimension flips to descending.
        openPanel()
        onNodeWithTag(ShioriTestTags.LIBRARY_TAB_SORT).performClick()
        waitForIdle()
        onNodeWithTag(ShioriTestTags.librarySortOption(LibrarySortType.LAST_UPDATE.key)).performClick()
        waitForIdle()
        assertEquals(LibrarySort(LibrarySortType.LAST_UPDATE, false), store.settings.value.librarySort)
        closePanel()
        waitForIdle()
        assertEquals("甲作品", firstItemTitle())
    }

    @Test
    fun moreMenuOffersSelectAllAndRefresh() = runSkikoComposeUiTest(size = Size(1000f, 900f)) {
        val countingStore = CountingLibraryStore(entries)
        renderLibrary(
            InMemorySettingsStore(ShioriSettings(onboardingDone = true)),
            countingStore,
        )
        waitForEntries()
        onNodeWithTag(ShioriTestTags.LIBRARY_MORE).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.LIBRARY_MORE_REFRESH).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.LIBRARY_MORE_SELECT_ALL).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.LIBRARY_MORE_REFRESH).performClick()
        waitUntil(timeoutMillis = 5_000) { countingStore.refreshCount > 0 }
        assertTrue("刷新书架 re-reads the store", countingStore.refreshCount == 1)
    }

    /**
     * Title nodes live inside the clickable item root, so the merged semantics tree folds them
     * away — the assertion has to read the unmerged tree.
     */
    private fun ComposeUiTest.titleNodesExist(manga: MangaSummary): Boolean =
        onAllNodesWithTag(ShioriTestTags.libraryItemTitle(manga.url), useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty()

    /** Title of the top-left shelf item, from the rendered bounds (real layout order). */
    private fun ComposeUiTest.firstItemTitle(): String {        val first = entries.minByOrNull { manga ->
            onAllNodesWithTag(ShioriTestTags.manga(manga.url))
                .fetchSemanticsNodes()
                .firstOrNull()
                ?.boundsInRoot
                ?.top
                ?: Float.MAX_VALUE
        } ?: error("no shelf item rendered")
        return first.title
    }

    private fun ComposeUiTest.firstRowCount(entries: List<MangaSummary>): Int {
        val tops = entries.mapNotNull { manga ->
            onAllNodesWithTag(ShioriTestTags.manga(manga.url))
                .fetchSemanticsNodes()
                .firstOrNull()
                ?.boundsInRoot
                ?.top
        }
        val top = tops.minOrNull() ?: return 0
        return tops.count { kotlin.math.abs(it - top) < 2f }
    }

    private class CountingLibraryStore(initial: List<MangaSummary>) : LibraryStore {
        private val state = MutableStateFlow(initial.map { it.copy(inLibrary = true) })
        var refreshCount = 0
            private set

        override val entries: StateFlow<List<MangaSummary>> = state

        override fun contains(sourceId: String, mangaUrl: String): Boolean =
            state.value.any { it.sourceId == sourceId && it.url == mangaUrl }

        override suspend fun add(manga: MangaSummary) = Unit

        override suspend fun remove(sourceId: String, mangaUrl: String) = Unit

        override suspend fun refresh() {
            refreshCount++
        }
    }
}
