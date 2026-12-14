package app.shiori.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.platform.HostCapabilities
import app.shiori.ui.platform.LocalWindowSizeClass
import app.shiori.ui.platform.WindowSizeClass
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.SettingsActions
import app.shiori.ui.theme.ShioriTheme
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * T15 screenshots: settings root + the five local subpages, rendered through the real UI.
 *
 * T36: pinned to COMPACT, so this file keeps documenting the *single-column* settings behaviour
 * (the two-pane EXPANDED layout has its own screenshots in `T36ScreenshotTest`).
 */
@OptIn(ExperimentalTestApi::class)
class SettingsScreenshotTest {

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private class Host : HostCapabilities {
        override fun openUri(uri: String) = Unit
        override fun openDirectory(path: String) = Unit
        override fun copyToClipboard(text: String) = Unit
        override fun chooseDirectory(initialPath: String?): String? = null
    }

    private class Actions : SettingsActions {
        override val dataDirectory: String = "C:/Users/test/AppData/Roaming/Shiori"
        override val logDirectory: String = "C:/Users/test/AppData/Roaming/Shiori/logs"
        override val downloadDirectory: String = "C:/Users/test/AppData/Roaming/Shiori/downloads"
        override suspend fun clearHistory(): Boolean = true
        override suspend fun clearCache(): Long = 0L
    }

    private val evidenceDir: File
        get() = File(System.getProperty("shiori.evidenceDir") ?: "build/evidence").apply { mkdirs() }

    @Test
    fun captureSettingsScreens() = runComposeUiTest {
        setContent {
            ShioriTheme {
                CompositionLocalProvider(LocalWindowSizeClass provides WindowSizeClass.COMPACT) {
                    ShioriApp(
                        catalogue = DemoCatalogue(latencyMillis = 0),
                        libraryStore = DemoLibraryStore(),
                        buildInfo = buildInfo,
                        host = Host(),
                        settingsStore = InMemorySettingsStore(),
                        settingsActions = Actions(),
                    )
                }
            }
        }

        onNodeWithTag(ShioriTestTags.railItem("more")).performClick()
        onNodeWithTag(ShioriTestTags.MORE_SETTINGS_ENTRY).performClick()
        waitFor(ShioriTestTags.SETTINGS_SCREEN)
        capture("t15-01-settings-root")

        captureSubpage(
            rowTag = ShioriTestTags.SETTINGS_ROW_APPEARANCE,
            screenTag = ShioriTestTags.SETTINGS_APPEARANCE_SCREEN,
            name = "t15-02-appearance",
        )
        captureSubpage(
            rowTag = ShioriTestTags.SETTINGS_ROW_READER,
            screenTag = ShioriTestTags.SETTINGS_READER_SCREEN,
            name = "t15-03-reader",
        )
        captureSubpage(
            rowTag = ShioriTestTags.SETTINGS_ROW_LIBRARY,
            screenTag = ShioriTestTags.SETTINGS_LIBRARY_SCREEN,
            name = "t15-04-library",
        )
        captureSubpage(
            rowTag = ShioriTestTags.SETTINGS_ROW_DOWNLOADS,
            screenTag = ShioriTestTags.SETTINGS_DOWNLOADS_SCREEN,
            name = "t15-05-downloads",
        )
        captureSubpage(
            rowTag = ShioriTestTags.SETTINGS_ROW_ADVANCED,
            screenTag = ShioriTestTags.SETTINGS_ADVANCED_SCREEN,
            name = "t15-06-advanced",
        )

        val written = evidenceDir.listFiles { file -> file.name.startsWith("t15-") }.orEmpty()
        assertTrue("expected at least 6 settings screenshots", written.size >= 6)
    }

    private fun ComposeUiTest.captureSubpage(rowTag: String, screenTag: String, name: String) {
        onNodeWithTag(rowTag).performScrollTo().performClick()
        waitFor(screenTag)
        capture(name)
        onNodeWithContentDescription("返回").performClick()
        waitFor(ShioriTestTags.SETTINGS_SCREEN)
    }

    private fun ComposeUiTest.waitFor(tag: String) {
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun ComposeUiTest.capture(name: String) {
        val image = onRoot().captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(evidenceDir, "$name.png"))
    }
}
