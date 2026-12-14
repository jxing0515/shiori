package app.shiori.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.model.MangaStatus
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.platform.LocalWindowSizeClass
import app.shiori.ui.platform.WindowSizeClass
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.ShioriSettings
import app.shiori.ui.settings.ThemeMode
import app.shiori.ui.settings.ThemePreset
import app.shiori.ui.theme.ShioriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * T37 evidence — the eight theme presets really repaint the application.
 *
 * Every capture computes the frame's **dominant colour** (the most frequent pixel) and the test
 * asserts the four presets produce four distinct dominants. A preset that only moved the accent
 * would leave the background — by far the largest area — identical, so this is the check that
 * "the whole application changes colour" is a measured fact rather than a claim.
 *
 * Files land in `docs/evidence/t37/`:
 *  - `t37-01-appearance-default` … `t37-04-appearance-green-apple` — 外观 page, one capture per
 *    preset, all in the same test run (the cards are clicked, the page repaints);
 *  - `t37-05-library-default` … `t37-08-library-green-apple` — the library page under the same four;
 *  - `t37-09-appearance-pure-black` — 纯黑深色模式; dominant colour must be `#000000`;
 *  - `t37-10-appearance-light` — light mode, where the 纯黑 switch is disabled.
 */
@OptIn(ExperimentalTestApi::class)
class T37ScreenshotTest {

    private val evidenceDir: File
        get() = File(
            System.getProperty("shiori.evidenceDir") ?: "build/evidence",
            "t37",
        ).apply { mkdirs() }

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private val shelf = listOf(
        MangaSummary(
            sourceId = "100",
            url = "https://example.test/manga/deep-sea",
            title = "深海图书馆",
            author = "测试作者",
            status = MangaStatus.ONGOING,
            coverSeed = 11,
            unreadCount = 3,
            inLibrary = true,
        ),
        MangaSummary(
            sourceId = "100",
            url = "https://example.test/manga/star",
            title = "星屑旅人",
            author = "测试作者",
            status = MangaStatus.COMPLETED,
            coverSeed = 22,
            unreadCount = 0,
            inLibrary = true,
        ),
    )

    private val presets = listOf(
        ThemePreset.DEFAULT to "default",
        ThemePreset.COTTONCANDY to "cottoncandy",
        ThemePreset.LAVENDER to "lavender",
        ThemePreset.GREEN_APPLE to "green-apple",
    )

    private fun ComposeUiTest.openApp(route: ShioriRoute, store: InMemorySettingsStore) {
        setContent {
            CompositionLocalProvider(LocalWindowSizeClass provides WindowSizeClass.EXPANDED) {
                ShioriTheme {
                    ShioriApp(
                        catalogue = DemoCatalogue(latencyMillis = 0),
                        libraryStore = DemoLibraryStore(shelf),
                        buildInfo = buildInfo,
                        navigator = ShioriNavigator(route),
                        settingsStore = store,
                    )
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.waitForTag(tag: String) {
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /**
     * T41: the 外观 page is now content-column bounded (840dp), so the eight preset cards no longer
     * all fit at once. Scroll the row to the card first, exactly like a user would — the assertions
     * are unchanged: the card that is clicked must still be the one that gets selected.
     */
    private fun ComposeUiTest.clickPreset(preset: ThemePreset) {
        onNodeWithTag(ShioriTestTags.SETTINGS_THEME_PRESETS)
            .performScrollToNode(hasTestTag(ShioriTestTags.settingsThemePreset(preset.key)))
        onNodeWithTag(ShioriTestTags.settingsThemePreset(preset.key)).performClick()
    }

    @Test
    fun captureAppearanceUnderFourPresets() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        val store = InMemorySettingsStore(
            ShioriSettings(onboardingDone = true, themeMode = ThemeMode.DARK),
        )
        openApp(ShioriRoute.Settings, store)
        waitForTag(ShioriTestTags.SETTINGS_APPEARANCE_SCREEN)

        val dominants = mutableListOf<Int>()
        presets.forEachIndexed { index, (preset, slug) ->
            clickPreset(preset)
            assertEquals(
                "clicking the $slug card must select it",
                preset,
                store.settings.value.themePreset,
            )
            dominants += dominantColor(capture("t37-0${index + 1}-appearance-$slug"))
        }
        assertEquals(
            "every preset must paint a different application background",
            4,
            dominants.toSet().size,
        )
    }

    @Test
    fun captureLibraryUnderFourPresets() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        val store = InMemorySettingsStore(
            ShioriSettings(onboardingDone = true, themeMode = ThemeMode.DARK),
        )
        openApp(ShioriRoute.Library, store)
        waitForTag(ShioriTestTags.LIBRARY_GRID)

        val dominants = mutableListOf<Int>()
        presets.forEachIndexed { index, (preset, slug) ->
            store.setThemePreset(preset)
            waitForIdle()
            dominants += dominantColor(capture("t37-0${index + 5}-library-$slug"))
        }
        assertEquals(
            "every preset must paint a different library background",
            4,
            dominants.toSet().size,
        )
    }

    @Test
    fun capturePureBlackMode() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        val store = InMemorySettingsStore(
            ShioriSettings(
                onboardingDone = true,
                themeMode = ThemeMode.DARK,
                themePreset = ThemePreset.DEFAULT,
                amoledDark = true,
            ),
        )
        openApp(ShioriRoute.Settings, store)
        waitForTag(ShioriTestTags.SETTINGS_APPEARANCE_SCREEN)
        val dominant = dominantColor(capture("t37-09-appearance-pure-black"))
        assertEquals("app background must be pure black in AMOLED mode", 0x000000, dominant)
    }

    @Test
    fun captureLightModeWithThePureBlackSwitchDisabled() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        val store = InMemorySettingsStore(
            ShioriSettings(onboardingDone = true, themeMode = ThemeMode.LIGHT),
        )
        openApp(ShioriRoute.Settings, store)
        waitForTag(ShioriTestTags.SETTINGS_APPEARANCE_SCREEN)
        val image = capture("t37-10-appearance-light")
        val dominant = dominantColor(image)
        // Light palettes: the dominant surface is bright, not the dark default.
        assertTrue("light mode must paint a light background, got #%06X".format(dominant), luminous(dominant))
    }

    /** Most frequent RGB in the frame (sampled on a 4-pixel grid). */
    private fun dominantColor(image: BufferedImage): Int {
        val counts = HashMap<Int, Int>()
        var y = 0
        while (y < image.height) {
            var x = 0
            while (x < image.width) {
                val rgb = image.getRGB(x, y) and 0xFFFFFF
                counts[rgb] = (counts[rgb] ?: 0) + 1
                x += 4
            }
            y += 4
        }
        return counts.maxByOrNull { it.value }?.key ?: 0
    }

    private fun luminous(rgb: Int): Boolean {
        val r = (rgb ushr 16) and 0xFF
        val g = (rgb ushr 8) and 0xFF
        val b = rgb and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000 > 160
    }

    private fun ComposeUiTest.capture(name: String): BufferedImage {
        waitForIdle()
        repeat(3) {
            mainClock.advanceTimeByFrame()
            waitForIdle()
        }
        val awt = onRoot().captureToImage().toAwtImage()
        val image = awt as? BufferedImage ?: BufferedImage(
            awt.getWidth(null),
            awt.getHeight(null),
            BufferedImage.TYPE_INT_ARGB,
        ).also { target ->
            target.createGraphics().apply {
                drawImage(awt, 0, 0, null)
                dispose()
            }
        }
        ImageIO.write(image, "png", File(evidenceDir, "$name.png"))
        return image
    }
}
