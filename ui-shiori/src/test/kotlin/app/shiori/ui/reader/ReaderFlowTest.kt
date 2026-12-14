package app.shiori.ui.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.MouseInjectionScope
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.ShioriApp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.reader.ReaderTestFixtures.LocalPageSource
import app.shiori.ui.reader.ReaderTestFixtures.TestCatalogue
import app.shiori.ui.reader.ReaderTestFixtures.chapters
import app.shiori.ui.theme.ShioriTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * T5 acceptance tests for the reader, driven through the real Compose tree.
 *
 * Covers the four behaviours the task (and the captain's follow-up) require to be automated:
 *  1. single-page <-> continuous rendering and mode switching,
 *  2. forward/back paging keeps the right position (keys, HUD buttons, tap regions, RTL),
 *  3. a saved position is restored when the chapter is reopened,
 *  4. chapter boundaries (first chapter backwards, last chapter forwards) do not crash.
 */
@OptIn(ExperimentalTestApi::class)
class ReaderFlowTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
        portedFiles = listOf("ActionButton"),
        adaptedFiles = listOf("util/Scrollbar"),
    )

    private fun chapterUrl(number: Int) = "test://manga/1/chapter/$number"

    private fun ComposeUiTest.textOf(tag: String): String? = onAllNodesWithTag(tag)
        .fetchSemanticsNodes()
        .firstOrNull()
        ?.config
        ?.getOrNull(SemanticsProperties.Text)
        ?.joinToString("") { it.text }

    private fun ComposeUiTest.indicatorIs(expected: String) = waitUntil(timeoutMillis = 5_000) {
        textOf(ShioriTestTags.READER_PAGE_INDICATOR) == expected
    }

    private fun ComposeUiTest.tapRegion(xFraction: Float) {
        onNodeWithTag(ShioriTestTags.READER_SURFACE).performMouseInput {
            click(Offset(width * xFraction, height / 2f))
        }
    }

    // ---------------------------------------------------------------------------------------
    // 1 + 2: single-page rendering, paging, mode switching
    // ---------------------------------------------------------------------------------------
    @Test
    fun singlePageModeRendersPagesAndPagesForwardAndBack() = runComposeUiTest {
        val catalogue = TestCatalogue(chapters(count = 3, pages = 6))
        val pageSource = LocalPageSource(temp.newFolder("pages"), count = 6)
        val navigator = ShioriNavigator(
            ShioriRoute.Reader("test.source", "test://manga/1", chapterUrl(1)),
        )

        setContent {
            ShioriTheme {
                ShioriApp(
                    catalogue = catalogue,
                    libraryStore = DemoLibraryStore(),
                    buildInfo = buildInfo,
                    navigator = navigator,
                    readerPages = pageSource,
                    readerProgress = InMemoryReaderProgressStore(),
                )
            }
        }

        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.READER_SURFACE).fetchSemanticsNodes().isNotEmpty()
        }
        // single page is the default mode: the pager surface exists, the strip does not
        onNodeWithTag(ShioriTestTags.READER_SURFACE).assertIsDisplayed()
        assertTrue(
            "continuous viewer must not be composed in single-page mode",
            onAllNodesWithTag(ShioriTestTags.READER_CONTINUOUS).fetchSemanticsNodes().isEmpty(),
        )
        indicatorIs("1 / 6")

        // keyboard forward / back
        onNodeWithTag(ShioriTestTags.READER_SCREEN).requestFocus()
        onNodeWithTag(ShioriTestTags.READER_SCREEN).performKeyInput { pressKey(Key.DirectionRight) }
        indicatorIs("2 / 6")
        onNodeWithTag(ShioriTestTags.READER_SCREEN).performKeyInput { pressKey(Key.DirectionRight) }
        indicatorIs("3 / 6")
        onNodeWithTag(ShioriTestTags.READER_SCREEN).performKeyInput { pressKey(Key.DirectionLeft) }
        indicatorIs("2 / 6")

        // HUD buttons
        onNodeWithTag(ShioriTestTags.READER_NEXT_PAGE).performClick()
        indicatorIs("3 / 6")
        onNodeWithTag(ShioriTestTags.READER_PREV_PAGE).performClick()
        indicatorIs("2 / 6")

        // tap regions: right third = next (LTR), left third = previous
        tapRegion(0.9f)
        indicatorIs("3 / 6")
        tapRegion(0.1f)
        indicatorIs("2 / 6")

        // RTL flips the regions: tapping the right third goes back
        onNodeWithTag(ShioriTestTags.READER_DIRECTION_TOGGLE).performClick()
        waitUntil(timeoutMillis = 5_000) {
            textOf(ShioriTestTags.READER_MODE_LABEL)?.contains("从右到左") == true
        }
        tapRegion(0.9f)
        indicatorIs("1 / 6")
        tapRegion(0.1f)
        indicatorIs("2 / 6")

        // back to LTR for the rest of the flow
        onNodeWithTag(ShioriTestTags.READER_DIRECTION_TOGGLE).performClick()
        waitUntil(timeoutMillis = 5_000) {
            textOf(ShioriTestTags.READER_MODE_LABEL)?.contains("从左到右") == true
        }
    }

    @Test
    fun switchingToContinuousRendersStripAndKeepsThePosition() = runComposeUiTest {
        val catalogue = TestCatalogue(chapters(count = 2, pages = 6))
        val pageSource = LocalPageSource(temp.newFolder("pages"), count = 6)
        val navigator = ShioriNavigator(
            ShioriRoute.Reader("test.source", "test://manga/1", chapterUrl(1)),
        )

        setContent {
            ShioriTheme {
                ShioriApp(
                    catalogue = catalogue,
                    libraryStore = DemoLibraryStore(),
                    buildInfo = buildInfo,
                    navigator = navigator,
                    readerPages = pageSource,
                    readerProgress = InMemoryReaderProgressStore(),
                )
            }
        }

        waitUntil(timeoutMillis = 5_000) { textOf(ShioriTestTags.READER_PAGE_INDICATOR) != null }
        indicatorIs("1 / 6")

        onNodeWithTag(ShioriTestTags.READER_MODE_TOGGLE).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.READER_CONTINUOUS).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "single-page surface must be gone in continuous mode",
            onAllNodesWithTag(ShioriTestTags.READER_SURFACE).fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            "mode label must say 长条, was: ${textOf(ShioriTestTags.READER_MODE_LABEL)}",
            textOf(ShioriTestTags.READER_MODE_LABEL)?.contains("长条") == true,
        )
        indicatorIs("1 / 6")

        // paging in the strip updates the shared position
        onNodeWithTag(ShioriTestTags.READER_NEXT_PAGE).performClick()
        indicatorIs("2 / 6")
        onNodeWithTag(ShioriTestTags.READER_NEXT_PAGE).performClick()
        indicatorIs("3 / 6")

        // switching back keeps the same page
        onNodeWithTag(ShioriTestTags.READER_MODE_TOGGLE).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.READER_SURFACE).fetchSemanticsNodes().isNotEmpty()
        }
        indicatorIs("3 / 6")
        assertTrue(
            "mode label must say 单页 again",
            textOf(ShioriTestTags.READER_MODE_LABEL)?.contains("单页") == true,
        )
    }

    // ---------------------------------------------------------------------------------------
    // 3: progress restore through the real screens (detail -> reader -> back -> reader)
    // ---------------------------------------------------------------------------------------
    @Test
    fun reopensChapterAtTheSavedPage() = runComposeUiTest {
        val catalogue = TestCatalogue(chapters(count = 3, pages = 6))
        val pageSource = LocalPageSource(temp.newFolder("pages"), count = 6)
        val store = InMemoryReaderProgressStore()
        val navigator = ShioriNavigator(
            ShioriRoute.Manga("test.source", "test://manga/1"),
        )

        setContent {
            ShioriTheme {
                ShioriApp(
                    catalogue = catalogue,
                    libraryStore = DemoLibraryStore(),
                    buildInfo = buildInfo,
                    navigator = navigator,
                    readerPages = pageSource,
                    readerProgress = store,
                )
            }
        }

        // detail screen -> open the first chapter from the chapter list
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.MANGA_CONTENT).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.MANGA_CONTENT).performScrollToNode(
            hasTestTag(ShioriTestTags.chapter(chapterUrl(1))),
        )
        onNodeWithTag(ShioriTestTags.chapter(chapterUrl(1))).performClick()
        waitUntil(timeoutMillis = 5_000) { textOf(ShioriTestTags.READER_PAGE_INDICATOR) != null }
        indicatorIs("1 / 6")

        // read up to page 3 and let the debounced save land
        onNodeWithTag(ShioriTestTags.READER_NEXT_PAGE).performClick()
        onNodeWithTag(ShioriTestTags.READER_NEXT_PAGE).performClick()
        indicatorIs("3 / 6")
        waitUntil(timeoutMillis = 5_000) {
            runBlocking {
                store.loadProgress("test.source", "test://manga/1", chapterUrl(1))?.pageIndex == 2
            }
        }

        // leave the reader (dispose also flushes the position) and come back through the detail
        onNodeWithTag(ShioriTestTags.READER_BACK).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.MANGA_CONTENT).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.MANGA_CONTENT).performScrollToNode(
            hasTestTag(ShioriTestTags.chapter(chapterUrl(1))),
        )
        onNodeWithTag(ShioriTestTags.chapter(chapterUrl(1))).performClick()

        // reopened at page 3, with the transient restore hint on screen
        indicatorIs("3 / 6")
        assertTrue(
            "reader must announce the restored position",
            onAllNodesWithTag(ShioriTestTags.READER_RESTORED).fetchSemanticsNodes().isNotEmpty(),
        )
        assertEquals(
            "stored page index must not drift",
            2,
            runBlocking { store.loadProgress("test.source", "test://manga/1", chapterUrl(1))?.pageIndex },
        )
    }

    // ---------------------------------------------------------------------------------------
    // 4: chapter boundaries
    // ---------------------------------------------------------------------------------------
    @Test
    fun firstChapterBackwardsAndLastChapterForwardsDoNotCrash() = runComposeUiTest {
        val catalogue = TestCatalogue(chapters(count = 3, pages = 3))
        val pageSource = LocalPageSource(temp.newFolder("pages"), count = 3)
        val navigator = ShioriNavigator(
            ShioriRoute.Reader("test.source", "test://manga/1", chapterUrl(1)),
        )

        setContent {
            ShioriTheme {
                ShioriApp(
                    catalogue = catalogue,
                    libraryStore = DemoLibraryStore(),
                    buildInfo = buildInfo,
                    navigator = navigator,
                    readerPages = pageSource,
                    readerProgress = InMemoryReaderProgressStore(),
                )
            }
        }

        waitUntil(timeoutMillis = 5_000) { textOf(ShioriTestTags.READER_PAGE_INDICATOR) != null }
        indicatorIs("1 / 3")

        // first chapter, first page: paging back has nowhere to go
        onNodeWithTag(ShioriTestTags.READER_SCREEN).requestFocus()
        onNodeWithTag(ShioriTestTags.READER_SCREEN).performKeyInput { pressKey(Key.DirectionLeft) }
        indicatorIs("1 / 3")
        onNodeWithTag(ShioriTestTags.READER_PREV_CHAPTER).performClick()
        indicatorIs("1 / 3")
        onNodeWithTag(ShioriTestTags.READER_SCREEN).assertIsDisplayed()

        // walk to the end of the last chapter
        onNodeWithTag(ShioriTestTags.READER_NEXT_CHAPTER).performClick()
        waitUntil(timeoutMillis = 5_000) {
            textOf(ShioriTestTags.READER_PAGE_INDICATOR) == "1 / 3" &&
                onAllNodesWithTag(ShioriTestTags.READER_RESTORED).fetchSemanticsNodes().isEmpty()
        }
        onNodeWithTag(ShioriTestTags.READER_NEXT_CHAPTER).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.READER_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        indicatorIs("1 / 3")

        onNodeWithTag(ShioriTestTags.READER_SCREEN).performKeyInput { pressKey(Key.DirectionRight) }
        indicatorIs("2 / 3")
        onNodeWithTag(ShioriTestTags.READER_SCREEN).performKeyInput { pressKey(Key.DirectionRight) }
        indicatorIs("3 / 3")

        // last chapter, last page: paging forward has nowhere to go, reader stays alive
        onNodeWithTag(ShioriTestTags.READER_SCREEN).performKeyInput { pressKey(Key.DirectionRight) }
        indicatorIs("3 / 3")
        onNodeWithTag(ShioriTestTags.READER_NEXT_CHAPTER).performClick()
        indicatorIs("3 / 3")
        onNodeWithTag(ShioriTestTags.READER_SCREEN).assertIsDisplayed()
    }

    // ---------------------------------------------------------------------------------------
    // no pages / page-list failures are rendered, not crashed on
    // ---------------------------------------------------------------------------------------
    @Test
    fun chapterWithoutPagesShowsEmptyStateInsteadOfCrashing() = runComposeUiTest {
        val catalogue = TestCatalogue(chapters(count = 1, pages = 0))
        val pageSource = LocalPageSource(temp.newFolder("pages"), count = 0)
        val navigator = ShioriNavigator(
            ShioriRoute.Reader("test.source", "test://manga/1", chapterUrl(1)),
        )

        setContent {
            ShioriTheme {
                ShioriApp(
                    catalogue = catalogue,
                    libraryStore = DemoLibraryStore(),
                    buildInfo = buildInfo,
                    navigator = navigator,
                    readerPages = pageSource,
                    readerProgress = InMemoryReaderProgressStore(),
                )
            }
        }

        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.READER_EMPTY).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.READER_EMPTY).assertIsDisplayed()
        assertNotNull(navigator.current)
    }

    // ---------------------------------------------------------------------------------------
    // T13: a page source that cannot produce pages (not downloaded + host offline) shows the
    // reader's error state immediately instead of spinning forever.
    // ---------------------------------------------------------------------------------------
    @Test
    fun pageSourceFailureShowsTheReaderErrorStateInsteadOfSpinning() = runComposeUiTest {
        val catalogue = TestCatalogue(chapters(count = 1, pages = 3))
        val pageSource = LocalPageSource(
            dir = temp.newFolder("pages"),
            count = 3,
            failingChapterUrl = chapterUrl(1),
        )
        val navigator = ShioriNavigator(
            ShioriRoute.Reader("test.source", "test://manga/1", chapterUrl(1)),
        )

        setContent {
            ShioriTheme {
                ShioriApp(
                    catalogue = catalogue,
                    libraryStore = DemoLibraryStore(),
                    buildInfo = buildInfo,
                    navigator = navigator,
                    readerPages = pageSource,
                    readerProgress = InMemoryReaderProgressStore(),
                )
            }
        }

        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.READER_ERROR).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.READER_ERROR).assertIsDisplayed()
        assertTrue(
            "the error must carry the source's reason",
            onAllNodesWithText("加载失败", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "the reader must not stay in the loading state",
            onAllNodesWithTag(ShioriTestTags.READER_PAGE_LOADING).fetchSemanticsNodes().isEmpty(),
        )
    }
}



