package app.shiori.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.BackupCounts
import app.shiori.ui.data.BackupExportOutcome
import app.shiori.ui.data.BackupFailure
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
import app.shiori.ui.platform.ShioriStrings
import app.shiori.ui.platform.WindowSizeClass
import app.shiori.ui.platform.LocalWindowSizeClass
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.ShioriSettings
import app.shiori.ui.theme.ShioriTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Minimal `BackupInfoView` for fakes that only care about the impact numbers. */
private val emptyBackupInfo = BackupInfoView(
    schemaVersion = 1,
    supportedSchemaVersion = 1,
    appVersion = "1.0.0",
    databaseSchemaVersion = 48,
    createdAtIso = "2026-11-26T01:30:00Z",
    counts = BackupCounts(),
)

/**
 * T38 acceptance for 设置 → 数据与存储 → 备份与恢复.
 *
 * Everything here is driven through the real screen with a fake [BackupStore] and a fake
 * [HostCapabilities]; the engine's own behaviour (zip contents, preview counts, merge vs overwrite,
 * version refusal, rollback) is covered against a real database in
 * `desktop/src/test/.../T38BackupDesktopTest.kt`. The split matters: the UI test proves the screen
 * asks the right thing and shows what came back, the desktop test proves the thing it asks for is
 * real.
 */
@OptIn(ExperimentalTestApi::class)
class T38BackupTest {

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private val strings: ShioriStrings = object : ShioriStrings {}

    private val usage = FixedStorageUsageStore(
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
    )

    private val backupCounts = BackupCounts(
        mangas = 2,
        chapters = 5,
        categories = 1,
        categoryLinks = 2,
        history = 3,
        metadataEdits = 1,
        preferences = 4,
    )

    private fun info(schemaVersion: Int = 1) = BackupInfoView(
        schemaVersion = schemaVersion,
        supportedSchemaVersion = 1,
        appVersion = "1.0.0",
        databaseSchemaVersion = 48,
        createdAtIso = "2026-11-26T01:30:00Z",
        counts = backupCounts,
    )

    private fun mergeImpact(added: Int = 1, kept: Int = 0) = BackupImpactView(
        mode = BackupMode.MERGE,
        backup = info(),
        mangas = BackupImpact(added = added, kept = kept),
        chapters = BackupImpact(added = 3, kept = 2),
        categories = BackupImpact(added = 1),
        history = BackupImpact(added = 2, kept = 1),
        preferences = BackupImpact(added = 4),
    )

    private fun overwriteImpact(added: Int = 2, overwritten: Int = 4) = BackupImpactView(
        mode = BackupMode.OVERWRITE,
        backup = info(),
        mangas = BackupImpact(added = added, overwritten = overwritten),
        chapters = BackupImpact(added = 5, overwritten = 9),
        categories = BackupImpact(added = 1, overwritten = 2),
        history = BackupImpact(added = 3, overwritten = 6),
        preferences = BackupImpact(added = 4, overwritten = 7),
    )

    // --- fakes -------------------------------------------------------------------------

    private class FakeBackupStore : BackupStore {
        var exportResult: BackupResult<BackupExportOutcome> = BackupResult.Ok(
            BackupExportOutcome(
                fileName = "shiori-backup-2026-11-26-013000.zip",
                path = "C:/backups/shiori-backup-2026-11-26-013000.zip",
                bytes = 1536,
                counts = BackupCounts(),
            ),
        )
        /** `null` → the fake reports a successful import with the impact it was given. */
        var importResult: BackupResult<BackupImportOutcome>? = null

        val previewByMode = mutableMapOf<BackupMode, BackupResult<BackupImpactView>>()
        val exportCalls = mutableListOf<String>()
        val previewCalls = mutableListOf<Pair<String, BackupMode>>()
        val importCalls = mutableListOf<Pair<String, BackupMode>>()

        /** When set, `export` suspends on it — used to prove the rows cannot be clicked twice. */
        var exportGate: CompletableDeferred<Unit>? = null

        override suspend fun suggestedFileName(): String = "shiori-backup-2026-11-26-013000.zip"

        override suspend fun export(destinationPath: String): BackupResult<BackupExportOutcome> {
            exportCalls += destinationPath
            exportGate?.await()
            return exportResult
        }

