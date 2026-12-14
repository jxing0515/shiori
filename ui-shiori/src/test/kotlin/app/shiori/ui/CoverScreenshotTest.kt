package app.shiori.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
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
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.Catalogue
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.data.HistoryStore
import app.shiori.ui.data.UpdatesStore
import app.shiori.ui.model.BrowseOrder
import app.shiori.ui.model.CataloguePage
import app.shiori.ui.model.HistoryEntry
import app.shiori.ui.model.MangaDetails
import app.shiori.ui.model.MangaStatus
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.model.UpdateEntry
import app.shiori.ui.reader.LocalFileUriFetcher
import app.shiori.ui.reader.LocalShioriImageLoader
import app.shiori.ui.theme.ShioriTheme
import coil3.ImageLoader
import coil3.PlatformContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * T19 screenshot evidence.
 *
 * - `t19-00-before-*`: the same screens with no cover loader (the pre-T19 placeholder look);
 * - `t19-01..06`: library / source catalogue / search / history / updates / detail rendered with
 *   real raster covers (each title gets a distinct PNG) through the app's Coil pipeline.
 */
@OptIn(ExperimentalTestApi::class)
class CoverScreenshotTest {

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private val workDir: File by lazy {
        File(System.getProperty("java.io.tmpdir"), "shiori-t19-covers").apply { mkdirs() }
    }

    private val covers: MutableMap<String, String> = mutableMapOf()

    private fun coverFor(title: String): String = covers.getOrPut(title) {
        val file = File(workDir, "cover-${title.hashCode().toUInt().toString(16)}.png")
        if (!file.isFile) writeCover(file, title)
        file.toURI().toString()
    }

    private fun writeCover(file: File, title: String) {
        val hue = ((title.hashCode() ushr 8) % 360).let { if (it < 0) -it else it } / 360f
        val image = BufferedImage(300, 450, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        try {
            g.paint = GradientPaint(
                0f, 0f, Color.getHSBColor(hue, 0.55f, 0.75f),
                0f, 450f, Color.getHSBColor((hue + 0.12f) % 1f, 0.65f, 0.3f),
            )
            g.fillRect(0, 0, 300, 450)
            g.color = Color.WHITE
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 64)
            g.drawString(title.take(3), 24, 240)
            g.font = Font(Font.SANS_SERIF, Font.PLAIN, 22)
            g.drawString("T19 cover", 24, 410)
        } finally {
            g.dispose()
        }
        ImageIO.write(image, "png", file)
    }

    private fun loader(): ImageLoader = ImageLoader.Builder(PlatformContext.INSTANCE)
        .components { add(LocalFileUriFetcher.Factory(), coil3.Uri::class) }
        .build()

    /** Adds file-based covers to whatever the demo catalogue returns. */
    private inner class CoveredCatalogue(
        private val delegate: Catalogue,
    ) : Catalogue by delegate {
        private fun MangaSummary.withCover(): MangaSummary =
            copy(thumbnailUrl = coverFor(title))

        private fun CataloguePage.withCovers(): CataloguePage =
            CataloguePage(items = items.map { it.withCover() }, hasNextPage = hasNextPage)

        override suspend fun popular(sourceId: String, page: Int): CataloguePage =
            delegate.popular(sourceId, page).withCovers()

        override suspend fun latest(sourceId: String, page: Int): CataloguePage =
            delegate.latest(sourceId, page).withCovers()

        override suspend fun search(sourceId: String, query: String, page: Int): CataloguePage =
            delegate.search(sourceId, query, page).withCovers()

        override suspend fun page(sourceId: String, order: BrowseOrder, page: Int): CataloguePage =
            delegate.page(sourceId, order, page).withCovers()

        override suspend fun details(sourceId: String, mangaUrl: String): MangaDetails =
            delegate.details(sourceId, mangaUrl).let { details ->
                details.copy(manga = details.manga.withCover())
            }
    }

