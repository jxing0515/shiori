package app.shiori.ui.reader

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollToNode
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
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.Uri
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.imageio.ImageIO

/**
 * Renders the real acceptance walk-through and writes PNGs to `docs/evidence/`:
 *
 *   详情页 -> 点击章节 -> 单页翻页 -> 长条模式 -> 切回单页 -> 退出重进（恢复位置）
 *
 * A real Coil loader decodes the real fixture PNGs, so the screenshots show actual page pixels
 * (the HUD's "已解码 n/m" counter is the proof that decode finished before the capture).
 */
@OptIn(ExperimentalTestApi::class)
class ReaderScreenshotTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private val evidenceDir: File
        get() = File(System.getProperty("shiori.evidenceDir") ?: "build/evidence").apply { mkdirs() }

    private val firstChapterUrl = "test://manga/1/chapter/1"

    @Test
    fun captureDetailToReaderWalkthrough() = runComposeUiTest {
        val catalogue = TestCatalogue(chapters(count = 3, pages = 6))
        val pageSource = LocalPageSource(temp.newFolder("pages"), count = 6)
        val store = InMemoryReaderProgressStore()
        val navigator = ShioriNavigator(ShioriRoute.Manga("test.source", "test://manga/1"))
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE)
            .components { add(LocalFileUriFetcher.Factory(), Uri::class) }
            .build()

        try {
            setContent {
                ShioriTheme {
                    CompositionLocalProvider(LocalShioriImageLoader provides loader) {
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
            }

            // 1. detail screen with the chapter list
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithTag(ShioriTestTags.MANGA_CONTENT).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag(ShioriTestTags.MANGA_CONTENT).performScrollToNode(
                hasTestTag(ShioriTestTags.CHAPTER_HEADER),
            )
            capture("t5-00-detail-chapter-list")

            // 2. open the first chapter from the detail screen
            onNodeWithTag(ShioriTestTags.MANGA_CONTENT).performScrollToNode(
                hasTestTag(ShioriTestTags.chapter(firstChapterUrl)),
            )
            onNodeWithTag(ShioriTestTags.chapter(firstChapterUrl)).performClick()
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithTag(ShioriTestTags.READER_SURFACE).fetchSemanticsNodes().isNotEmpty()
            }
            waitUntil(timeoutMillis = 10_000) { pageReady() }
            capture("t5-01-reader-single-page")

            // 3. page forward twice through the tap region
            repeat(2) {
                onNodeWithTag(ShioriTestTags.READER_SURFACE).performMouseInput {
                    click(Offset(width * 0.9f, height * 0.5f))
                }
            }
            waitUntil(timeoutMillis = 5_000) { indicatorText() == "3 / 6" }
            waitUntil(timeoutMillis = 10_000) { pageReady() }
            capture("t5-02-reader-single-page-p3")

            // 4. continuous (webtoon) mode, same position
            onNodeWithTag(ShioriTestTags.READER_MODE_TOGGLE).performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(ShioriTestTags.READER_CONTINUOUS).fetchSemanticsNodes().isNotEmpty()
            }
            waitUntil(timeoutMillis = 10_000) { pageReady() }
            capture("t5-03-reader-continuous")

            // 5. back to single page
            onNodeWithTag(ShioriTestTags.READER_MODE_TOGGLE).performClick()
            waitUntil(timeoutMillis = 5_000) { indicatorText() == "3 / 6" }
            capture("t5-04-reader-mode-switched-back")

            // 6. leave the reader, come back -> restored at page 3
            waitUntil(timeoutMillis = 5_000) {
                runBlocking { store.loadProgress("test.source", "test://manga/1", firstChapterUrl)?.pageIndex == 2 }
            }
            onNodeWithTag(ShioriTestTags.READER_BACK).performClick()
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithTag(ShioriTestTags.MANGA_CONTENT).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag(ShioriTestTags.MANGA_CONTENT).performScrollToNode(
                hasTestTag(ShioriTestTags.chapter(firstChapterUrl)),
            )
            onNodeWithTag(ShioriTestTags.chapter(firstChapterUrl)).performClick()
            waitUntil(timeoutMillis = 5_000) { indicatorText() == "3 / 6" }
            waitUntil(timeoutMillis = 10_000) { pageReady() }
            capture("t5-05-reader-restored-position")

            val written = evidenceDir.listFiles { file -> file.name.startsWith("t5-0") }.orEmpty()
            assertTrue("expected reader screenshots in ${evidenceDir.path}", written.size >= 6)
        } finally {
            loader.shutdown()
        }
    }

    private fun ComposeUiTest.pageReady(): Boolean =
        onAllNodesWithTag(ShioriTestTags.READER_PAGE_READY).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.indicatorText(): String? = onAllNodesWithTag(ShioriTestTags.READER_PAGE_INDICATOR)
        .fetchSemanticsNodes()
        .firstOrNull()
        ?.config
        ?.getOrNull(SemanticsProperties.Text)
        ?.joinToString("") { it.text }

    private fun ComposeUiTest.capture(name: String) {
        val image = onRoot().captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(evidenceDir, "$name.png"))
    }
}

