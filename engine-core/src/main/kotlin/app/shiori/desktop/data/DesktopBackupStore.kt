package app.shiori.desktop.data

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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.data.backup.BackupApplyException
import tachiyomi.data.backup.BackupException
import tachiyomi.data.backup.BackupFormat
import tachiyomi.data.backup.BackupFormatException
import tachiyomi.data.backup.BackupManager
import tachiyomi.data.backup.BackupSchemaVersionException
import tachiyomi.data.backup.ImportMode
import java.io.File

/**
 * T38 — the `:ui-shiori` [BackupStore] seam implemented over the real T25 engine.
 *
 * Port/adapter split (ADR-0001): the engine and its `java.io.File` API live here in `:desktop`,
 * the screen only sees [BackupResult] values. Everything runs on [io] so the UI thread never
 * blocks on zip or SQLite work; the engine itself already runs its database half on the
 * single-writer dispatcher.
 *
 * Why the UI module does not call `BackupManager` directly: `:ui-shiori` has no dependency on
 * `:data` and must keep it that way — the same reason `StorageUsageStore` exists.
 */
class DesktopBackupStore(
    private val manager: BackupManager,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : BackupStore {

    override suspend fun suggestedFileName(): String = withContext(io) { manager.suggestedFileName() }

    override suspend fun export(destinationPath: String): BackupResult<BackupExportOutcome> =
        withContext(io) {
            val file = File(destinationPath)
            try {
                file.parentFile?.mkdirs()
                val manifest = manager.export(file)
                BackupResult.Ok(
                    BackupExportOutcome(
                        fileName = file.name,
                        path = file.absolutePath,
                        // The engine moves a `.tmp` into place, so this is the real on-disk size.
                        bytes = file.length(),
                        counts = manifest.counts.toView(),
                    ),
                )
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                BackupResult.Failed(failureOf(t))
            }
        }

    override suspend fun preview(
        filePath: String,
        mode: BackupMode,
    ): BackupResult<BackupImpactView> = withContext(io) {
        try {
            BackupResult.Ok(manager.preview(File(filePath), mode.toImportMode()).toView())
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            BackupResult.Failed(failureOf(t))
        }
    }

    override suspend fun import(
        filePath: String,
        mode: BackupMode,
    ): BackupResult<BackupImportOutcome> = withContext(io) {
        try {
            val result = manager.import(File(filePath), mode.toImportMode())
            BackupResult.Ok(
                BackupImportOutcome(
                    mode = mode,
                    impact = result.impact.toView(),
                    durationMillis = result.durationMillis,
                ),
            )
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            // The engine restores the database transaction and both JSON stores before throwing
            // `BackupApplyException`; the UI states that instead of guessing.
            BackupResult.Failed(failureOf(t))
        }
    }
}

private fun BackupMode.toImportMode(): ImportMode = when (this) {
    BackupMode.MERGE -> ImportMode.MERGE
    BackupMode.OVERWRITE -> ImportMode.OVERWRITE
}

/** Maps the engine's typed exceptions to the UI's failure cases, keeping the user-facing text. */
private fun failureOf(t: Throwable): BackupFailure = when (t) {
    is BackupSchemaVersionException -> BackupFailure.SchemaVersion(t.found, t.supported)
    is BackupFormatException -> BackupFailure.Corrupt(t.message ?: "备份文件无法读取")
    is BackupApplyException -> BackupFailure.ApplyFailed(t.message ?: "导入失败，数据已回滚")
    is BackupException -> {
        val message = t.message ?: "备份操作失败"
        if (message.contains("正在进行中")) {
            BackupFailure.Busy(message)
        } else {
            // Export-side engine errors (e.g. "写入备份文件失败") are not format problems.
            BackupFailure.Unknown(message)
        }
    }
    else -> BackupFailure.Unknown(t.message ?: (t::class.simpleName ?: "未知错误"))
}

private fun tachiyomi.data.backup.BackupCounts.toView() = BackupCounts(
    mangas = mangas,
    chapters = chapters,
    categories = categories,
    categoryLinks = categoryLinks,
    history = history,
    metadataEdits = metadataEdits,
    preferences = preferences,
)

private fun tachiyomi.data.backup.BackupInfo.toView() = BackupInfoView(
    schemaVersion = schemaVersion,
    supportedSchemaVersion = BackupFormat.SCHEMA_VERSION,
    appVersion = appVersion,
    databaseSchemaVersion = databaseSchemaVersion,
    createdAtIso = createdAtIso,
    counts = counts.toView(),
)

private fun tachiyomi.data.backup.EntityImpact.toView() = BackupImpact(
    added = added,
    overwritten = overwritten,
    kept = kept,
)

private fun tachiyomi.data.backup.BackupImportPreview.toView() = BackupImpactView(
    mode = when (mode) {
        ImportMode.MERGE -> BackupMode.MERGE
        ImportMode.OVERWRITE -> BackupMode.OVERWRITE
    },
    backup = backup.toView(),
    mangas = mangas.toView(),
    chapters = chapters.toView(),
    categories = categories.toView(),
    categoryLinks = categoryLinks.toView(),
    history = history.toView(),
    metadataEdits = metadataEdits.toView(),
    preferences = preferences.toView(),
)
