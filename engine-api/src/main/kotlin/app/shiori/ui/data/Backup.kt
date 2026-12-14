package app.shiori.ui.data

/**
 * T38 — 备份与恢复 UI seam.
 *
 * The engine (`tachiyomi.data.backup.BackupManager`, T25) lives in `:data`. `:ui-shiori` must not
 * depend on `:data`/`:domain` (ADR-0001: the UI layer only knows its own seams), so this file
 * restates the small subset of the backup API the settings page needs — the same "port + adapter"
 * shape as [StorageUsageStore]. `:desktop` implements [BackupStore] over the real engine.
 *
 * Nothing here touches the filesystem: choosing a file is the host's job
 * ([app.shiori.ui.platform.HostCapabilities]), and reading/writing it happens inside the store on
 * an IO dispatcher. The screen only ever receives values, which is what keeps file IO off the UI
 * thread and lets UI tests run without a disk.
 *
 * Import is deliberately three steps, mirroring the engine's contract:
 *  1. pick a file ([app.shiori.ui.platform.HostCapabilities.chooseFileToOpen]);
 *  2. [BackupStore.preview] — what the import would do, without writing anything;
 *  3. confirm a [BackupMode] (OVERWRITE needs a second, explicit confirmation) then [BackupStore.import].
 */

/** How an existing library is combined with a backup — mirrors `tachiyomi.data.backup.ImportMode`. */
enum class BackupMode {
    /** 合并: keep every existing row, only add what is missing (never overwrite). */
    MERGE,

    /** 覆盖: empty the covered tables/files first, then insert the backup as-is. */
    OVERWRITE,
}

/** Manifest counts: what the backup file itself contains (not what an import would change). */
data class BackupCounts(
    val mangas: Int = 0,
    val chapters: Int = 0,
    val categories: Int = 0,
    val categoryLinks: Int = 0,
    val history: Int = 0,
    val metadataEdits: Int = 0,
    val preferences: Int = 0,
) {
    val total: Int
        get() = mangas + chapters + categories + categoryLinks + history + metadataEdits + preferences
}

/** Identity of a backup file, read and validated without touching the database. */
data class BackupInfoView(
    val schemaVersion: Int,
    val supportedSchemaVersion: Int,
    val appVersion: String,
    val databaseSchemaVersion: Long,
    /** ISO-8601 instant written by the exporter, shown as-is (no local-time guessing). */
    val createdAtIso: String,
    val counts: BackupCounts,
) {
    val isSupported: Boolean get() = schemaVersion == supportedSchemaVersion
}

/** Per-entity effect of an import; `overwritten` is always 0 for [BackupMode.MERGE]. */
data class BackupImpact(
    val added: Int = 0,
    val overwritten: Int = 0,
    val kept: Int = 0,
) {
    val total: Int get() = added + overwritten + kept
}

/** `preview()` result: what an import of this file, in this mode, would do. */
data class BackupImpactView(
    val mode: BackupMode,
    val backup: BackupInfoView,
    val mangas: BackupImpact = BackupImpact(),
    val chapters: BackupImpact = BackupImpact(),
    val categories: BackupImpact = BackupImpact(),
    val categoryLinks: BackupImpact = BackupImpact(),
    val history: BackupImpact = BackupImpact(),
    val metadataEdits: BackupImpact = BackupImpact(),
    val preferences: BackupImpact = BackupImpact(),
) {
    val totalAdded: Int
        get() = mangas.added + chapters.added + categories.added + categoryLinks.added +
            history.added + metadataEdits.added + preferences.added

    val totalOverwritten: Int
        get() = mangas.overwritten + chapters.overwritten + categories.overwritten +
            categoryLinks.overwritten + history.overwritten + metadataEdits.overwritten +
            preferences.overwritten

    val totalKept: Int
        get() = mangas.kept + chapters.kept + categories.kept + categoryLinks.kept +
            history.kept + metadataEdits.kept + preferences.kept
}

/** What an export actually produced: the real file on disk after the atomic move. */
data class BackupExportOutcome(
    val fileName: String,
    /** Absolute path of the written zip, for display only (the UI must not open it). */
    val path: String,
    /** Actual size on disk after the export finished. */
    val bytes: Long,
    val counts: BackupCounts,
)

/** What an import actually did; [impact] is the plan the engine executed and verified. */
data class BackupImportOutcome(
    val mode: BackupMode,
    val impact: BackupImpactView,
    val durationMillis: Long,
)

/**
 * User-reportable backup failures.
 *
 * The engine throws typed exceptions with user-facing Chinese messages; the desktop adapter maps
 * them to these cases so the screen can compose its own wording (and so the schema mismatch can
 * name both versions). Unknown causes keep their message instead of being swallowed.
 */
sealed interface BackupFailure {
    /** `schemaVersion` mismatch: refused, never guessed. */
    data class SchemaVersion(val found: Int, val supported: Int) : BackupFailure

    /** Not a Shiori backup / missing entries / bad JSON / count mismatch / unreadable file. */
    data class Corrupt(val detail: String) : BackupFailure

    /** Validated but applying failed; the engine already rolled back. */
    data class ApplyFailed(val detail: String) : BackupFailure

    /** Another backup/restore task is already running in this process. */
    data class Busy(val detail: String) : BackupFailure

    data class Unknown(val detail: String) : BackupFailure
}

/** A suspend call that either produced a value or failed with a [BackupFailure]. */
sealed interface BackupResult<out T> {
    data class Ok<T>(val value: T) : BackupResult<T>

    data class Failed(val failure: BackupFailure) : BackupResult<Nothing>
}

/**
 * The backup capability the settings page drives. Implemented in `:desktop` over `BackupManager`;
 * every method is `suspend` and must move file/database work off the UI thread.
 */
interface BackupStore {
    /** Default file name for the save dialog, e.g. `shiori-backup-2026-11-26-133455.zip`. */
    suspend fun suggestedFileName(): String

    /** Writes a backup to [destinationPath] (the path the host's save dialog returned). */
    suspend fun export(destinationPath: String): BackupResult<BackupExportOutcome>

    /** Reads a backup and reports what importing it in [mode] would change — writes nothing. */
    suspend fun preview(filePath: String, mode: BackupMode): BackupResult<BackupImpactView>

    /** Applies a backup. On failure the engine rolls the library back to the pre-import state. */
    suspend fun import(filePath: String, mode: BackupMode): BackupResult<BackupImportOutcome>
}

/**
 * Preview/test default: no engine attached. The page then states that backup is unavailable
 * instead of drawing buttons that cannot work (the T35 rule for every gap).
 */
object UnavailableBackupStore : BackupStore {
    override suspend fun suggestedFileName(): String = "shiori-backup.zip"

    override suspend fun export(destinationPath: String): BackupResult<BackupExportOutcome> =
        BackupResult.Failed(BackupFailure.Unknown("备份引擎未接入"))

    override suspend fun preview(filePath: String, mode: BackupMode): BackupResult<BackupImpactView> =
        BackupResult.Failed(BackupFailure.Unknown("备份引擎未接入"))

    override suspend fun import(filePath: String, mode: BackupMode): BackupResult<BackupImportOutcome> =
        BackupResult.Failed(BackupFailure.Unknown("备份引擎未接入"))
}
