package app.shiori.ui

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.data.FixedStorageUsageStore
import app.shiori.ui.data.InMemoryLibraryUpdateErrorStore
import app.shiori.ui.data.StorageUsage
import app.shiori.ui.data.StorageUsageStore
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.ShioriSettings
import app.shiori.ui.theme.ShioriTheme
import app.shiori.ui.platform.WindowSizeClass
import app.shiori.ui.platform.LocalWindowSizeClass
import androidx.compose.runtime.CompositionLocalProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T35 acceptance for the More hub: the three-layer structure, both global switches with their real
 * effects, and the three new entries.
 *
 * The switch effects are asserted *through the shelf*, not through a callback log: 仅限已下载 has to
 * remove a manga from the rendered shelf and put it back when switched off, and 无痕模式 has to reach
 * the persisted settings the reader reads. The data-layer halves (SQL filtering, history writes) are
 * covered by `desktop/src/test/.../T35*.kt`.
 */
@OptIn(ExperimentalTestApi::class)
class T35MoreHubTest {

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private fun summary(title: String, url: String, downloadCount: Int) = MangaSummary(
        sourceId = "demo.mangadex",
        url = url,
        title = title,
        chapterCount = 10,
        downloadCount = downloadCount,
        coverSeed = title.hashCode(),
    )

    private val downloaded = summary("已下载作品", "https://demo.test/downloaded", downloadCount = 3)
    private val notDownloaded = summary("未下载作品", "https://demo.test/plain", downloadCount = 0)

    private fun ComposeUiTest.setApp(
        navigator: ShioriNavigator = ShioriNavigator(ShioriRoute.More),
        libraryStore: DemoLibraryStore = DemoLibraryStore(emptyList()),
        settingsStore: InMemorySettingsStore = InMemorySettingsStore(),
        storageUsage: StorageUsageStore? = null,
        errors: InMemoryLibraryUpdateErrorStore = InMemoryLibraryUpdateErrorStore(),
    ) {
        setContent {
            CompositionLocalProvider(LocalWindowSizeClass provides WindowSizeClass.EXPANDED) {
                ShioriTheme {
                    ShioriApp(
                        catalogue = DemoCatalogue(latencyMillis = 0),
                        libraryStore = libraryStore,
                        buildInfo = buildInfo,
                        navigator = navigator,
                        settingsStore = settingsStore,
                        libraryUpdateErrors = errors,
                        storageUsage = storageUsage,
                    )
                }
            }
        }
        waitForIdle()
    }

    // --- structure ------------------------------------------------------------------------

