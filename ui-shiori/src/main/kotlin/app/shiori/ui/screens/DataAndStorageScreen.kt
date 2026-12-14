package app.shiori.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.data.BackupExportOutcome
import app.shiori.ui.data.BackupFailure
import app.shiori.ui.data.BackupImpactView
import app.shiori.ui.data.BackupImportOutcome
import app.shiori.ui.data.BackupMode
import app.shiori.ui.data.BackupResult
import app.shiori.ui.data.BackupStore
import app.shiori.ui.data.StorageUsage
import app.shiori.ui.data.StorageUsageStore
import app.shiori.ui.data.UnavailableStorageUsageStore
import app.shiori.ui.platform.LocalShioriHost
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.screens.settings.SettingsNote
import app.shiori.ui.screens.settings.SettingsRow
import app.shiori.ui.screens.settings.SettingsScaffold
import app.shiori.ui.screens.settings.SettingsSection
import kotlinx.coroutines.launch
import tachiyomi.presentation.core.components.material.padding

/** T38: which backup operation currently owns the section (buttons stay disabled meanwhile). */
private enum class BackupBusy { EXPORT, READ, PREVIEW, IMPORT }

/**
 * T9: what the 导入备份 picker may select.
 *
 * A Shiori backup is a `.zip` (JSON entries) and an official Komikku `.tachibk` is also importable
 * (read-only, see `data/.../KomikkuTachibk`); export stays `.zip`-only because that is still the
 * only format Shiori writes.
 */
private val BACKUP_IMPORT_EXTENSIONS: List<String> = listOf("zip", "tachibk")

/**
 * 数据与存储 — upstream `SettingsScreen(Destination.DataAndStorage)`.
 *
 * What is real on this page:
 *  - the four directories the running process actually uses (data root / logs / downloads /
 *    cache), each openable through the host;
 *  - their measured size, computed by [StorageUsageStore] on IO (the number is walked from disk,
 *    never estimated);
 *  - **T38: 备份与恢复** — export to a zip, and import in three steps (pick file → preview impact →
 *    merge or overwrite). The engine is T25's `BackupManager`; [BackupStore] is the UI-side port and
 *    `:desktop` implements it. File dialogs are host capabilities, file IO happens in the store on
 *    an IO dispatcher — the screen never touches a `java.io.File`.
 *
 * T36: the body is a separate composable so 设置 → 数据与存储 can embed it in the right pane
 * instead of navigating to a full page.
 */
@Composable
fun DataAndStorageScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    storageStore: StorageUsageStore = UnavailableStorageUsageStore,
    backupStore: BackupStore? = null,
    onBackupImported: () -> Unit = {},
) {
    val strings = LocalShioriStrings.current
    SettingsScaffold(
        title = strings.dataAndStorageTitle,
        onBack = onBack,
        modifier = modifier,
    ) {
        DataAndStorageContent(
            storageStore = storageStore,
            backupStore = backupStore,
            onBackupImported = onBackupImported,
        )
    }
}

