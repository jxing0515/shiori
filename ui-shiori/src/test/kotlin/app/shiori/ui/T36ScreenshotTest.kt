package app.shiori.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.data.FixedStorageUsageStore
import app.shiori.ui.data.StorageUsage
import app.shiori.ui.data.StorageUsageStore
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.platform.LocalWindowSizeClass
import app.shiori.ui.platform.WindowSizeClass
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.ShioriSettings
import app.shiori.ui.settings.ThemeMode
import app.shiori.ui.theme.ShioriTheme
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * T36 evidence — the settings page in both layouts plus the four new categories.
 *
 * Files land in `docs/evidence/t36/` (the suite copies them there):
 *  - `t36-01-settings-two-pane`  — EXPANDED, left category list + 外观 on the right;
 *  - `t36-02-settings-single-pane` — COMPACT, the unchanged single-column list;
 *  - `t36-03-progress` / `t36-04-browse` / `t36-05-data-and-storage` / `t36-06-privacy` — the four
 *    new categories, rendered inside the right pane (two-pane layout) to prove they are embedded,
 *    not pushed.
 */
@OptIn(ExperimentalTestApi::class)
class T36ScreenshotTest {

    private val evidenceDir: File
        get() = File(
            System.getProperty("shiori.evidenceDir") ?: "build/evidence",
            "t36",
        ).apply { mkdirs() }

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private val storageUsage: StorageUsageStore = FixedStorageUsageStore(
        StorageUsage(
            dataDirectory = "C:\\Users\\test\\AppData\\Roaming\\Shiori",
            logDirectory = "C:\\Users\\test\\AppData\\Roaming\\Shiori\\logs",
            downloadDirectory = "C:\\Users\\test\\AppData\\Roaming\\Shiori\\downloads",
            cacheDirectory = "C:\\Users\\test\\AppData\\Roaming\\Shiori\\cache",
            totalBytes = 412_000_000L,
            downloadBytes = 268_000_000L,
            cacheBytes = 96_000_000L,
            logBytes = 1_400_000L,
        ),
    )

    private fun ComposeUiTest.openSettings(tier: WindowSizeClass, store: StorageUsageStore = storageUsage) {
        setContent {
            CompositionLocalProvider(LocalWindowSizeClass provides tier) {
                ShioriTheme(themeMode = ThemeMode.DARK) {
                    ShioriApp(
                        catalogue = DemoCatalogue(latencyMillis = 0),
                        libraryStore = DemoLibraryStore(emptyList()),
                        buildInfo = buildInfo,
                        navigator = ShioriNavigator(ShioriRoute.Settings),
                        settingsStore = InMemorySettingsStore(
                            ShioriSettings(onboardingDone = true),
                        ),
                        storageUsage = store,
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

    @Test
    fun captureTwoPaneSettings() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openSettings(WindowSizeClass.EXPANDED)
        waitForTag(ShioriTestTags.SETTINGS_APPEARANCE_SCREEN)
        capture("t36-01-settings-two-pane")
    }

    @Test
    fun captureSinglePaneSettings() = runSkikoComposeUiTest(size = Size(1000f, 1000f)) {
        openSettings(WindowSizeClass.COMPACT)
        waitForTag(ShioriTestTags.SETTINGS_SCREEN)
        capture("t36-02-settings-single-pane")
    }

    @Test
    fun captureProgress() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openSettings(WindowSizeClass.EXPANDED)
        waitForTag(ShioriTestTags.SETTINGS_CATEGORY_PANE)
        onNodeWithTag(ShioriTestTags.settingsCategoryRow("progress")).performClick()
        waitForTag(ShioriTestTags.SETTINGS_PROGRESS_SCREEN)
        capture("t36-03-progress")
    }

    @Test
    fun captureBrowse() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openSettings(WindowSizeClass.EXPANDED)
        waitForTag(ShioriTestTags.SETTINGS_CATEGORY_PANE)
        onNodeWithTag(ShioriTestTags.settingsCategoryRow("browse")).performClick()
        waitForTag(ShioriTestTags.SETTINGS_BROWSE_SCREEN)
        capture("t36-04-browse")
    }

    @Test
    fun captureDataAndStorage() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openSettings(WindowSizeClass.EXPANDED)
        waitForTag(ShioriTestTags.SETTINGS_CATEGORY_PANE)
        onNodeWithTag(ShioriTestTags.settingsCategoryRow("data-and-storage")).performClick()
        waitForTag(ShioriTestTags.DATA_STORAGE_TOTAL)
        capture("t36-05-data-and-storage")
    }

    @Test
    fun capturePrivacy() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openSettings(WindowSizeClass.EXPANDED)
        waitForTag(ShioriTestTags.SETTINGS_CATEGORY_PANE)
        onNodeWithTag(ShioriTestTags.settingsCategoryRow("privacy")).performClick()
        waitForTag(ShioriTestTags.SETTINGS_PRIVACY_SCREEN)
        capture("t36-06-privacy")
    }

    private fun ComposeUiTest.capture(name: String) {
        waitForIdle()
        repeat(3) {
            mainClock.advanceTimeByFrame()
            waitForIdle()
        }
        ImageIO.write(
            onRoot().captureToImage().toAwtImage(),
            "png",
            File(evidenceDir, "$name.png"),
        )
    }
}