        override suspend fun preview(
            filePath: String,
            mode: BackupMode,
        ): BackupResult<BackupImpactView> {
            previewCalls += filePath to mode
            return previewByMode[mode] ?: BackupResult.Ok(BackupImpactView(mode, emptyBackupInfo))
        }

        override suspend fun import(
            filePath: String,
            mode: BackupMode,
        ): BackupResult<BackupImportOutcome> {
            importCalls += filePath to mode
            return importResult ?: BackupResult.Ok(
                BackupImportOutcome(
                    mode = mode,
                    impact = BackupImpactView(mode, emptyBackupInfo),
                    durationMillis = 42,
                ),
            )
        }
    }

    private class FakeHost(
        var saveTarget: String? = "C:/backups/shiori-backup-2026-11-26-013000.zip",
        var openTarget: String? = "C:/backups/incoming.zip",
    ) : HostCapabilities {
        var saveTitle: String? = null
        var saveSuggestedName: String? = null
        var saveInitialPath: String? = null
        var openTitle: String? = null
        var openExtension: String? = null

        override fun openUri(uri: String) = Unit
        override fun openDirectory(path: String) = Unit
        override fun copyToClipboard(text: String) = Unit

        override fun chooseFileToSave(
            title: String,
            suggestedName: String,
            extension: String?,
            initialPath: String?,
        ): String? {
            saveTitle = title
            saveSuggestedName = suggestedName
            saveInitialPath = initialPath
            return saveTarget
        }

        override fun chooseFileToOpen(
            title: String,
            extension: String?,
            initialPath: String?,
        ): String? {
            openTitle = title
            openExtension = extension
            return openTarget
        }
    }