/** T36: the page body, embeddable in the two-pane right pane. */
@Composable
fun ColumnScope.DataAndStorageContent(
    storageStore: StorageUsageStore = UnavailableStorageUsageStore,
    /** T38: the backup engine behind a port; `null` keeps the honest "not wired" note. */
    backupStore: BackupStore? = null,
    /** T38: called after a successful import so the shell can re-read the shelf. */
    onBackupImported: () -> Unit = {},
) {
    val strings = LocalShioriStrings.current
    val host = LocalShioriHost.current

    var usage by remember { mutableStateOf<StorageUsage?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var computing by remember { mutableStateOf(true) }
    var reloadKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(storageStore, reloadKey) {
        computing = true
        failure = null
        try {
            usage = storageStore.usage()
        } catch (t: Throwable) {
            failure = t.message ?: t::class.simpleName ?: "unknown"
        } finally {
            computing = false
        }
    }

    fun bytes(value: Long): String = strings.bytesFreed(value)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ShioriTestTags.DATA_STORAGE_SCREEN),
    ) {
        SettingsSection(title = strings.dataAndStorageDirectories)
        val snapshot = usage
        SettingsRow(
            title = strings.dataDirectoryTitle,
            value = snapshot?.dataDirectory ?: strings.dataAndStorageUsageComputing.takeIf { computing },
            onClick = snapshot?.dataDirectory?.takeIf { it.isNotBlank() }?.let { path ->
                { host.openDirectory(path) }
            },
            modifier = Modifier.testTag(ShioriTestTags.SETTINGS_OPEN_DATA_DIR),
        )
        SettingsRow(
            title = strings.logDirectoryTitle,
            value = snapshot?.logDirectory ?: strings.dataAndStorageUsageComputing.takeIf { computing },
            onClick = snapshot?.logDirectory?.takeIf { it.isNotBlank() }?.let { path ->
                { host.openDirectory(path) }
            },
            modifier = Modifier.testTag(ShioriTestTags.SETTINGS_OPEN_LOG_DIR),
        )
        SettingsRow(
            title = strings.dataAndStorageDownloadDirectory,
            value = snapshot?.downloadDirectory ?: strings.dataAndStorageUsageComputing.takeIf { computing },
            onClick = snapshot?.downloadDirectory?.takeIf { it.isNotBlank() }?.let { path ->
                { host.openDirectory(path) }
            },
            modifier = Modifier.testTag(ShioriTestTags.SETTINGS_OPEN_DOWNLOAD_DIR),
        )
        SettingsRow(
            title = strings.dataAndStorageCacheDirectory,
            value = snapshot?.cacheDirectory ?: strings.dataAndStorageUsageComputing.takeIf { computing },
        )

        SettingsSection(title = strings.dataAndStorageUsage)
        when {
            computing -> SettingsNote(text = strings.dataAndStorageUsageComputing)
            failure != null -> SettingsNote(
                text = strings.dataAndStorageUsageFailed(failure!!),
            )
            snapshot == null -> SettingsNote(text = strings.dataAndStorageUsageUnavailable)
            else -> {
                SettingsRow(
                    title = strings.dataAndStorageUsageTotal,
                    value = bytes(snapshot.totalBytes),
                    modifier = Modifier.testTag(ShioriTestTags.DATA_STORAGE_TOTAL),
                )
                SettingsRow(
                    title = strings.dataAndStorageUsageDownloads,
                    value = bytes(snapshot.downloadBytes),
                    modifier = Modifier.testTag(ShioriTestTags.DATA_STORAGE_DOWNLOADS),
                )
                SettingsRow(
                    title = strings.dataAndStorageUsageCache,
                    value = bytes(snapshot.cacheBytes),
                    modifier = Modifier.testTag(ShioriTestTags.DATA_STORAGE_CACHE),
                )
                SettingsRow(
                    title = strings.dataAndStorageUsageLogs,
                    value = bytes(snapshot.logBytes),
                    modifier = Modifier.testTag(ShioriTestTags.DATA_STORAGE_LOGS),
                )
                SettingsNote(text = strings.dataAndStorageUsageHint)
            }
        }
        SettingsRow(
            title = strings.dataAndStorageRecalculate,
            onClick = { reloadKey += 1 },
            modifier = Modifier.testTag(ShioriTestTags.DATA_STORAGE_RECALCULATE),
        )

        SettingsSection(title = strings.dataAndStorageBackup)
        BackupSection(
            backupStore = backupStore,
            initialDirectory = snapshot?.dataDirectory,
            onImported = {
                // A successful import replaced library rows: re-walk the disk usage and let the
                // shell re-read the shelf, so the page does not show pre-import numbers.
                reloadKey += 1
                onBackupImported()
            },
        )
    }
}

/**
 * T38 — 备份与恢复.
 *
 * Real behaviour only:
 *  - 导出: host save dialog → store writes on IO → the row reports the *actual* file size and the
 *    counts the manifest recorded;
 *  - 导入: host open dialog → `preview(MERGE)` → the preview dialog shows the source schema
 *    version and "将新增 N 本 / 覆盖 M 本 / 保留 K 本"; switching the mode recomputes the preview
 *    (MERGE overwrites nothing, OVERWRITE reports what it would discard); confirming OVERWRITE
 *    opens a second dialog that says 当前数据将被替换 before anything is written;
 *  - failures are shown in place (`DATA_STORAGE_BACKUP_ERROR`) and nothing is imported: a schema
 *    mismatch names both versions, a corrupt file names the reason, an apply failure states that
 *    the library was rolled back.
 *
 * While an operation runs the two rows lose their click action, so the export/import cannot be
 * started twice.
 */
