package tachiyomi.data.backup

/**
 * T25 — local backup format constants and the public value types of the backup API.
 *
 * The format is deliberately boring: a plain zip whose entries are UTF-8 JSON documents with a
 * stable, documented shape. Users can unzip it and read every field; a future app version can
 * migrate it after checking [SCHEMA_VERSION].
 *
 * What is inside (see `docs/design/BACKUP.md`):
 *
 * | entry              | content                                                     |
 * |--------------------|-------------------------------------------------------------|
 * | `manifest.json`    | `format`, `schemaVersion`, `appVersion`, counts, timestamps |
 * | `library.json`     | shelf mangas with their chapters, categories and user edits  |
 * | `categories.json`  | category names / order / flags                              |
 * | `history.json`     | reading history rows (manga + chapter identity + duration)  |
 * | `preferences.json` | `preferences.json` of the data directory, verbatim values    |
 * | `README.txt`       | a short human-readable note                                 |
 *
 * Deliberately **not** included: extension jars (large, reinstalable), downloaded images, logs,
 * derived search metadata, tracking rows. See the docs for the full list.
 *
 * ## Reading the official Komikku `.tachibk` (one-way compatibility)
 *
 * The importer also accepts an official Komikku/Tachiyomi backup — a gzip-wrapped protobuf
 * message — and maps it onto the same import pipeline. This is intentionally **one-way**:
 * Shiori reads official backups but never writes them.
 *
 *  - the migration path that matters is Android phone → desktop (PLAN §4.2), so only the read
 *    direction is needed;
 *  - the official format is an app-internal contract with no manifest/schema version, so writing
 *    it would couple Shiori's export to another app's field numbers and enum ordinals;
 *  - the JSON zip stays the only export: human-readable, versioned by [SCHEMA_VERSION], and
 *    guarded by the manifest counts.
 *
 * See `KomikkuTachibk` for the decoded message/field-number mapping (with komikku file:line
 * evidence) and for exactly which official fields are and are not carried over.
 */
object BackupFormat {

    /** Marker that tells us "this zip was produced by Shiori", checked before anything else. */
    const val FORMAT: String = "shiori-backup"

    /**
     * Marker of a backup decoded from the official Komikku `.tachibk` format.
     *
     * It is never written to disk by Shiori (exports always use [FORMAT]); it only labels the
     * synthesized manifest so `inspect`/`preview` can tell the user what kind of file this is.
     */
    const val FORMAT_KOMIKKU_TACHIBK: String = "komikku-tachibk"

    /** Formats the importer understands. Export only ever produces [FORMAT]. */
    val IMPORTABLE_FORMATS: Set<String> = setOf(FORMAT, FORMAT_KOMIKKU_TACHIBK)

    /**
     * Version of the *backup format* (not of the SQLite schema).
     *
     * Bump this whenever the meaning/shape of an entry changes. Import only accepts this exact
     * value: guessing how to map an unknown version is explicitly out of scope (T25 constraint).
     */
    const val SCHEMA_VERSION: Int = 1

    const val ENTRY_MANIFEST: String = "manifest.json"
    const val ENTRY_LIBRARY: String = "library.json"
    const val ENTRY_CATEGORIES: String = "categories.json"
    const val ENTRY_HISTORY: String = "history.json"
    const val ENTRY_PREFERENCES: String = "preferences.json"
    const val ENTRY_README: String = "README.txt"

    /** Entries that carry data. `README.txt` is informational and optional on import. */
    val REQUIRED_ENTRIES: List<String> = listOf(
        ENTRY_MANIFEST,
        ENTRY_LIBRARY,
        ENTRY_CATEGORIES,
        ENTRY_HISTORY,
        ENTRY_PREFERENCES,
    )

    /** Entries the exporter writes (adding the readme). */
    val EXPORTED_ENTRIES: List<String> = REQUIRED_ENTRIES + ENTRY_README

    /**
     * Refuse absurdly large JSON entries. A real library stays far below this; the limit exists so
     * a corrupted/hostile zip cannot exhaust the heap before validation.
     */
    const val MAX_ENTRY_BYTES: Long = 128L * 1024 * 1024

    /** Total uncompressed budget of the data entries. */
    const val MAX_TOTAL_BYTES: Long = 256L * 1024 * 1024
}

/** How an existing database is combined with a backup. */
enum class ImportMode {
    /** Keep every existing row; only add entries that are missing (never overwrite). */
    MERGE,

    /** Empty the covered tables/files first, then insert the backup as-is. */
    OVERWRITE,
}

/** Fatal, user-reportable backup problems. The message is meant to be shown in the UI as-is. */
open class BackupException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** The file is not a Shiori backup, is truncated, or contains inconsistent entries. */
class BackupFormatException(
    message: String,
    cause: Throwable? = null,
) : BackupException(message, cause)

/**
 * The backup was produced by a different backup-format version than this app understands.
 * We refuse instead of guessing (T25 constraint: "不要尝试猜").
 */
class BackupSchemaVersionException(
    val found: Int,
    val supported: Int = BackupFormat.SCHEMA_VERSION,
) : BackupException(
    "备份格式版本不受支持：文件中的 schemaVersion=$found，当前版本只支持 schemaVersion=$supported。" +
        "请使用与备份文件相匹配的 Shiori 版本打开它，或导出新的备份。",
)

/** The backup passed validation but applying it failed. The database was rolled back. */
class BackupApplyException(
    message: String,
    cause: Throwable? = null,
) : BackupException(message, cause)

/** Manifest + counts, the cheap information available without touching the database. */
data class BackupInfo(
    val format: String,
    val schemaVersion: Int,
    val appVersion: String,
    val databaseSchemaVersion: Long,
    val createdAt: Long,
    val createdAtIso: String,
    val counts: BackupCounts,
) {
    val isSupported: Boolean
        get() = schemaVersion == BackupFormat.SCHEMA_VERSION && format in BackupFormat.IMPORTABLE_FORMATS
}

/** Per-entity effect of an import, used for the pre-import confirmation dialog. */
data class EntityImpact(
    val added: Int = 0,
    val overwritten: Int = 0,
    val kept: Int = 0,
) {
    val total: Int get() = added + overwritten + kept
}

/**
 * "What would this import do?" — computed against the current database without writing anything.
 *
 * [EntityImpact.overwritten] is always 0 for [ImportMode.MERGE]; for [ImportMode.OVERWRITE] it is
 * the number of currently stored rows that will be discarded before the backup is inserted.
 */
data class BackupImportPreview(
    val mode: ImportMode,
    val backup: BackupInfo,
    val mangas: EntityImpact = EntityImpact(),
    val chapters: EntityImpact = EntityImpact(),
    val categories: EntityImpact = EntityImpact(),
    val categoryLinks: EntityImpact = EntityImpact(),
    val history: EntityImpact = EntityImpact(),
    val metadataEdits: EntityImpact = EntityImpact(),
    val preferences: EntityImpact = EntityImpact(),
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

/** Result of a successful import: the preview it executed plus how long it took. */
data class BackupImportResult(
    val mode: ImportMode,
    val backup: BackupInfo,
    val impact: BackupImportPreview,
    val durationMillis: Long,
)