    private fun libraryEntries(): List<MangaSummary> = listOf(
        MangaSummary(
            sourceId = "demo.mangadex",
            url = "demo://mangadex/0/1",
            title = "深海图书馆",
            author = "绫濑川",
            status = MangaStatus.ONGOING,
            thumbnailUrl = coverFor("深海图书馆"),
            coverSeed = 1,
            inLibrary = true,
            unreadCount = 3,
        ),
        MangaSummary(
            sourceId = "demo.mangadex",
            url = "demo://mangadex/1/2",
            title = "The Lantern Keeper",
            author = "Iris Vale",
            status = MangaStatus.ONGOING,
            thumbnailUrl = coverFor("The Lantern Keeper"),
            coverSeed = 2,
            inLibrary = true,
            unreadCount = 0,
        ),
        MangaSummary(
            sourceId = "demo.mangadex",
            url = "demo://mangadex/2/3",
            title = "机械花园的午后",
            author = "白井 澪",
            status = MangaStatus.COMPLETED,
            thumbnailUrl = coverFor("机械花园的午后"),
            coverSeed = 3,
            inLibrary = true,
            unreadCount = 1,
        ),
    )

    private val historyEntries = listOf(
        HistoryEntry(
            id = 1,
            mangaId = 11,
            sourceId = "demo.mangadex",
            mangaUrl = "demo://mangadex/0/1",
            title = "深海图书馆",
            chapterName = "第 42 话",
            readAt = 1_795_400_000_000L,
            thumbnailUrl = null,
            coverSeed = 1,
            read = true,
            lastPageRead = 18,
        ),
        HistoryEntry(
            id = 2,
            mangaId = 12,
            sourceId = "demo.mangadex",
            mangaUrl = "demo://mangadex/1/2",
            title = "The Lantern Keeper",
            chapterName = "Chapter 13",
            readAt = 1_795_300_000_000L,
            thumbnailUrl = null,
            coverSeed = 2,
            read = true,
            lastPageRead = 7,
        ),
    ).map { it.copy(thumbnailUrl = coverFor(it.title)) }

    private val updateEntries = listOf(
        UpdateEntry(
            mangaId = 11,
            sourceId = "demo.mangadex",
            mangaUrl = "demo://mangadex/0/1",
            title = "深海图书馆",
            latestUpload = 1_795_400_000_000L,
            unreadCount = 3,
            chapterCount = 80,
            thumbnailUrl = coverFor("深海图书馆"),
            coverSeed = 1,
        ),
        UpdateEntry(
            mangaId = 12,
            sourceId = "demo.mangadex",
            mangaUrl = "demo://mangadex/1/2",
            title = "The Lantern Keeper",
            latestUpload = 1_795_300_000_000L,
            unreadCount = 0,
            chapterCount = 61,
            thumbnailUrl = coverFor("The Lantern Keeper"),
            coverSeed = 2,
        ),
    )

    private class FakeHistoryStore(initial: List<HistoryEntry>) : HistoryStore {
        private val state = MutableStateFlow(initial.sortedByDescending { it.readAt })
        override val entries: StateFlow<List<HistoryEntry>> = state.asStateFlow()

        override suspend fun refresh() = Unit

        override suspend fun delete(historyIds: List<Long>) = Unit

        override suspend fun clearAll() {
            state.value = emptyList()
        }
    }

    private class FakeUpdatesStore(initial: List<UpdateEntry>) : UpdatesStore {
        private val state = MutableStateFlow(initial.sortedByDescending { it.latestUpload })
        override val entries: StateFlow<List<UpdateEntry>> = state.asStateFlow()

        override suspend fun refresh() = Unit
    }

    private val evidenceDir: File
        get() = File(System.getProperty("shiori.evidenceDir") ?: "build/evidence").apply { mkdirs() }

