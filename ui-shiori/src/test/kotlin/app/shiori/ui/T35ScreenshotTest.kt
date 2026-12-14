package app.shiori.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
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
 * T35 evidence — the More hub after the ten-entry restructure, the two switches in their on state,
 * the 数据与存储 page (real-number layout) and the honest 批量导入 page.
 *
 * `t35-00-more-before.png` is the pre-T35 five-entry More shell. It was captured from the same
 * window/theme/data by this class *before* the restructure was applied (the "before" test case was
 * then removed so re-running the suite cannot overwrite it with the new UI); see
 * `docs/tasks/T35-more-hub.md` for how the pair was produced.
 */
@OptIn(ExperimentalTestApi::class)
class T35ScreenshotTest {

    private val evidenceDir: File
        get() = File(
            System.getProperty("shiori.evidenceDir") ?: "build/evidence",
            "t35",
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

    private fun ComposeUiTest.openApp(
        route: ShioriRoute,
        settings: ShioriSettings = ShioriSettings(onboardingDone = true),
        store: StorageUsageStore? = null,
    ) {
        setContent {
            CompositionLocalProvider(LocalWindowSizeClass provides WindowSizeClass.EXPANDED) {
                ShioriTheme(themeMode = ThemeMode.DARK) {
                    ShioriApp(
                        catalogue = DemoCatalogue(latencyMillis = 0),
                        libraryStore = DemoLibraryStore(emptyList()),
                        buildInfo = buildInfo,
                        navigator = ShioriNavigator(route),
                        settingsStore = InMemorySettingsStore(settings),
                        storageUsage = store,
                    )
                }
            }
        }
        waitForIdle()
    }

    @Test
    fun captureMoreAfterRestructure() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openApp(ShioriRoute.More)
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(ShioriTestTags.MORE_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t35-01-more-after")
    }

    @Test
    fun captureMoreWithBothSwitchesOn() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openApp(
            ShioriRoute.More,
            settings = ShioriSettings(
                onboardingDone = true,
                libraryDownloadedOnly = true,
                incognitoMode = true,
            ),
        )
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(ShioriTestTags.MORE_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t35-02-more-switches-on")
    }

    @Test
    fun captureDataAndStorage() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openApp(ShioriRoute.DataAndStorage, store = storageUsage)
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_TOTAL).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t35-03-data-and-storage")
    }

    @Test
    fun captureBatchImport() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openApp(ShioriRoute.BatchImport)
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(ShioriTestTags.BATCH_IMPORT_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t35-04-batch-import")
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
