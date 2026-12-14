package app.shiori.ui.screens

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.ShioriApp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.data.BackupCounts
import app.shiori.ui.data.BackupExportOutcome
import app.shiori.ui.data.BackupImpact
import app.shiori.ui.data.BackupImpactView
import app.shiori.ui.data.BackupImportOutcome
import app.shiori.ui.data.BackupInfoView
import app.shiori.ui.data.BackupMode
import app.shiori.ui.data.BackupResult
import app.shiori.ui.data.BackupStore
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.data.FixedStorageUsageStore
import app.shiori.ui.data.StorageUsage
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.platform.HostCapabilities
import app.shiori.ui.platform.LocalWindowSizeClass
import app.shiori.ui.platform.WindowSizeClass
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.ShioriSettings
import app.shiori.ui.theme.ShioriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * T9 acceptance at the screen seam — 设置 → 数据与存储 → 备份与恢复.
 *
 * With a host that supports [MultiExtensionFilePicker] (the desktop one), the import dialog must
 * ask for **both** `.zip` and `.tachibk`; whichever file comes back goes straight into the existing
 * `BackupStore.preview` (the data layer owns format detection/decoding, no second path here).
 * A legacy host keeps the old single-`zip` call, so existing fakes/previews behave exactly as
 * before. Export is untouched: still a `.zip` save dialog.
 */
@OptIn(ExperimentalTestApi::class)
class BackupImportFilePickerTest {

    private val info = BackupInfoView(
        schemaVersion = 1,
        supportedSchemaVersion = 1,
        appVersion = "1.0.0",
        databaseSchemaVersion = 48,
        createdAtIso = "2026-11-26T01:30:00Z",
        counts = BackupCounts(mangas = 2, chapters = 5, categories = 1),
    )

    private fun impact(mode: BackupMode) = BackupImpactView(
        mode = mode,
        backup = info,
        mangas = BackupImpact(added = 1),
        chapters = BackupImpact(added = 3),
    )

    private inner class RecordingStore : BackupStore {
        val previewCalls = mutableListOf<Pair<String, BackupMode>>()
        val exportCalls = mutableListOf<String>()

        override suspend fun suggestedFileName(): String = "shiori-backup-2026-11-26-013000.zip"

        override suspend fun export(destinationPath: String): BackupResult<BackupExportOutcome> {
            exportCalls += destinationPath
            return BackupResult.Ok(
                BackupExportOutcome(
                    fileName = "shiori-backup.zip",
                    path = destinationPath,
                    bytes = 128,
                    counts = BackupCounts(),
                ),
            )
        }

        override suspend fun preview(filePath: String, mode: BackupMode): BackupResult<BackupImpactView> {
            previewCalls += filePath to mode
            return BackupResult.Ok(impact(mode))
        }

        override suspend fun import(filePath: String, mode: BackupMode): BackupResult<BackupImportOutcome> =
            BackupResult.Ok(BackupImportOutcome(mode, impact(mode), 1))
    }

    /** Desktop-like host: implements the multi-extension capability and records what it was asked. */
    private class MultiPickerHost(var openTarget: String?) :
        HostCapabilities,
        MultiExtensionFilePicker {
        var requestedExtensions: List<String>? = null
        var singleExtension: String? = null
        var saveExtension: String? = null
        var saveTitle: String? = null

        override fun openUri(uri: String) = Unit
        override fun openDirectory(path: String) = Unit
        override fun copyToClipboard(text: String) = Unit

        override fun chooseFileToOpen(title: String, extension: String?, initialPath: String?): String? {
            singleExtension = extension
            return openTarget
        }

        override fun chooseFileToOpen(title: String, extensions: List<String>, initialPath: String?): String? {
            requestedExtensions = extensions
            return openTarget
        }

        override fun chooseFileToSave(
            title: String,
            suggestedName: String,
            extension: String?,
            initialPath: String?,
        ): String? {
            saveTitle = title
            saveExtension = extension
            return "C:/backups/shiori-backup-2026-11-26-013000.zip"
        }
    }

    /** Pre-T9 host shape: only the single-extension seam. */
    private class LegacyHost(var openTarget: String?) : HostCapabilities {
        var singleExtension: String? = null

        override fun openUri(uri: String) = Unit
        override fun openDirectory(path: String) = Unit
        override fun copyToClipboard(text: String) = Unit