@Composable
private fun BackupSection(
    backupStore: BackupStore?,
    initialDirectory: String?,
    onImported: () -> Unit,
) {
    val strings = LocalShioriStrings.current
    val host = LocalShioriHost.current
    val scope = rememberCoroutineScope()

    var busy by remember { mutableStateOf<BackupBusy?>(null) }
    var error by remember { mutableStateOf<BackupFailure?>(null) }
    var exportResult by remember { mutableStateOf<BackupExportOutcome?>(null) }
    var importResult by remember { mutableStateOf<BackupImportOutcome?>(null) }
    var preview by remember { mutableStateOf<BackupPreviewState?>(null) }

    if (backupStore == null) {
        SettingsRow(
            title = strings.backupUnavailableTitle,
            summary = strings.backupUnavailableNote,
            modifier = Modifier.testTag(ShioriTestTags.DATA_STORAGE_BACKUP_UNAVAILABLE),
        )
        SettingsNote(text = strings.backupIncludesNote)
        SettingsNote(text = strings.backupExcludesNote)
        return
    }
    val store = backupStore

    /** Non-null while the 覆盖二次确认 dialog is open; the preview dialog is closed meanwhile. */
    var overwritePrompt by remember { mutableStateOf<BackupPreviewState?>(null) }

    val idle = busy == null

    fun startExport() {
        scope.launch {
            busy = BackupBusy.EXPORT
            error = null
            try {
                // Name first: the dialog is prefilled with the engine's timestamped suggestion.
                val suggested = store.suggestedFileName()
                val target = host.chooseFileToSave(
                    title = strings.backupExportTitle,
                    suggestedName = suggested,
                    extension = "zip",
                    initialPath = initialDirectory,
                )
                // Cancel: nothing was written, nothing to report.
                if (target == null) return@launch
                when (val result = store.export(target)) {
                    is BackupResult.Ok -> exportResult = result.value
                    is BackupResult.Failed -> error = result.failure
                }
            } finally {
                busy = null
            }
        }
    }

    fun startImportPick() {
        scope.launch {
            busy = BackupBusy.READ
            error = null
            try {
                // T9: the import dialog must accept both a Shiori `.zip` and an official Komikku
                // `.tachibk`. Hosts with a multi-extension picker get the typed list; the
                // legacy single-extension seam (NoOp/fakes/previews) keeps its old `zip` filter.
                val picked = when (val picker = host) {
                    is MultiExtensionFilePicker -> picker.chooseFileToOpen(
                        title = strings.backupImportTitle,
                        extensions = BACKUP_IMPORT_EXTENSIONS,
                        initialPath = initialDirectory,
                    )

                    else -> picker.chooseFileToOpen(
                        title = strings.backupImportTitle,
                        extension = "zip",
                        initialPath = initialDirectory,
                    )
                } ?: return@launch
                busy = BackupBusy.PREVIEW
                when (val result = store.preview(picked, BackupMode.MERGE)) {
                    is BackupResult.Ok -> preview = BackupPreviewState(
                        path = picked,
                        fileName = picked.substringAfterLast('/').substringAfterLast('\\'),
                        mode = BackupMode.MERGE,
                        impact = result.value,
                    )
                    is BackupResult.Failed -> error = result.failure
                }
            } finally {
                busy = null
            }
        }
    }

    fun selectMode(mode: BackupMode) {
        val current = preview ?: return
        if (current.mode == mode || current.loading) return
        preview = current.copy(mode = mode, loading = true)
        scope.launch {
            when (val result = store.preview(current.path, mode)) {
                is BackupResult.Ok -> preview = current.copy(
                    mode = mode,
                    impact = result.value,
                    loading = false,
                )
                is BackupResult.Failed -> {
                    preview = null
                    error = result.failure
                }
            }
        }
    }

    fun beginImport(state: BackupPreviewState) {
        // Overwrite always goes through the explicit second confirmation.
        if (state.mode == BackupMode.OVERWRITE) {
            overwritePrompt = state
            preview = null
            return
        }
        preview = null
        scope.launch {
            busy = BackupBusy.IMPORT
            error = null
            try {
                when (val result = store.import(state.path, state.mode)) {
                    is BackupResult.Ok -> {
                        importResult = result.value
                        onImported()
                    }
                    is BackupResult.Failed -> error = result.failure
                }
            } finally {
                busy = null
            }
        }
    }

    fun confirmOverwrite(state: BackupPreviewState) {
        overwritePrompt = null
        preview = null
        scope.launch {
            busy = BackupBusy.IMPORT
            error = null
            try {
                when (val result = store.import(state.path, BackupMode.OVERWRITE)) {
                    is BackupResult.Ok -> {
                        importResult = result.value
                        onImported()
                    }
                    is BackupResult.Failed -> error = result.failure
                }
            } finally {
                busy = null
            }
        }
    }

    SettingsRow(
        title = strings.backupExportTitle,
        summary = strings.backupExportSummary,
        onClick = if (idle) ::startExport else null,
        modifier = Modifier.testTag(ShioriTestTags.DATA_STORAGE_BACKUP_EXPORT),
    )
    SettingsNote(
        text = strings.backupIncludesNote,
        modifier = Modifier.testTag(ShioriTestTags.DATA_STORAGE_BACKUP_INCLUDES),
    )
    SettingsNote(
        text = strings.backupExcludesNote,
        modifier = Modifier.testTag(ShioriTestTags.DATA_STORAGE_BACKUP_EXCLUDES),
    )
    SettingsRow(
        title = strings.backupImportTitle,
        summary = strings.backupImportSummary,
        onClick = if (idle) ::startImportPick else null,
        modifier = Modifier.testTag(ShioriTestTags.DATA_STORAGE_BACKUP_IMPORT),
    )
    SettingsNote(text = strings.backupPlaintextNote)

    busy?.let { operation ->
        val text = when (operation) {
            BackupBusy.EXPORT -> strings.backupBusyExporting
            BackupBusy.READ -> strings.backupBusyReading
            BackupBusy.PREVIEW -> strings.backupBusyPreviewing
            BackupBusy.IMPORT -> strings.backupBusyImporting
        }
        SettingsNote(
            text = text,
            modifier = Modifier.testTag(ShioriTestTags.DATA_STORAGE_BACKUP_BUSY),
        )
    }

    error?.let { failure ->
        Text(
            text = failure.message(strings),
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = MaterialTheme.padding.medium,
                    vertical = MaterialTheme.padding.extraSmall,
                )
                .testTag(ShioriTestTags.DATA_STORAGE_BACKUP_ERROR),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }

    exportResult?.let { outcome ->
        SettingsRow(
            title = strings.backupExportDoneTitle(outcome.fileName),
            summary = strings.backupExportDoneDetail(
                strings.bytesFreed(outcome.bytes),
                strings.backupCountsSummary(outcome.counts),
            ),
            modifier = Modifier.testTag(ShioriTestTags.DATA_STORAGE_BACKUP_EXPORT_RESULT),
        )
    }

    importResult?.let { outcome ->
        SettingsRow(
            title = strings.backupImportDoneTitle(strings.backupModeLabel(outcome.mode)),
            summary = strings.backupImportDoneDetail(
                impactLine(outcome.impact, strings),
                outcome.durationMillis,
            ),
            modifier = Modifier.testTag(ShioriTestTags.DATA_STORAGE_BACKUP_IMPORT_RESULT),
        )
    }

    preview?.let { state ->
        BackupPreviewDialog(
            state = state,
            onSelectMode = ::selectMode,
            onConfirm = { beginImport(state) },
            onDismiss = { preview = null },
        )
    }

    overwritePrompt?.let { state ->
        BackupOverwriteConfirmDialog(
            impact = state.impact,
            onConfirm = { confirmOverwrite(state) },
            onDismiss = { overwritePrompt = null },
        )
    }
}

/** The "新增 N 本 / 覆盖 M 本 / 保留 K 本" sentence for a completed import. */
private fun impactLine(
    impact: BackupImpactView,
    strings: app.shiori.ui.platform.ShioriStrings,
): String = strings.backupPreviewMangas(impact.mangas)

/** Renders the message of a backup failure; schema mismatch names both versions. */
private fun BackupFailure.message(strings: app.shiori.ui.platform.ShioriStrings): String = when (this) {
    is BackupFailure.SchemaVersion -> strings.backupErrorSchemaVersion(found, supported)
    is BackupFailure.Corrupt -> strings.backupErrorCorrupt(detail)
    is BackupFailure.ApplyFailed -> strings.backupErrorApply(detail)
    is BackupFailure.Busy -> strings.backupErrorBusy(detail)
    is BackupFailure.Unknown -> strings.backupErrorUnknown(detail)
}
