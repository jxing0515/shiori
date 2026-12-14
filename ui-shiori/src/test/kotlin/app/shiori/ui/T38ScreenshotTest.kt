package app.shiori.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runSkikoComposeUiTest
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
import app.shiori.ui.settings.ThemeMode
import app.shiori.ui.theme.ShioriTheme
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * T38 evidence — the 数据与存储 page with a real backup section, the import preview dialog and the
 * explicit OVERWRITE confirmation.
 *
 * The backups here are fake value objects (the zip itself is proven in
 * `desktop/src/test/.../T38BackupDesktopTest.kt`); what these screenshots show is the wording and
 * the structure the user actually sees.
 */
@OptIn(ExperimentalTestApi::class)
class T38ScreenshotTest {

    private val evidenceDir: File
        get() = File(
            System.getProperty("shiori.evidenceDir") ?: "build/evidence",
            "t38",
        ).apply { mkdirs() }

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private val storageUsage = FixedStorageUsageStore(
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

    private class ScreenshotStore : BackupStore {
        override suspend fun suggestedFileName(): String = "shiori-backup-2026-11-26-013000.zip"

        override suspend fun export(destinationPath: String): BackupResult<BackupExportOutcome> =
            BackupResult.Ok(
                BackupExportOutcome(
                    fileName = "shiori-backup-2026-11-26-013000.zip",
                    path = "C:/Users/test/Desktop/shiori-backup-2026-11-26-013000.zip",
                    bytes = 1_048_576,
                    counts = BackupCounts(
                        mangas = 15,
                        chapters = 402,
                        categories = 6,
                        categoryLinks = 11,
                        history = 44,
                        metadataEdits = 5,
                        preferences = 37,
                    ),
                ),
            )

        override suspend fun preview(
            filePath: String,
            mode: BackupMode,
        ): BackupResult<BackupImpactView> = BackupResult.Ok(if (mode == BackupMode.MERGE) {
            BackupImpactView(
                mode = BackupMode.MERGE,
                backup = BackupInfoView(
                    schemaVersion = 1,
                    supportedSchemaVersion = 1,
                    appVersion = "1.0.0",
                    databaseSchemaVersion = 48,
                    createdAtIso = "2026-11-26T01:30:00Z",
                    counts = BackupCounts(
                        mangas = 12,
                        chapters = 486,
                        categories = 5,
                        categoryLinks = 9,
                        history = 37,
                        metadataEdits = 3,
                        preferences = 24,
                    ),
                ),
                mangas = BackupImpact(added = 4, kept = 8),
                chapters = BackupImpact(added = 132, kept = 354),
                categories = BackupImpact(added = 1, kept = 4),
                history = BackupImpact(added = 21, kept = 16),
                metadataEdits = BackupImpact(added = 1, kept = 2),
                preferences = BackupImpact(added = 6, kept = 18),
            )
        } else {
            BackupImpactView(
                mode = BackupMode.OVERWRITE,
                backup = BackupInfoView(
                    schemaVersion = 1,
                    supportedSchemaVersion = 1,
                    appVersion = "1.0.0",
                    databaseSchemaVersion = 48,
                    createdAtIso = "2026-11-26T01:30:00Z",
                    counts = BackupCounts(
                        mangas = 12,
                        chapters = 486,
                        categories = 5,
                        categoryLinks = 9,
                        history = 37,
                        metadataEdits = 3,
                        preferences = 24,
                    ),
                ),
                mangas = BackupImpact(added = 12, overwritten = 15),
                chapters = BackupImpact(added = 486, overwritten = 402),
                categories = BackupImpact(added = 5, overwritten = 6),
                history = BackupImpact(added = 37, overwritten = 44),
                metadataEdits = BackupImpact(added = 3, overwritten = 5),
                preferences = BackupImpact(added = 24, overwritten = 31),
            )
        })

        override suspend fun import(
            filePath: String,
            mode: BackupMode,
        ): BackupResult<BackupImportOutcome> = BackupResult.Ok(
            BackupImportOutcome(
                mode = mode,
                impact = if (mode == BackupMode.MERGE) {
                    BackupImpactView(mode, BackupInfoView(1, 1, "1.0.0", 48, "2026-11-26T01:30:00Z", BackupCounts()))
                } else {
                    BackupImpactView(mode, BackupInfoView(1, 1, "1.0.0", 48, "2026-11-26T01:30:00Z", BackupCounts()))
                },
                durationMillis = 842,
            ),
        )
    }

    private class ScreenshotHost : HostCapabilities {
        override fun openUri(uri: String) = Unit
        override fun openDirectory(path: String) = Unit
        override fun copyToClipboard(text: String) = Unit

        override fun chooseFileToSave(
            title: String,
            suggestedName: String,
            extension: String?,
            initialPath: String?,
        ): String = "C:/Users/test/Desktop/$suggestedName"

        override fun chooseFileToOpen(
            title: String,
            extension: String?,
            initialPath: String?,
        ): String = "C:/Users/test/Desktop/shiori-backup-2026-11-25-2130.zip"
    }

    private fun ComposeUiTest.openApp() {
        setContent {
            CompositionLocalProvider(LocalWindowSizeClass provides WindowSizeClass.EXPANDED) {
                ShioriTheme(themeMode = ThemeMode.DARK) {
                    ShioriApp(
                        catalogue = DemoCatalogue(latencyMillis = 0),
                        libraryStore = DemoLibraryStore(emptyList()),
                        buildInfo = buildInfo,
                        host = ScreenshotHost(),
                        navigator = ShioriNavigator(ShioriRoute.DataAndStorage),
                        settingsStore = InMemorySettingsStore(
                            ShioriSettings(onboardingDone = true),
                        ),
                        storageUsage = storageUsage,
                        backupStore = ScreenshotStore(),
                    )
                }
            }
        }
        waitForIdle()
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_TOTAL).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun captureDataAndStorageWithBackupSection() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openApp()
        // Scroll so the backup rows and both explanation paragraphs are in frame.
        onNodeWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_EXPORT).performScrollTo()
        capture("t38-01-data-and-storage-backup")
    }

    @Test
    fun captureImportPreviewDialog() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openApp()
        onNodeWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_IMPORT).performScrollTo().performClick()
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(ShioriTestTags.BACKUP_PREVIEW_DIALOG).fetchSemanticsNodes().isNotEmpty()
        }
        capture("t38-02-import-preview", dialog = true)
    }

    @Test
    fun captureOverwriteConfirmation() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openApp()
        onNodeWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_IMPORT).performScrollTo().performClick()
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(ShioriTestTags.BACKUP_PREVIEW_DIALOG).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.BACKUP_PREVIEW_MODE_OVERWRITE).performClick()
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(ShioriTestTags.BACKUP_PREVIEW_CONFIRM)
                .fetchSemanticsNodes().isNotEmpty() &&
                onAllNodesWithTag(ShioriTestTags.BACKUP_OVERWRITE_CONFIRM_DIALOG)
                    .fetchSemanticsNodes().isEmpty()
        }
        waitForIdle()
        onNodeWithTag(ShioriTestTags.BACKUP_PREVIEW_CONFIRM).performClick()
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(ShioriTestTags.BACKUP_OVERWRITE_CONFIRM_DIALOG)
                .fetchSemanticsNodes().isNotEmpty()
        }
        capture("t38-03-overwrite-confirm", dialog = true)
    }

    /**
     * @param dialog when a dialog is open there are two roots (the page and the dialog layer);
     *   the dialog one is the last, and it is the layer this evidence is about.
     */
    private fun ComposeUiTest.capture(name: String, dialog: Boolean = false) {
        waitForIdle()
        repeat(3) {
            mainClock.advanceTimeByFrame()
            waitForIdle()
        }
        val node = if (dialog) onAllNodes(isRoot())[1] else onRoot()
        ImageIO.write(
            node.captureToImage().toAwtImage(),
            "png",
            File(evidenceDir, "$name.png"),
        )
    }
}
