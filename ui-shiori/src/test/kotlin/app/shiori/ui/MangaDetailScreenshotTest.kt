package app.shiori.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.Catalogue
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.data.InMemoryMangaDetailStore
import app.shiori.ui.model.MangaDetails
import app.shiori.ui.model.MangaEdit
import app.shiori.ui.model.withEdit
import app.shiori.ui.platform.HostCapabilities
import app.shiori.ui.platform.LocalShioriHost
import app.shiori.ui.screens.MangaScreen
import app.shiori.ui.theme.ShioriTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * T24 screenshot evidence: the manga detail page's new action surface, rendered through the real
 * Compose tree (same approach as [ShioriScreenshotTest], no display needed).
 */
@OptIn(ExperimentalTestApi::class)
class MangaDetailScreenshotTest {

    private val evidenceDir: File
        get() = File(System.getProperty("shiori.evidenceDir") ?: "build/evidence").apply { mkdirs() }

    /** Applies the persisted override, like the desktop `ProgressAwareCatalogue` decorator. */
    private class OverlayCatalogue(
        private val delegate: Catalogue,
        private val store: InMemoryMangaDetailStore,
    ) : Catalogue by delegate {
        override suspend fun details(sourceId: String, mangaUrl: String): MangaDetails {
            val loaded = delegate.details(sourceId, mangaUrl)
            val edit = store.edit(sourceId, mangaUrl)
            return loaded.copy(manga = loaded.manga.withEdit(edit), edit = edit, sourceManga = loaded.manga)
        }
    }

    private class DetailFixture {
        val catalogue = DemoCatalogue(latencyMillis = 0)
        val store = InMemoryMangaDetailStore()
        lateinit var details: MangaDetails
        lateinit var library: DemoLibraryStore

        fun prepare() {
            val url = runBlocking {
                catalogue.popular("demo.mangadex", 1).items.first { it.title == "深海图书馆" }.url
            }
            details = runBlocking { catalogue.details("demo.mangadex", url) }
            library = DemoLibraryStore(listOf(details.manga))
            runBlocking {
                store.saveEdit("demo.mangadex", url, MangaEdit(author = "绫濑川 · 编订"))
            }
        }
    }

    private fun ComposeUiTest.render(fixture: DetailFixture) {
        val catalogue = OverlayCatalogue(fixture.catalogue, fixture.store)
        setContent {
            CompositionLocalProvider(LocalShioriHost provides HostCapabilities.NoOp) {
                ShioriTheme {
                    // Production renders screens inside `ShioriApp`'s Scaffold; the Surface is what
                    // supplies LocalContentColor (M3's default is black, which is invisible on the
                    // dark background). Without it the evidence would show unstyled text.
                    Surface(color = MaterialTheme.colorScheme.background) {
                        MangaScreen(
                            catalogue = catalogue,
                            libraryStore = fixture.library,
                            sourceId = "demo.mangadex",
                            mangaUrl = fixture.details.manga.url,
                            onBack = {},
                            onOpenChapter = { _, _ -> },
                            detailStore = fixture.store,
                        )
                    }
                }
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.MANGA_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.MANGA_MENU).fetchSemanticsNodes().isNotEmpty()
        }
        waitForIdle()
    }

    private fun ComposeUiTest.capture(name: String) {
        presentFrames()
        val image = onRoot().captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(evidenceDir, "$name.png"))
    }

    /**
     * Dialogs live in their own popup root, so capturing `onRoot()` would be ambiguous. The dialog
     * node itself is the evidence that matters here (its text and controls).
     */
    private fun ComposeUiTest.captureNode(tag: String, name: String) {
        presentFrames()
        val image = onNodeWithTag(tag).captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(evidenceDir, "$name.png"))
    }

    /**
     * `captureToImage` reads the last *presented* frame; a screen that was just composed can be
     * complete in the semantics tree while its text has not been painted yet (the chapter row's
     * title was missing from the first T24 capture for exactly this reason).
     */
    private fun ComposeUiTest.presentFrames() {
        waitForIdle()
        repeat(3) {
            mainClock.advanceTimeByFrame()
            waitForIdle()
        }
    }

    @Test
    fun captureDetailActionSurface() = runComposeUiTest {
        val fixture = DetailFixture().apply { prepare() }
        render(fixture)

        // Header (override pill) + actions + tracking row + chapter controls, all above the fold.
        waitForIdle()
        capture("t24-01-manga-actions")

        onNodeWithTag(ShioriTestTags.MANGA_TRACKING_SETTINGS).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.MANGA_TRACKING_DIALOG).fetchSemanticsNodes().isNotEmpty()
        }
        captureNode(ShioriTestTags.MANGA_TRACKING_DIALOG, "t24-02-tracking-not-connected")
        onNodeWithTag(ShioriTestTags.MANGA_TRACKING_DIALOG_OK).performClick()

        // Edit dialog (source hints are visible in the fields' supporting text).
        onNodeWithTag(ShioriTestTags.MANGA_MENU).performClick()
        waitUntil { onAllNodesWithTag(ShioriTestTags.MANGA_MENU_EDIT).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(ShioriTestTags.MANGA_MENU_EDIT).performClick()
        waitUntil { onAllNodesWithTag(ShioriTestTags.MANGA_EDIT_DIALOG).fetchSemanticsNodes().isNotEmpty() }
        captureNode(ShioriTestTags.MANGA_EDIT_DIALOG, "t24-03-edit-dialog")

        val written = evidenceDir.listFiles { file -> file.name.startsWith("t24-") }.orEmpty()
        assertTrue("expected the T24 screenshots in ${evidenceDir.path}", written.size >= 3)
    }

    @Test
    fun captureChapterSortFilterAndMultipleSelection() = runComposeUiTest {
        val fixture = DetailFixture().apply { prepare() }
        render(fixture)

        onNodeWithTag(ShioriTestTags.MANGA_CONTENT).performScrollToNode(
            hasTestTag(ShioriTestTags.CHAPTER_SORT_BUTTON),
        )
        onNodeWithTag(ShioriTestTags.CHAPTER_FILTER_UNREAD).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.CHAPTER_SORT_BUTTON).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t24-04-chapter-sort-filter")

        // Long press a chapter row -> multi-select action bar.
        val chapterTag = ShioriTestTags.chapter(fixture.details.chapters[2].url)
        onNodeWithTag(ShioriTestTags.MANGA_CONTENT).performScrollToNode(hasTestTag(chapterTag))
        onNodeWithTag(chapterTag).performTouchInput { longClick() }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.CHAPTER_SELECTION_TOOLBAR).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.CHAPTER_SELECT_ALL).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.CHAPTER_SELECTION_COUNT).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t24-05-chapter-multi-select")
    }

    @Test
    fun captureRemoveFromLibraryDialog() = runComposeUiTest {
        val fixture = DetailFixture().apply { prepare() }
        render(fixture)

        onNodeWithTag(ShioriTestTags.MANGA_MENU).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.MANGA_MENU_REMOVE).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.MANGA_MENU_REMOVE).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.MANGA_DELETE_DIALOG).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.MANGA_DELETE_CHAPTERS).performClick()
        captureNode(ShioriTestTags.MANGA_DELETE_DIALOG, "t24-06-remove-from-library")

        assertTrue(
            onAllNodesWithTag(ShioriTestTags.MANGA_DELETE_DIALOG).fetchSemanticsNodes().isNotEmpty(),
        )
    }
}



