package tachiyomi.data.backup

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * On-disk JSON models of the T25 backup format. Field names are lowerCamelCase on purpose so the
 * files stay readable; every field has a default where "absent" is meaningful, so an older file
 * keeps loading after additive changes (the `schemaVersion` still guards semantic changes).
 */

/** `manifest.json` — identity and integrity metadata of the backup. */
@Serializable
data class BackupManifest(
    val format: String = BackupFormat.FORMAT,
    val schemaVersion: Int = BackupFormat.SCHEMA_VERSION,
    val appVersion: String,
    val databaseSchemaVersion: Long,
    val createdAt: Long,
    val createdAtIso: String,
    val counts: BackupCounts = BackupCounts(),
)

/** Counts written by the exporter and verified by the importer (truncation guard). */
@Serializable
data class BackupCounts(
    val mangas: Int = 0,
    val chapters: Int = 0,
    val categories: Int = 0,
    val categoryLinks: Int = 0,
    val history: Int = 0,
    val metadataEdits: Int = 0,
    val preferences: Int = 0,
)

/** `library.json`. */
@Serializable
data class BackupLibrary(
    val mangas: List<BackupManga> = emptyList(),
)

/**
 * One shelf (or history-referenced) manga, with everything needed to restore it in one place.
 *
 * Identity is `(source, url)` — never a local row id — so the zip imports cleanly into a data
 * directory whose numeric ids differ (T25 constraint: "不同数据目录下导入").
 */
@Serializable
data class BackupManga(
    val source: Long,
    val url: String,
    val title: String,
    val artist: String? = null,
    val author: String? = null,
    val description: String? = null,
    val genre: List<String> = emptyList(),
    val status: Long = 0,
    val thumbnailUrl: String? = null,
    val favorite: Boolean = false,
    val lastUpdate: Long? = null,
    val nextUpdate: Long? = null,
    val initialized: Boolean = true,
    val viewer: Long = 0,
    val chapterFlags: Long = 0,
    val coverLastModified: Long = 0,
    val dateAdded: Long = 0,
    /** `UpdateStrategy` enum name (`ALWAYS_UPDATE` / `ONLY_FETCH_ONCE`) — readable and stable. */
    val updateStrategy: String = "ALWAYS_UPDATE",
    val calculateInterval: Long = 0,
    val filteredScanlators: String? = null,
    val notes: String = "",
    val memo: JsonObject = JsonObject(emptyMap()),
    /** Category names this manga belongs to. */
    val categories: List<String> = emptyList(),
    val chapters: List<BackupChapter> = emptyList(),
    /** User-edited metadata override (edits.json); never overwrites the source-owned values. */
    val edit: BackupMetadataEdit? = null,
)

/** One chapter, including the reading progress the app stores on the chapter row. */
@Serializable
data class BackupChapter(
    val url: String,
    val name: String,
    val scanlator: String? = null,
    val read: Boolean = false,
    val bookmark: Boolean = false,
    val lastPageRead: Long = 0,
    val chapterNumber: Double = 0.0,
    val sourceOrder: Long = 0,
    val dateFetch: Long = 0,
    val dateUpload: Long = 0,
    val memo: JsonObject = JsonObject(emptyMap()),
)

/** `categories.json` — user categories only; the built-in system category is not user data. */
@Serializable
data class BackupCategory(
    val name: String,
    val order: Long = 0,
    val flags: Long = 0,
    val hidden: Long = 0,
)

/** User metadata override (the desktop equivalent of upstream `edits.json`). */
@Serializable
data class BackupMetadataEdit(
    val title: String? = null,
    val author: String? = null,
    val artist: String? = null,
    val thumbnailUrl: String? = null,
    val description: String? = null,
    val genre: List<String>? = null,
    val status: Long? = null,
)

/**
 * `history.json` — a history row addressed by manga/chapter identity (no local ids).
 * `lastRead` is epoch millis; history rows the user cleared (`last_read = 0`) are not exported.
 */
@Serializable
data class BackupHistory(
    val mangaSource: Long,
    val mangaUrl: String,
    val chapterUrl: String,
    val lastRead: Long,
    val timeRead: Long = 0,
)

/** `preferences.json` — values of `config/preferences.json`, one object. */
@Serializable
data class BackupPreferences(
    val preferences: Map<String, JsonElement> = emptyMap(),
)

/**
 * Shared JSON configuration: pretty-printed so the user can read it, defaults encoded so the file
 * documents its own meaning, unknown keys tolerated so a hand-edited/additive file still loads.
 */
internal val BackupJson: Json = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
    encodeDefaults = true
    ignoreUnknownKeys = true
    explicitNulls = false
}
