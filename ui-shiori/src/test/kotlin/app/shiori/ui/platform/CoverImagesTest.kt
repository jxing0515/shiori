package app.shiori.ui.platform

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.components.ShioriCover
import app.shiori.ui.theme.ShioriTheme
import coil3.ImageLoader
import coil3.PlatformContext
import app.shiori.ui.reader.LocalFileUriFetcher
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * T19 render-path coverage for real covers:
 *  1. a loadable URL decodes through Coil and the placeholder is removed;
 *  2. a missing URL keeps the deterministic placeholder;
 *  3. a failing URL (file not found) falls back to the placeholder and never shows a blank cell.
 */
@OptIn(ExperimentalTestApi::class)
class CoverImagesTest {

    private fun writeCover(file: File, hue: Float): File {
        file.parentFile?.mkdirs()
        val image = BufferedImage(120, 180, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        try {
            g.color = Color.getHSBColor(hue, 0.6f, 0.8f)
            g.fillRect(0, 0, 120, 180)
            g.color = Color.WHITE
            g.font = g.font.deriveFont(48f)
            g.drawString("C", 40, 110)
        } finally {
            g.dispose()
        }
        ImageIO.write(image, "png", file)
        return file
    }

    private fun loader(): ImageLoader = ImageLoader.Builder(PlatformContext.INSTANCE)
        .components { add(LocalFileUriFetcher.Factory(), coil3.Uri::class) }
        .build()

    @Test
    fun coverLoadSuccessPlaceholderThenImage() = runComposeUiTest {
        val dir = createTempDir("cover-test")
        val cover = writeCover(File(dir, "cover.png"), 0.55f)
        val model = ShioriCoverModel(
            url = cover.toURI().toString(),
            seed = 1,
            title = "有封面",
        )
        val imageLoader = loader()
        try {
            setContent {
                // Provides the Coil-backed images the production shell installs.
                androidx.compose.runtime.CompositionLocalProvider(
                    LocalShioriImages provides CoilShioriImages(imageLoader),
                ) {
                    Box(modifier = Modifier.size(80.dp, 120.dp)) {
                        ShioriCover(model = model, modifier = Modifier.fillMaxSize())
                    }
                }
            }

            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(
                    ShioriTestTags.coverPlaceholder("有封面"),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes().isEmpty()
            }
            assertTrue(
                "cover image node should exist after a successful decode",
                onAllNodesWithTag(
                    ShioriTestTags.coverImage("有封面"),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes().isNotEmpty(),
            )
        } finally {
            imageLoader.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun missingUrlKeepsPlaceholderAndSkipsImage() = runComposeUiTest {
        val imageLoader = loader()
        try {
            setContent {
                ShioriTheme {
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalShioriImages provides CoilShioriImages(imageLoader),
                    ) {
                        Box(modifier = Modifier.size(80.dp, 120.dp)) {
                            ShioriCover(
                                model = ShioriCoverModel(url = null, seed = 2, title = "无封面"),
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }
            onNodeWithTag(
                ShioriTestTags.coverPlaceholder("无封面"),
                useUnmergedTree = true,
            ).assertExists()
            assertTrue(
                "no image node is composed without a URL",
                onAllNodesWithTag(
                    ShioriTestTags.coverImage("无封面"),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes().isEmpty(),
            )
        } finally {
            imageLoader.shutdown()
        }
    }

    @Test
    fun failingUrlFallsBackToPlaceholder() = runComposeUiTest {
        val dir = createTempDir("cover-test-fail")
        val missing = File(dir, "does-not-exist.png")
        val model = ShioriCoverModel(
            url = missing.toURI().toString(),
            seed = 3,
            title = "坏封面",
        )
        val imageLoader = loader()
        try {
            setContent {
                ShioriTheme {
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalShioriImages provides CoilShioriImages(imageLoader),
                    ) {
                        Box(modifier = Modifier.size(80.dp, 120.dp)) {
                            ShioriCover(model = model, modifier = Modifier.fillMaxSize())
                        }
                    }
                }
            }

            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(
                    ShioriTestTags.coverImage("坏封面"),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes().isEmpty()
            }
            onNodeWithTag(
                ShioriTestTags.coverPlaceholder("坏封面"),
                useUnmergedTree = true,
            ).assertExists()
        } finally {
            imageLoader.shutdown()
            dir.deleteRecursively()
        }
    }
}