    private fun ComposeUiTest.setPage(
        store: BackupStore?,
        host: HostCapabilities = FakeHost(),
    ) {
        setContent {
            CompositionLocalProvider(LocalWindowSizeClass provides WindowSizeClass.EXPANDED) {
                ShioriTheme {
                    ShioriApp(
                        catalogue = DemoCatalogue(latencyMillis = 0),
                        libraryStore = DemoLibraryStore(emptyList()),
                        buildInfo = buildInfo,
                        host = host,
                        navigator = ShioriNavigator(ShioriRoute.DataAndStorage),
                        settingsStore = InMemorySettingsStore(
                            ShioriSettings(onboardingDone = true),
                        ),
                        storageUsage = usage,
                        backupStore = store,
                    )
                }
            }
        }
        waitForIdle()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_EXPORT).fetchSemanticsNodes()
                .isNotEmpty() ||
                onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_UNAVAILABLE)
                    .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun ComposeUiTest.tapExport() {
        onNodeWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_EXPORT).performScrollTo().performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.tapImport() {
        onNodeWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_IMPORT).performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.BACKUP_PREVIEW_DIALOG).fetchSemanticsNodes()
                .isNotEmpty() ||
                onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_ERROR).fetchSemanticsNodes()
                    .isNotEmpty()
        }
    }

    // --- 1. the section itself ---------------------------------------------------------

    @Test
    fun backupSectionIsRealAndStatesWhatIsIncludedAndExcluded() = runComposeUiTest {
        setPage(FakeBackupStore())

        onNodeWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_EXPORT).performScrollTo()
            .assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_IMPORT).performScrollTo()
            .assertIsDisplayed()

        // The constraints ask for both halves next to the buttons, not buried in a doc.
        val includes = onAllNodesWithText("备份包含", substring = true).fetchSemanticsNodes()
        val excludes = onAllNodesWithText("备份不包含", substring = true).fetchSemanticsNodes()
        assertTrue("the page must state what a backup contains", includes.isNotEmpty())
        assertTrue("the page must state what it does not contain", excludes.isNotEmpty())
        assertTrue(
            "extensions must be named as excluded",
            onAllNodesWithText("扩展 jar", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "downloaded images must be named as excluded",
            onAllNodesWithText("已下载的图片", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "with an engine attached the page must not show the unavailable note",
            onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_UNAVAILABLE)
                .fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun withoutAStoreThePageStatesTheGapInsteadOfFakeButtons() = runComposeUiTest {
        setPage(store = null)

        onNodeWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_UNAVAILABLE).performScrollTo()
            .assertIsDisplayed()
        assertTrue(
            onAllNodesWithText("备份引擎", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_EXPORT).fetchSemanticsNodes()
                .isEmpty(),
        )
        assertTrue(
            onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_IMPORT).fetchSemanticsNodes()
                .isEmpty(),
        )
    }

    // --- 2. export --------------------------------------------------------------------

    @Test
    fun exportWritesThroughTheHostAndReportsRealSizeAndCounts() = runComposeUiTest {
        val store = FakeBackupStore().apply {
            exportResult = BackupResult.Ok(
                BackupExportOutcome(
                    fileName = "shiori-backup-2026-11-26-013000.zip",
                    path = "C:/backups/shiori-backup-2026-11-26-013000.zip",
                    bytes = 1536,
                    counts = backupCounts,
                ),
            )
        }
        val host = FakeHost()
        setPage(store, host)

        tapExport()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_EXPORT_RESULT)
                .fetchSemanticsNodes().isNotEmpty()
        }

        // The save dialog got the timestamped name the engine suggests and the data directory.
        assertEquals("导出备份", host.saveTitle)
        assertEquals("shiori-backup-2026-11-26-013000.zip", host.saveSuggestedName)
        assertEquals("C:\\data\\Shiori", host.saveInitialPath)
        assertEquals(
            listOf("C:/backups/shiori-backup-2026-11-26-013000.zip"),
            store.exportCalls,
        )

        onNodeWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_EXPORT_RESULT).performScrollTo()
            .assertIsDisplayed()
        assertTrue(
            "the result names the file that was written",
            onAllNodesWithText("已导出 shiori-backup-2026-11-26-013000.zip", substring = true)
                .fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "the actual size must be shown",
            onAllNodesWithText(strings.bytesFreed(1536), substring = true)
                .fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "the page reports what the backup contains",
            onAllNodesWithText("2 本漫画", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            onAllNodesWithText("5 个章节", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun exportCannotBeStartedTwiceWhileItRuns() = runComposeUiTest {
        val store = FakeBackupStore().apply { exportGate = CompletableDeferred() }
        setPage(store)

        tapExport()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_BUSY).fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertEquals(1, store.exportCalls.size)
        // The row lost its click action while the export is in flight — a second click cannot start
        // a second export (and cannot be performed at all).
        onNodeWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_EXPORT).assertHasNoClickAction()
        onNodeWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_IMPORT).assertHasNoClickAction()

        store.exportGate!!.complete(Unit)
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_EXPORT_RESULT)
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, store.exportCalls.size)
    }

    @Test
    fun cancellingTheSaveDialogWritesNothing() = runComposeUiTest {
        val store = FakeBackupStore()
        val host = FakeHost(saveTarget = null)
        setPage(store, host)

        tapExport()
        waitForIdle()

        assertTrue("a cancelled dialog must not export", store.exportCalls.isEmpty())
        assertTrue(
            onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_EXPORT_RESULT)
                .fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_ERROR).fetchSemanticsNodes()
                .isEmpty(),
        )
    }

    // --- 3. import: preview -----------------------------------------------------------

    @Test
    fun importPreviewsTheImpactAndTheSourceSchemaVersionFirst() = runComposeUiTest {
        val store = FakeBackupStore().apply {
            previewByMode[BackupMode.MERGE] = BackupResult.Ok(mergeImpact(added = 1, kept = 2))
        }
        val host = FakeHost(openTarget = "C:/backups/incoming.zip")
        setPage(store, host)

        tapImport()

        onNodeWithTag(ShioriTestTags.BACKUP_PREVIEW_DIALOG).assertIsDisplayed()
        assertEquals("导入备份", host.openTitle)
        assertEquals("zip", host.openExtension)
        assertEquals(
            "the dialog must be filled from a preview of the picked file",
            listOf("C:/backups/incoming.zip" to BackupMode.MERGE),
            store.previewCalls,
        )
        assertTrue(
            "preview must not import anything",
            store.importCalls.isEmpty(),
        )
        onNodeWithTag(ShioriTestTags.BACKUP_PREVIEW_SOURCE).assertIsDisplayed()
        assertTrue(
            "the source schema version must be shown",
            onAllNodesWithText("备份格式 v1", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            onAllNodesWithText("应用 1.0.0", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        onNodeWithTag(ShioriTestTags.BACKUP_PREVIEW_MANGAS).assertIsDisplayed()
        assertTrue(
            onAllNodesWithText("将新增 1 本 / 覆盖 0 本 / 保留 2 本")
                .fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun cancellingThePreviewDialogImportsNothing() = runComposeUiTest {
        val store = FakeBackupStore()
        setPage(store, FakeHost())

        tapImport()
        onNodeWithTag(ShioriTestTags.BACKUP_PREVIEW_CANCEL).performClick()
        waitForIdle()

        assertTrue(
            onAllNodesWithTag(ShioriTestTags.BACKUP_PREVIEW_DIALOG).fetchSemanticsNodes().isEmpty(),
        )
        assertTrue("cancelling must not write anything", store.importCalls.isEmpty())
    }

    @Test
    fun cancellingTheOpenDialogNeverPreviews() = runComposeUiTest {
        val store = FakeBackupStore()
        setPage(store, FakeHost(openTarget = null))

        onNodeWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_IMPORT).performScrollTo().performClick()
        waitForIdle()

        assertTrue(store.previewCalls.isEmpty())
        assertTrue(
            onAllNodesWithTag(ShioriTestTags.BACKUP_PREVIEW_DIALOG).fetchSemanticsNodes().isEmpty(),
        )
    }

    // --- 4. import: merge -------------------------------------------------------------

    @Test
    fun mergeImportRunsDirectlyAndReportsTheResult() = runComposeUiTest {
        val store = FakeBackupStore().apply {
            importResult = BackupResult.Ok(
                BackupImportOutcome(
                    mode = BackupMode.MERGE,
                    impact = mergeImpact(added = 1),
                    durationMillis = 42,
                ),
            )
        }
        setPage(store, FakeHost())

        tapImport()
        onNodeWithTag(ShioriTestTags.BACKUP_PREVIEW_CONFIRM).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_IMPORT_RESULT)
                .fetchSemanticsNodes().isNotEmpty()
        }

        assertEquals(listOf("C:/backups/incoming.zip" to BackupMode.MERGE), store.importCalls)
        assertTrue(
            "merge must not ask for an overwrite confirmation",
            onAllNodesWithTag(ShioriTestTags.BACKUP_OVERWRITE_CONFIRM_DIALOG)
                .fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            onAllNodesWithTag(ShioriTestTags.BACKUP_PREVIEW_DIALOG).fetchSemanticsNodes().isEmpty(),
        )
        onNodeWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_IMPORT_RESULT).performScrollTo()
            .assertIsDisplayed()
        assertTrue(
            onAllNodesWithText("导入完成（合并）", substring = true).fetchSemanticsNodes()
                .isNotEmpty(),
        )
        assertTrue(
            onAllNodesWithText("新增 1 本", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    // --- 5. import: overwrite needs the second confirmation ---------------------------

    @Test
    fun overwriteImportNeedsAnExplicitSecondConfirmationThatNamesWhatIsReplaced() =
        runComposeUiTest {
            val store = FakeBackupStore().apply {
                previewByMode[BackupMode.MERGE] = BackupResult.Ok(mergeImpact(added = 1))
                previewByMode[BackupMode.OVERWRITE] =
                    BackupResult.Ok(overwriteImpact(added = 2, overwritten = 4))
                importResult = BackupResult.Ok(
                    BackupImportOutcome(
                        mode = BackupMode.OVERWRITE,
                        impact = overwriteImpact(added = 2, overwritten = 4),
                        durationMillis = 77,
                    ),
                )
            }
            setPage(store, FakeHost())

            tapImport()

            // Switching the mode recomputes the preview: the user sees what *overwrite* would do.
            onNodeWithTag(ShioriTestTags.BACKUP_PREVIEW_MODE_OVERWRITE).performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("将新增 2 本 / 覆盖 4 本 / 保留 0 本")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(
                listOf(
                    "C:/backups/incoming.zip" to BackupMode.MERGE,
                    "C:/backups/incoming.zip" to BackupMode.OVERWRITE,
                ),
                store.previewCalls,
            )

            onNodeWithTag(ShioriTestTags.BACKUP_PREVIEW_CONFIRM).performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(ShioriTestTags.BACKUP_OVERWRITE_CONFIRM_DIALOG)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            // Nothing was written yet: the second dialog is the gate.
            assertTrue(store.importCalls.isEmpty())
            assertTrue(
                "the second dialog must say the current data will be replaced",
                onAllNodesWithText("当前数据将被替换", substring = true)
                    .fetchSemanticsNodes().isNotEmpty(),
            )
            assertTrue(
                onAllNodesWithText("现有 4 本漫画、9 个章节、2 个分类会被清空", substring = true)
                    .fetchSemanticsNodes().isNotEmpty(),
            )

            // Cancelling the second dialog leaves the library untouched.
            onNodeWithTag(ShioriTestTags.BACKUP_OVERWRITE_CONFIRM_CANCEL).performClick()
            waitForIdle()
            assertTrue(store.importCalls.isEmpty())
            assertTrue(
                onAllNodesWithTag(ShioriTestTags.BACKUP_OVERWRITE_CONFIRM_DIALOG)
                    .fetchSemanticsNodes().isEmpty(),
            )

            // Second attempt, this time confirmed.
            tapImport()
            onNodeWithTag(ShioriTestTags.BACKUP_PREVIEW_MODE_OVERWRITE).performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("将新增 2 本 / 覆盖 4 本 / 保留 0 本")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag(ShioriTestTags.BACKUP_PREVIEW_CONFIRM).performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(ShioriTestTags.BACKUP_OVERWRITE_CONFIRM_ACTION)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag(ShioriTestTags.BACKUP_OVERWRITE_CONFIRM_ACTION).performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_IMPORT_RESULT)
                    .fetchSemanticsNodes().isNotEmpty()
            }

            assertEquals(
                listOf("C:/backups/incoming.zip" to BackupMode.OVERWRITE),
                store.importCalls,
            )
            assertTrue(
                onAllNodesWithText("导入完成（覆盖）", substring = true).fetchSemanticsNodes()
                    .isNotEmpty(),
            )
        }

    // --- 6. errors --------------------------------------------------------------------

    @Test
    fun schemaMismatchIsRefusedAndNamesBothVersions() = runComposeUiTest {
        val store = FakeBackupStore().apply {
            previewByMode[BackupMode.MERGE] =
                BackupResult.Failed(BackupFailure.SchemaVersion(found = 99, supported = 1))
        }
        setPage(store, FakeHost())

        tapImport()

        assertTrue(
            "a mismatched backup must not open a preview dialog",
            onAllNodesWithTag(ShioriTestTags.BACKUP_PREVIEW_DIALOG).fetchSemanticsNodes().isEmpty(),
        )
        onNodeWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_ERROR).performScrollTo()
            .assertIsDisplayed()
        assertTrue(
            onAllNodesWithText("备份来自 v99，当前为 v1", substring = true)
                .fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue("nothing may be imported", store.importCalls.isEmpty())
    }

    @Test
    fun corruptFileIsReportedWithTheEngineReason() = runComposeUiTest {
        val store = FakeBackupStore().apply {
            previewByMode[BackupMode.MERGE] =
                BackupResult.Failed(BackupFailure.Corrupt("zip 内缺少 manifest.json"))
        }
        setPage(store, FakeHost())

        tapImport()

        assertTrue(
            onAllNodesWithText("zip 内缺少 manifest.json", substring = true)
                .fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(store.importCalls.isEmpty())
    }

    @Test
    fun applyFailureStatesThatTheLibraryWasRolledBack() = runComposeUiTest {
        val store = FakeBackupStore().apply {
            importResult = BackupResult.Failed(
                BackupFailure.ApplyFailed("导入失败，数据已回滚到导入前状态：磁盘已满"),
            )
        }
        setPage(store, FakeHost())

        tapImport()
        onNodeWithTag(ShioriTestTags.BACKUP_PREVIEW_CONFIRM).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_BACKUP_ERROR).fetchSemanticsNodes()
                .isNotEmpty()
        }

        assertTrue(
            onAllNodesWithText("已回滚到导入前状态", substring = true)
                .fetchSemanticsNodes().isNotEmpty(),
        )
    }
}
