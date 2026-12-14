package app.shiori.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.Catalogue
import app.shiori.ui.data.CatalogueException
import app.shiori.ui.model.BrowseOrder
import app.shiori.ui.model.CataloguePage
import app.shiori.ui.model.MangaDetails
import app.shiori.ui.model.SourceRef
import app.shiori.ui.reader.LocalFileUriFetcher
import app.shiori.ui.reader.LocalShioriImageLoader
import app.shiori.ui.screens.BrowseScreen
import app.shiori.ui.theme.ShioriTheme
import coil3.ImageLoader
import coil3.PlatformContext
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * T29 UI acceptance: the source list shows the host-extracted icon and falls back to the text
 * tile when there is no icon / the file cannot be loaded.
 *
 * A real Coil JVM [ImageLoader] with the `file:` fetcher is injected through
 * [LocalShioriImageLoader] (the desktop runtime does the same), so the test exercises the same
 * decode path the app uses. Screenshots are written next to the other evidence:
 * `t29-browse-icons.png` (real icons) vs `t29-browse-icons-fallback.png` (text tiles).
 */
@OptIn(ExperimentalTestApi::class)
class SourceIconTest {

    private val evidenceDir: File
        get() = File(System.getProperty("shiori.evidenceDir") ?: "docs/evidence").apply { mkdirs() }

    private fun loader(): ImageLoader = ImageLoader.Builder(PlatformContext.INSTANCE)
        .components { add(LocalFileUriFetcher.Factory(), coil3.Uri::class) }
        .build()

    /** The icon extracted from a real extension APK by the T29 acceptance, or a generated one. */
    private fun realOrGeneratedIcon(dir: File): File {
        val extracted = File(evidenceDir, "t29/t29-installed-icon.png")
        if (extracted.isFile) return extracted
        val generated = File(dir, "icon.png").apply { parentFile.mkdirs() }
        val image = BufferedImage(96, 96, BufferedImage.TYPE_INT_ARGB)
        val graphics = image.createGraphics()
        graphics.color = Color(0x33, 0x99, 0xFF)
        graphics.fillRect(0, 0, 96, 96)
        graphics.color = Color.WHITE
        graphics.fillOval(24, 24, 48, 48)
        graphics.dispose()
        ImageIO.write(image, "png", generated)
        return generated
    }

    private class IconCatalogue(private val list: List<SourceRef>) : Catalogue {
        override val description: String = "test"
        override val isDemo: Boolean = true
        override val notices: List<String> get() = emptyList()

        override suspend fun sources(): List<SourceRef> = list

        override suspend fun popular(sourceId: String, page: Int): CataloguePage =
            throw CatalogueException("unused")

        override suspend fun latest(sourceId: String, page: Int): CataloguePage =
            throw CatalogueException("unused")

        override suspend fun search(sourceId: String, query: String, page: Int): CataloguePage =
            throw CatalogueException("unused")

        override suspend fun details(sourceId: String, mangaUrl: String): MangaDetails =
            throw CatalogueException("unused")

        override suspend fun page(sourceId: String, order: BrowseOrder, page: Int): CataloguePage =
            throw CatalogueException("unused")
    }

    @Composable
    private fun Browse(imageLoader: ImageLoader, sources: List<SourceRef>) {
        CompositionLocalProvider(LocalShioriImageLoader provides imageLoader) {
            ShioriTheme {
                BrowseScreen(
                    catalogue = IconCatalogue(sources),
                    onOpenSource = {},
                    onGlobalSearch = {},
                )
            }
        }
    }

    private fun ComposeUiTest.waitForList(id: String) {
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.sourceIconFallback(id), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() ||
                onAllNodesWithTag(ShioriTestTags.sourceIconImage(id), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun ComposeUiTest.capture(name: String) {
        val image = onRoot().captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(evidenceDir, "$name.png"))
    }

    @Test
    fun realIconIsRenderedInsteadOfTheTextTile() = runComposeUiTest {
        val dir = createTempDir("t29-sources").apply { deleteOnExit() }
        val icon = realOrGeneratedIcon(dir)
        setContent {
            Browse(
                loader(),
                listOf(
                    SourceRef(
                        id = "42",
                        name = "拷贝漫画",
                        lang = "zh",
                        extension = "tachiyomi-zh.copymanga",
                        iconUrl = icon.toURI().toString(),
                    ),
                    SourceRef(
                        id = "43",
                        name = "哔咔漫画",
                        lang = "zh",
                        extension = "tachiyomi-zh.picacomic",
                        iconUrl = icon.toURI().toString(),
                    ),
                ),
            )
        }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.BROWSE_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.source("42")).fetchSemanticsNodes().isNotEmpty()
        }
        waitForList("42")
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.sourceIconImage("42"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "a source with an icon must not render the text tile",
            onAllNodesWithTag(ShioriTestTags.sourceIconFallback("42"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty(),
        )
        capture("t29-browse-icons")
    }

    @Test
    fun sourceWithoutIconFallsBackToTheTextTile() = runComposeUiTest {
        setContent {
            Browse(
                loader(),
                listOf(
                    SourceRef(id = "51", name = "拷贝漫画", lang = "zh", extension = "ext", iconUrl = null),
                    SourceRef(id = "52", name = "Nhentai", lang = "en", extension = "ext", iconUrl = null),
                ),
            )
        }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.sourceIconFallback("51"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            onAllNodesWithTag(ShioriTestTags.sourceIconImage("51"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty(),
        )
        capture("t29-browse-icons-fallback")
    }

    @Test
    fun unreadableIconFileFallsBackWithoutCrashing() = runComposeUiTest {
        setContent {
            Browse(
                loader(),
                listOf(
                    SourceRef(
                        id = "61",
                        name = "Broken",
                        lang = "en",
                        extension = "ext",
                        iconUrl = File(System.getProperty("java.io.tmpdir"), "t29-missing-icon.png").toURI().toString(),
                    ),
                ),
            )
        }
        // Coil reports the error; the row must switch back to the text tile.
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(ShioriTestTags.sourceIconFallback("61"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            onAllNodesWithTag(ShioriTestTags.sourceIconImage("61"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty(),
        )
    }
}