    @Test
    fun moreHubRendersSwitchZoneListZoneAndBottomZone() = runComposeUiTest {
        setApp()

        onNodeWithTag(ShioriTestTags.MORE_SCREEN).assertIsDisplayed()

        // 开关区
        onNodeWithTag(ShioriTestTags.MORE_DOWNLOADED_ONLY_ENTRY).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.MORE_INCOGNITO_ENTRY).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.MORE_DOWNLOADED_ONLY_SWITCH).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.MORE_INCOGNITO_SWITCH).assertIsDisplayed()

        // 列表区 (六项，可能超出首屏，断言存在即结构完整)
        listOf(
            ShioriTestTags.MORE_DOWNLOADS_ENTRY,
            ShioriTestTags.MORE_CATEGORIES_ENTRY,
            ShioriTestTags.MORE_STATISTICS_ENTRY,
            ShioriTestTags.MORE_UPDATE_ERRORS_ENTRY,
            ShioriTestTags.MORE_DATA_STORAGE_ENTRY,
            ShioriTestTags.MORE_BATCH_IMPORT_ENTRY,
        ).forEach { tag ->
            onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        }

        // 底部
        onNodeWithTag(ShioriTestTags.MORE_SETTINGS_ENTRY).performScrollTo().assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.MORE_ABOUT_ENTRY).performScrollTo().assertIsDisplayed()
    }

    // --- 仅限已下载内容 ----------------------------------------------------------------

    @Test
    fun downloadedOnlySwitchFiltersTheShelfAndRestoresIt() = runComposeUiTest {
        val shelf = DemoLibraryStore(listOf(downloaded, notDownloaded))
        val settings = InMemorySettingsStore()
        setApp(libraryStore = shelf, settingsStore = settings)

        onNodeWithTag(ShioriTestTags.railItem("library")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.manga(notDownloaded.url)).fetchSemanticsNodes().isNotEmpty()
        }

        // Turn the switch on from 更多.
        onNodeWithTag(ShioriTestTags.railItem("more")).performClick()
        onNodeWithTag(ShioriTestTags.MORE_DOWNLOADED_ONLY_SWITCH).performClick()
        onNodeWithTag(ShioriTestTags.MORE_DOWNLOADED_ONLY_SWITCH).assertIsOn()
        assertEquals("the switch must reach the persisted settings", listOf(true), settings.downloadedOnlyChanges)

        // The shelf now hides the manga without downloaded chapters.
        onNodeWithTag(ShioriTestTags.railItem("library")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.manga(notDownloaded.url)).fetchSemanticsNodes().isEmpty() &&
                onAllNodesWithTag(ShioriTestTags.manga(downloaded.url)).fetchSemanticsNodes().isNotEmpty()
        }

        // Turn it off: the whole shelf comes back.
        onNodeWithTag(ShioriTestTags.railItem("more")).performClick()
        onNodeWithTag(ShioriTestTags.MORE_DOWNLOADED_ONLY_SWITCH).performClick()
        onNodeWithTag(ShioriTestTags.MORE_DOWNLOADED_ONLY_SWITCH).assertIsOff()
        assertEquals(listOf(true, false), settings.downloadedOnlyChanges)

        onNodeWithTag(ShioriTestTags.railItem("library")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.manga(notDownloaded.url)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun downloadedOnlyAppliesAtStartupFromThePersistedSetting() = runComposeUiTest {
        // "Restart": the settings store already holds true, and the app is composed from scratch.
        val shelf = DemoLibraryStore(listOf(downloaded, notDownloaded))
        setApp(
            navigator = ShioriNavigator(ShioriRoute.Library),
            libraryStore = shelf,
            settingsStore = InMemorySettingsStore(
                ShioriSettings(onboardingDone = true, libraryDownloadedOnly = true),
            ),
        )

        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.manga(downloaded.url)).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "a persisted 仅限已下载 must filter the shelf on the very first frame",
            onAllNodesWithTag(ShioriTestTags.manga(notDownloaded.url)).fetchSemanticsNodes().isEmpty(),
        )
    }

    // --- 无痕模式 ----------------------------------------------------------------------

    @Test
    fun incognitoSwitchReachesThePersistedSettings() = runComposeUiTest {
        val settings = InMemorySettingsStore()
        setApp(settingsStore = settings)

        onNodeWithTag(ShioriTestTags.MORE_INCOGNITO_SWITCH).assertIsOff()
        onNodeWithTag(ShioriTestTags.MORE_INCOGNITO_SWITCH).performClick()
        onNodeWithTag(ShioriTestTags.MORE_INCOGNITO_SWITCH).assertIsOn()
        assertEquals(listOf(true), settings.incognitoChanges)
        assertTrue(settings.settings.value.incognitoMode)

        onNodeWithTag(ShioriTestTags.MORE_INCOGNITO_SWITCH).performClick()
        onNodeWithTag(ShioriTestTags.MORE_INCOGNITO_SWITCH).assertIsOff()
        assertEquals(listOf(true, false), settings.incognitoChanges)
    }

    @Test
    fun incognitoSwitchStartsOnWhenThePersistedSettingIsTrue() = runComposeUiTest {
        setApp(
            settingsStore = InMemorySettingsStore(
                ShioriSettings(onboardingDone = true, incognitoMode = true),
            ),
        )
        onNodeWithTag(ShioriTestTags.MORE_INCOGNITO_SWITCH).assertIsOn()
    }

    // --- entries --------------------------------------------------------------------------

    @Test
    fun libraryUpdateErrorsIsReachableFromMore() = runComposeUiTest {
        setApp()

        onNodeWithTag(ShioriTestTags.MORE_UPDATE_ERRORS_ENTRY).performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.LIBUPDATE_ERRORS_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.LIBUPDATE_ERRORS_SCREEN).assertIsDisplayed()
    }

    @Test
    fun dataAndStorageShowsRealDirectoriesAndMeasuredUsage() = runComposeUiTest {
        val usage = StorageUsage(
            dataDirectory = "/data/Shiori",
            logDirectory = "/data/Shiori/logs",
            downloadDirectory = "/data/Shiori/downloads",
            cacheDirectory = "/data/Shiori/cache",
            totalBytes = 2_097_152,
            downloadBytes = 1_048_576,
            cacheBytes = 524_288,
            logBytes = 4_096,
        )
        setApp(storageUsage = FixedStorageUsageStore(usage))

        onNodeWithTag(ShioriTestTags.MORE_DATA_STORAGE_ENTRY).performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        waitForIdle()

        onNodeWithTag(ShioriTestTags.DATA_STORAGE_TOTAL).assertIsDisplayed()
        assertTrue(
            "the total size must come from the measured snapshot",
            onAllNodesWithText("2.0 MB").fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "downloads are a measured breakdown of the data root",
            onAllNodesWithText("1.0 MB").fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "the real data directory must be shown",
            onAllNodesWithText("/data/Shiori", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        // Backup/restore is a stated placeholder, not a button that does nothing.
        onNodeWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_UNAVAILABLE).performScrollTo().assertIsDisplayed()
        assertTrue(
            onAllNodesWithText("备份引擎", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun dataAndStorageDoesNotFakeNumbersWithoutARealStore() = runComposeUiTest {
        setApp(storageUsage = null)

        onNodeWithTag(ShioriTestTags.MORE_DATA_STORAGE_ENTRY).performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        waitForIdle()

        assertTrue(
            "no data layer → an explicit note, never a 0 B number",
            onAllNodesWithText("读不到真实目录", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            onAllNodesWithText("0 B").fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun batchImportStatesTheLimitationInsteadOfShowingADeadForm() = runComposeUiTest {
        setApp()

        onNodeWithTag(ShioriTestTags.MORE_BATCH_IMPORT_ENTRY).performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.BATCH_IMPORT_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }

        assertTrue(
            onAllNodesWithText("本期未接入", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "the page must point at the manual path",
            onAllNodesWithText("加入书架", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
    }
}