        override fun chooseFileToOpen(title: String, extension: String?, initialPath: String?): String? {
            singleExtension = extension
            return openTarget
        }
    }

    private fun ComposeUiTest.setPage(host: HostCapabilities, store: BackupStore) {
        setContent {
            CompositionLocalProvider(LocalWindowSizeClass provides WindowSizeClass.EXPANDED) {
                ShioriTheme {
                    ShioriApp(
                        catalogue = DemoCatalogue(latencyMillis = 0),
                        libraryStore = DemoLibraryStore(emptyList()),
                        buildInfo = ShioriBuildInfo(
                            appName = "Shiori",
                            version = "1.0.0",
                            upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
                            dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
                        ),
                        host = host,
                        navigator = ShioriNavigator(ShioriRoute.DataAndStorage),
                        settingsStore = InMemorySettingsStore(ShioriSettings(onboardingDone = true)),
                        storageUsage = FixedStorageUsageStore(
                            StorageUsage(
                                dataDirectory = "C:\\data\\Shiori",
                                logDirectory = "C:\\data\\Shiori\\logs",
                                downloadDirectory = "C:\\data\\Shiori\\downloads",
                                cacheDirectory = "C:\\data\\Shiori\\cache",
                                totalBytes = 1024,
                                downloadBytes = 512,
                                cacheBytes = 256,
                                logBytes = 64,
                            ),
                        ),
                        backupStore = store,
                    )
                }
            }
        }
        waitForIdle()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_IMPORT).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun ComposeUiTest.tapImport() {
        onNodeWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_IMPORT).performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.BACKUP_PREVIEW_DIALOG).fetchSemanticsNodes().isNotEmpty() ||
                onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_ERROR).fetchSemanticsNodes().isNotEmpty()
        }
    }

    // --- import: both formats ---------------------------------------------------------------

    @Test
    fun `import dialog offers zip and tachibk and previews a chosen tachibk`() = runComposeUiTest {
        val host = MultiPickerHost(openTarget = "C:/Downloads/app.komikku_2026-11-26_17-39.tachibk")
        val store = RecordingStore()
        setPage(host, store)

        tapImport()

        assertEquals(
            "the import picker must filter on both backup formats",
            listOf("zip", "tachibk"),
            host.requestedExtensions,
        )
        assertNull("the multi-extension capability replaces the single-extension call", host.singleExtension)
        assertEquals(
            "the picked .tachibk goes straight to the existing preview/import pipeline",
            listOf("C:/Downloads/app.komikku_2026-11-26_17-39.tachibk" to BackupMode.MERGE),
            store.previewCalls,
        )
        onNodeWithTag(ShioriTestTags.BACKUP_PREVIEW_DIALOG).assertIsDisplayed()
    }

    @Test
    fun `a zip backup picked from the same dialog also reaches the preview pipeline`() = runComposeUiTest {
        val host = MultiPickerHost(openTarget = "C:/backups/shiori-backup-2026-11-26.zip")
        val store = RecordingStore()
        setPage(host, store)

        tapImport()

        assertEquals(listOf("zip", "tachibk"), host.requestedExtensions)
        assertEquals(
            listOf("C:/backups/shiori-backup-2026-11-26.zip" to BackupMode.MERGE),
            store.previewCalls,
        )
    }

    @Test
    fun `legacy hosts keep the single zip filter`() = runComposeUiTest {
        val host = LegacyHost(openTarget = "C:/backups/shiori-backup.zip")
        val store = RecordingStore()
        setPage(host, store)

        tapImport()

        assertEquals("zip", host.singleExtension)
        assertEquals(listOf("C:/backups/shiori-backup.zip" to BackupMode.MERGE), store.previewCalls)
    }

    // --- export stays zip --------------------------------------------------------------------

    @Test
    fun `export still uses a zip save dialog`() = runComposeUiTest {
        val host = MultiPickerHost(openTarget = null)
        val store = RecordingStore()
        setPage(host, store)

        onNodeWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_EXPORT).performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { store.exportCalls.isNotEmpty() }

        assertEquals("导出备份", host.saveTitle)
        assertEquals("export format is unchanged: still zip", "zip", host.saveExtension)
        assertEquals(
            listOf("C:/backups/shiori-backup-2026-11-26-013000.zip"),
            store.exportCalls,
        )
    }
}