    private fun ComposeUiTest.capture(name: String) {
        val image = onRoot().captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(evidenceDir, "$name.png"))
    }

    private fun ComposeUiTest.waitFor(tag: String) = waitUntil(timeoutMillis = 5_000) {
        onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun captureCoveredScreens() = runComposeUiTest {
        val catalogue = CoveredCatalogue(DemoCatalogue(latencyMillis = 0))
        val imageLoader = loader()
        val library = DemoLibraryStore(libraryEntries())
        try {
            setContent {
                CompositionLocalProvider(LocalShioriImageLoader provides imageLoader) {
                    ShioriTheme {
                        ShioriApp(
                            catalogue = catalogue,
                            libraryStore = library,
                            buildInfo = buildInfo,
                            historyStore = FakeHistoryStore(historyEntries),
                            updatesStore = FakeUpdatesStore(updateEntries),
                        )
                    }
                }
            }

            // 1. library with real covers
            waitFor(ShioriTestTags.LIBRARY_SCREEN)
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(
                    ShioriTestTags.coverPlaceholder("深海图书馆"),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes().isEmpty()
            }
            capture("t19-01-library-covers")

            // 2. source catalogue
            onNodeWithTag(ShioriTestTags.railItem("browse")).performClick()
            waitFor(ShioriTestTags.source("demo.mangadex"))
            onNodeWithTag(ShioriTestTags.source("demo.mangadex")).performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("深海图书馆").fetchSemanticsNodes().isNotEmpty()
            }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(
                    ShioriTestTags.coverPlaceholder("深海图书馆"),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes().isEmpty()
            }
            capture("t19-02-source-covers")

            // 3. search results
            onNodeWithContentDescription("搜索").performClick()
            waitFor(ShioriTestTags.SEARCH_FIELD)
            onNodeWithTag(ShioriTestTags.SEARCH_FIELD).performTextInput("深海")
            onNodeWithTag(ShioriTestTags.SEARCH_FIELD).performKeyInput { pressKey(Key.Enter) }
            waitFor(ShioriTestTags.SEARCH_RESULTS)
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(
                    ShioriTestTags.coverPlaceholder("深海图书馆"),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes().isEmpty()
            }
            capture("t19-03-search-covers")

            // 4. detail header
            onNodeWithText("深海图书馆").performClick()
            waitFor(ShioriTestTags.MANGA_SCREEN)
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(
                    ShioriTestTags.coverPlaceholder("深海图书馆"),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes().isEmpty()
            }
            capture("t19-04-detail-cover")

            // 5. history
            onNodeWithTag(ShioriTestTags.railItem("history")).performClick()
            waitFor(ShioriTestTags.historyRow(1))
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(
                    ShioriTestTags.coverPlaceholder("深海图书馆"),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes().isEmpty()
            }
            capture("t19-05-history-covers")

            // 6. updates
            onNodeWithTag(ShioriTestTags.railItem("updates")).performClick()
            waitFor(ShioriTestTags.updateRow(11))
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(
                    ShioriTestTags.coverPlaceholder("深海图书馆"),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes().isEmpty()
            }
            capture("t19-06-updates-covers")

            val written = evidenceDir.listFiles { file -> file.name.startsWith("t19-") }.orEmpty()
            assertTrue("expected at least 6 covered screenshots", written.size >= 6)
        } finally {
            imageLoader.shutdown()
        }
    }

    /** The same library page as T19-01, but without a cover loader (pre-T19 placeholder look). */
    @Test
    fun capturePlaceholderBaseline() = runComposeUiTest {
        val catalogue = DemoCatalogue(latencyMillis = 0)
        val library = DemoLibraryStore(libraryEntries())
        setContent {
            ShioriTheme {
                ShioriApp(
                    catalogue = catalogue,
                    libraryStore = library,
                    buildInfo = buildInfo,
                )
            }
        }
        waitFor(ShioriTestTags.LIBRARY_SCREEN)
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(
                ShioriTestTags.coverPlaceholder("深海图书馆"),
                useUnmergedTree = true,
            ).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t19-00-before-library-placeholder")
    }
}
