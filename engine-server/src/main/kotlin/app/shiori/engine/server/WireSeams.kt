package app.shiori.engine.server

import app.shiori.ui.data.BackupCounts
import app.shiori.ui.data.BackupExportOutcome
import app.shiori.ui.data.BackupImpact
import app.shiori.ui.data.BackupImpactView
import app.shiori.ui.data.BackupImportOutcome
import app.shiori.ui.data.BackupInfoView
import app.shiori.ui.data.ExtensionInstallUiResult
import app.shiori.ui.data.ExtensionPreferenceItem
import app.shiori.ui.data.ExtensionSettingsUi
import app.shiori.ui.data.ExtensionSettingsUpdateUi
import app.shiori.ui.data.ExtensionUninstallUiResult
import app.shiori.ui.data.InstalledExtensionUi
import app.shiori.ui.data.StorageUsage
import app.shiori.ui.model.HistoryEntry
import app.shiori.ui.model.LibraryUpdateFailure
import app.shiori.ui.model.LibraryUpdateOutcome
import app.shiori.ui.model.ShioriCategory
import app.shiori.ui.model.SortTag
import app.shiori.ui.model.StatisticsSummary
import app.shiori.ui.model.UpdateEntry
import app.shiori.ui.settings.ShioriSettings
import kotlinx.serialization.Serializable

/*
 * T57 wire DTOs: the seams that live outside the reading loop — history, updates, categories,
 * sort tags, statistics, settings, storage usage, backup and extension management.
 *
 * Same rules as `WireModels.kt` (T53):
 *  - `:engine-api` types stay annotation-free; the transport owns the JSON shape;
 *  - enums are `enum.name` or the documented upstream key, never localized labels;
 *  - every field the client can branch on is explicit (`encodeDefaults = true`).
 *
 * Split from `WireModels.kt` on purpose: that file is the reading loop (browse/search/detail/
 * reader/library) and stays reviewable at ~500 lines; this one is the management surface.
 */

// --- history -------------------------------------------------------------------------------

/**
 * One row of `GET /api/history`. Mirrors [HistoryEntry] one-to-one; [coverPath] is the same
 * engine-relative `/img/cover?…` path every other list uses (append `&token=`), so the history
 * screen does not have to re-derive it from `thumbnailUrl`.
 *
 * [id] is the `history._id` the delete endpoints take; [mangaId] is the database row id (useful
 * for the category-membership endpoints), and [sourceId]+[mangaUrl] open the detail screen.
 */
@Serializable
data class WireHistoryEntry(
    val id: Long,
    val mangaId: Long,
    val sourceId: String,
    val mangaUrl: String,
    val title: String,
    val chapterName: String,
    /** Epoch millis of the last read (0 = unknown). */
    val readAt: Long,
    val thumbnailUrl: String? = null,
    val coverSeed: Int = 0,
    val read: Boolean = false,
    /** 0-based page stored on the chapter row (0 = page 1 or never moved). */
    val lastPageRead: Long = 0,
    val coverPath: String? = null,
)

@Serializable
data class WireHistoryResponse(
    val entries: List<WireHistoryEntry>,
    val page: Int,
    /** Entries in **this** response (T57 local pagination, see §2 of T57-engine-rest.md). */
    val pageSize: Int,
    /** Rows before the page window; lets the screen render "共 N 条" without guessing. */
    val total: Int,
    val hasNextPage: Boolean,
    val truncated: Boolean = false,
)

/** Result of `DELETE /api/history/{id}`. [remaining] is a read-back count, not `total - 1`. */
@Serializable
data class WireDeleteHistoryResponse(
    val deleted: Boolean,
    val id: Long,
    val remaining: Int,
)

/** Result of `DELETE /api/history` (clear all). */
@Serializable
data class WireClearHistoryResponse(
    val cleared: Boolean,
    val removed: Int,
    val remaining: Int,
)

// --- updates -------------------------------------------------------------------------------

/** One shelf row of `GET /api/updates`; mirrors [UpdateEntry]. */
@Serializable
data class WireUpdateEntry(
    val mangaId: Long,
    val sourceId: String,
    val mangaUrl: String,
    val title: String,
    /** Newest chapter timestamp (epoch millis); the store already filters `0` out. */
    val latestUpload: Long,
    val unreadCount: Int,
    val chapterCount: Int,
    val lastReadAt: Long = 0,
    val thumbnailUrl: String? = null,
    val coverSeed: Int = 0,
    val coverPath: String? = null,
)

@Serializable
data class WireUpdatesResponse(
    val entries: List<WireUpdateEntry>,
    val page: Int,
    val pageSize: Int,
    val total: Int,
    val hasNextPage: Boolean,
    val truncated: Boolean = false,
)

/**
 * Result of `POST /api/updates/check` — totals only (T11 contract): a partial failure must not
 * look like a clean success, so [failed]/[skipped] are always present.
 */
@Serializable
data class WireUpdateCheckResponse(
    val mangaChecked: Int,
    val mangaUpdated: Int,
    val newChapters: Int,
    val updatedChapters: Int,
    val failed: Int,
    val skipped: Int,
    val durationMillis: Long,
    val hasFailures: Boolean,
    /** Up to three `标题：原因` lines for the result snackbar; the list is `GET /api/updates/errors`. */
    val failureSummaries: List<String> = emptyList(),
)

/** One row of 更新失败列表; mirrors [LibraryUpdateFailure]. */
@Serializable
data class WireUpdateFailure(
    val errorId: Long,
    val mangaId: Long,
    val mangaTitle: String,
    val mangaUrl: String? = null,
    val sourceId: String,
    val sourceName: String,
    /** `SOURCE_UNAVAILABLE` / `NETWORK` / `MANGA_GONE` / `UNKNOWN` (enum name). */
    val reason: String,
    /** Stored message, including the `原因：` prefix (what the database holds). */
    val message: String,
    /** [message] without the reason prefix (what the row's detail line shows). */
    val detail: String,
    /** `library_update_error.last_update` is stored in seconds; this is epoch millis. */
    val lastUpdate: Long,
    val thumbnailUrl: String? = null,
    val coverSeed: Int = 0,
    val coverPath: String? = null,
)

@Serializable
data class WireUpdateErrorsResponse(
    val errors: List<WireUpdateFailure>,
    val page: Int,
    val pageSize: Int,
    val total: Int,
    val hasNextPage: Boolean,
    val truncated: Boolean = false,
)

@Serializable
data class WireDeleteUpdateErrorResponse(
    val deleted: Boolean,
    val errorId: Long,
    val remaining: Int,
)

@Serializable
data class WireClearUpdateErrorsResponse(
    val cleared: Boolean,
    val removed: Int,
    val remaining: Int,
)

// --- categories ----------------------------------------------------------------------------

/** One row of `GET /api/categories`; mirrors [ShioriCategory]. */
@Serializable
data class WireCategory(
    val id: Long,
    val name: String,
    val order: Long,
    /** `true` for row `0` — 默认分类: always first, cannot be renamed or deleted. */
    val isSystem: Boolean,
    val hidden: Boolean = false,
    val mangaCount: Int = 0,
)

@Serializable
data class WireCategoriesResponse(
    val categories: List<WireCategory>,
    val total: Int,
)

@Serializable
data class WireCategoryCreateRequest(val name: String = "")

@Serializable
data class WireCategoryCreateResponse(
    val created: Boolean,
    val category: WireCategory,
)

@Serializable
data class WireCategoryRenameRequest(val name: String = "")

@Serializable
data class WireCategoryRenameResponse(
    val renamed: Boolean,
    val category: WireCategory,
)

@Serializable
data class WireCategoryDeleteResponse(
    val deleted: Boolean,
    val id: Long,
    /** Echoes the request: `true` also removed those mangas from the shelf. */
    val deleteManga: Boolean,
)

/** `GET /api/library/{key}/categories` — one shelf manga's current category set. */
@Serializable
data class WireLibraryCategoriesResponse(
    val key: String,
    val mangaId: Long,
    val categoryIds: List<Long>,
)

/**
 * Body of `POST /api/library/{key}/categories`.
 *
 * [mode] is `replace` (default, upstream `setMangaCategories`), `add` or `remove`; the three
 * match the three `CategoryStore` mutations so the screen never has to compute set differences
 * from a stale snapshot.
 */
@Serializable
data class WireLibraryCategoriesUpdateRequest(
    val categoryIds: List<Long> = emptyList(),
    val mode: String = "replace",
)

@Serializable
data class WireLibraryCategoriesUpdateResponse(
    val key: String,
    val mangaId: Long,
    val mode: String,
    val categoryIds: List<Long>,
)

// --- sort tags -----------------------------------------------------------------------------

/** One user-defined shelf sort tag; mirrors `SortTag` (`index` is the sort order). */
@Serializable
data class WireSortTag(
    val name: String,
    val index: Int,
)

@Serializable
data class WireSortTagsResponse(
    val tags: List<WireSortTag>,
    val total: Int,
)

@Serializable
data class WireSortTagCreateRequest(val name: String = "")

@Serializable
data class WireSortTagCreateResponse(
    val created: Boolean,
    val tag: WireSortTag,
)

@Serializable
data class WireSortTagDeleteResponse(
    val deleted: Boolean,
    val name: String,
)

/** Body of `PATCH /api/sort-tags/{name}`: move one position (up = towards index 0). */
@Serializable
data class WireSortTagMoveRequest(val up: Boolean = true)

@Serializable
data class WireSortTagMoveResponse(
    val moved: Boolean,
    val name: String,
    val tags: List<WireSortTag>,
)

// --- statistics ----------------------------------------------------------------------------

@Serializable
data class WireStatisticsSourceSlice(
    val sourceId: String,
    val sourceName: String? = null,
    val mangaCount: Int,
)

@Serializable
data class WireStatisticsCategorySlice(
    val categoryId: Long,
    val categoryName: String,
    val mangaCount: Int,
)

/** `GET /api/statistics`; every number is the repository aggregate, not a recount. */
@Serializable
data class WireStatisticsResponse(
    val libraryMangaCount: Int,
    val chapterCount: Int,
    val readChapterCount: Int,
    val unreadChapterCount: Int,
    val bookmarkedChapterCount: Int,
    val historyEntryCount: Int,
    val readDurationMillis: Long,
    val isEmpty: Boolean,
    val bySource: List<WireStatisticsSourceSlice> = emptyList(),
    val byCategory: List<WireStatisticsCategorySlice> = emptyList(),
)

// --- settings ------------------------------------------------------------------------------

/** The persisted library sort (`LibrarySort`): upstream's type key plus the direction. */
@Serializable
data class WireLibrarySort(
    /** Upstream keys: `ALPHABETICAL` / `LAST_MANGA_UPDATE` / `DATE_ADDED` / `UNREAD_COUNT` / `TOTAL_CHAPTERS` / `TRACKER_MEAN`. */
    val type: String = "ALPHABETICAL",
    val ascending: Boolean = true,
)

/**
 * One complete settings snapshot; field names are camelCase mirrors of `ShioriSettings`.
 * Enum-valued fields use the **same keys the preferences file stores** (`themeMode: "system"`,
 * `readerMode: "single"`, `libraryDisplayMode: "COMPACT_GRID"`, …), so the frontend and the
 * Compose app agree on the stored vocabulary.
 */
@Serializable
data class WireSettings(
    val themeMode: String,
    val themePreset: String,
    /** ARGB. */
    val customThemeSeed: Long,
    val amoledDark: Boolean,
    val panoramaCovers: Boolean,
    val readerMode: String,
    /** T79: 页面布局 — `single` / `double` / `automatic` (upstream `page_layout`). */
    val readerPageLayout: String,
    /** T79: 双页切分 — a two-page spread scan is shown one half at a time. */
    val readerDualPageSplit: Boolean,
    /** T79: 双页切分反向 — swaps the halves; only meaningful while [readerDualPageSplit] is on. */
    val readerDualPageInvert: Boolean,
    /** T80: 图像缩放 — `fit_screen` / `stretch` / `fit_width` / `fit_height` / `original_size`. */
    val readerImageScale: String,
    /** T81: 阅读器主题 — `white` / `black` / `gray` / `automatic`（上游 `pref_reader_theme_key`）。 */
    val readerTheme: String,
    /** T81: 显示页码 — 阅读区右下角的「第 N / M 页」。 */
    val readerShowPageNumber: Boolean,
    /** T82: 裁剪白边 — 翻页模式先裁掉统一的浅色边框再适配（上游 `crop_borders`）。 */
    val readerCropBorders: Boolean,
    /** T83: 灰度 — 阅读页图去色（上游 `pref_grayscale`）。 */
    val readerGrayscale: Boolean,
    /** T83: 反色 — 阅读页图反色，可与灰度叠加（上游 `pref_inverted_colors`）。 */
    val readerInvertedColors: Boolean,
    /** T84: 自定义颜色滤镜 — 开关 / ARGB 颜色 / 混合模式（上游 `pref_color_filter_key` 等）。 */
    val readerColorFilter: Boolean,
    val readerColorFilterValue: Long,
    val readerColorFilterMode: String,
    /** T86: 长条图像缩放 — it / 4_3 / 3_2 / 16_9 / 20_9（上游 pref_webtoon_scale_type_key）。 */
    val readerWebtoonScale: String,
    val readerMaxZoom: Float,
    val tapZoneMode: String,
    val libraryColumns: Int,
    val libraryDisplayMode: String,
    val librarySort: WireLibrarySort,
    val libraryDownloadBadge: Boolean,
    val libraryLocalBadge: Boolean,
    val libraryLanguageBadge: Boolean,
    val libraryLanguageIcon: Boolean,
    val librarySourceBadge: Boolean,
    val libraryContinueReadingButton: Boolean,
    val libraryCategoryLabels: Boolean,
    val showUnreadBadges: Boolean,
    /** `null` = shelf entries are not auto-categorised. */
    val defaultCategoryId: Long? = null,
    val libraryDownloadedOnly: Boolean,
    val incognitoMode: Boolean,
    val downloadConcurrency: Int,
    /** `null` = the default under the data directory; a change applies on the next start. */
    val downloadDirectory: String? = null,
    val onboardingDone: Boolean,
    val searchConcurrency: Int,
)

/** T42 定时更新检查 state (`ScheduledUpdateSettings`). `nextRunAt=null` = not scheduled. */
@Serializable
data class WireScheduledUpdate(
    val enabled: Boolean,
    val intervalHours: Int,
    val nextRunAt: Long? = null,
    /** Epoch millis of the last scheduled check (0/absent = never). */
    val lastRunAt: Long? = null,
)

/** The limits the settings screen needs to render sliders/pickers; no hidden magic numbers. */
@Serializable
data class WireSettingsOptions(
    val libraryColumnsMin: Int,
    val libraryColumnsMax: Int,
    val readerMaxZoomMin: Float,
    val readerMaxZoomMax: Float,
    val searchConcurrencyMin: Int,
    val searchConcurrencyMax: Int,
    val downloadConcurrencyMin: Int,
    val downloadConcurrencyMax: Int,
    val scheduledUpdateIntervalHours: List<Int> = emptyList(),
)

@Serializable
data class WireSettingsResponse(
    val settings: WireSettings,
    val scheduledUpdate: WireScheduledUpdate,
    val options: WireSettingsOptions,
)

/**
 * Body of `PUT /api/settings` — a **partial** update: an absent field is left untouched.
 *
 * Nullable semantics that JSON alone cannot express:
 *  - clearing `defaultCategoryId` needs `clearDefaultCategory: true` (a `null` field means "not
 *    provided", because every field is optional);
 *  - resetting `downloadDirectory` to the data-directory default is `""` (empty string), the same
 *    value the preference file stores when the user picks "default".
 */
@Serializable
data class WireSettingsUpdate(
    val themeMode: String? = null,
    val themePreset: String? = null,
    val customThemeSeed: Long? = null,
    val amoledDark: Boolean? = null,
    val panoramaCovers: Boolean? = null,
    val readerMode: String? = null,
    val readerPageLayout: String? = null,
    val readerDualPageSplit: Boolean? = null,
    val readerDualPageInvert: Boolean? = null,
    val readerImageScale: String? = null,
    val readerTheme: String? = null,
    val readerShowPageNumber: Boolean? = null,
    val readerCropBorders: Boolean? = null,
    val readerGrayscale: Boolean? = null,
    val readerInvertedColors: Boolean? = null,
    val readerColorFilter: Boolean? = null,
    val readerColorFilterValue: Long? = null,
    val readerColorFilterMode: String? = null,
    val readerWebtoonScale: String? = null,
    val readerMaxZoom: Float? = null,
    val tapZoneMode: String? = null,
    val libraryColumns: Int? = null,
    val libraryDisplayMode: String? = null,
    val librarySort: WireLibrarySort? = null,
    val libraryDownloadBadge: Boolean? = null,
    val libraryLocalBadge: Boolean? = null,
    val libraryLanguageBadge: Boolean? = null,
    val libraryLanguageIcon: Boolean? = null,
    val librarySourceBadge: Boolean? = null,
    val libraryContinueReadingButton: Boolean? = null,
    val libraryCategoryLabels: Boolean? = null,
    val showUnreadBadges: Boolean? = null,
    val defaultCategoryId: Long? = null,
    val clearDefaultCategory: Boolean? = null,
    val libraryDownloadedOnly: Boolean? = null,
    val incognitoMode: Boolean? = null,
    val downloadConcurrency: Int? = null,
    val downloadDirectory: String? = null,
    val onboardingDone: Boolean? = null,
    val searchConcurrency: Int? = null,
    val scheduledUpdate: WireScheduledUpdateUpdate? = null,
)

/** The writable half of [WireScheduledUpdate] (the next/last run times are the scheduler's). */
@Serializable
data class WireScheduledUpdateUpdate(
    val enabled: Boolean? = null,
    val intervalHours: Int? = null,
)

/** Keys `PUT /api/settings` accepts; anything else is a 400 instead of a silent no-op. */
internal val SETTINGS_UPDATE_KEYS: Set<String> = setOf(
    "themeMode",
    "themePreset",
    "customThemeSeed",
    "amoledDark",
    "panoramaCovers",
    "readerMode",
    "readerPageLayout",
    "readerDualPageSplit",
    "readerDualPageInvert",
    "readerImageScale",
    "readerTheme",
    "readerShowPageNumber",
    "readerCropBorders",
    "readerGrayscale",
    "readerInvertedColors",
    "readerColorFilter",
    "readerColorFilterValue",
    "readerColorFilterMode",
    "readerWebtoonScale",
    "readerMaxZoom",
    "tapZoneMode",
    "libraryColumns",
    "libraryDisplayMode",
    "librarySort",
    "libraryDownloadBadge",
    "libraryLocalBadge",
    "libraryLanguageBadge",
    "libraryLanguageIcon",
    "librarySourceBadge",
    "libraryContinueReadingButton",
    "libraryCategoryLabels",
    "showUnreadBadges",
    "defaultCategoryId",
    "clearDefaultCategory",
    "libraryDownloadedOnly",
    "incognitoMode",
    "downloadConcurrency",
    "downloadDirectory",
    "onboardingDone",
    "searchConcurrency",
    "scheduledUpdate",
)

// --- storage usage -------------------------------------------------------------------------

/**
 * `GET /api/storage/usage`; mirrors [StorageUsage]. [available] is always true today (the engine
 * runs on a real data root); the flag exists so a future environment without one can answer
 * honestly instead of printing zeros.
 */
@Serializable
data class WireStorageUsage(
    val available: Boolean,
    val dataDirectory: String = "",
    val logDirectory: String = "",
    val downloadDirectory: String = "",
    val cacheDirectory: String = "",
    val totalBytes: Long = 0,
    val downloadBytes: Long = 0,
    val cacheBytes: Long = 0,
    val logBytes: Long = 0,
)

// --- backup --------------------------------------------------------------------------------

@Serializable
data class WireBackupExportRequest(
    /** Absolute path chosen by the shell's save dialog. */
    val path: String = "",
    /** Alias for [path] (some callers name the field `destination`). */
    val destination: String = "",
) {
    val effectivePath: String get() = path.ifBlank { destination }
}

/** Manifest counts (what the backup contains), mirrored from `BackupCounts`. */
@Serializable
data class WireBackupCounts(
    val mangas: Int = 0,
    val chapters: Int = 0,
    val categories: Int = 0,
    val categoryLinks: Int = 0,
    val history: Int = 0,
    val metadataEdits: Int = 0,
    val preferences: Int = 0,
)

@Serializable
data class WireBackupExportResponse(
    val exported: Boolean,
    val fileName: String,
    val path: String,
    val bytes: Long,
    val counts: WireBackupCounts,
)

@Serializable
data class WireBackupInfo(
    val schemaVersion: Int,
    val supportedSchemaVersion: Int,
    val appVersion: String,
    val databaseSchemaVersion: Long,
    val createdAtIso: String,
    val counts: WireBackupCounts,
    val isSupported: Boolean,
)

@Serializable
data class WireBackupImpact(
    val added: Int = 0,
    val overwritten: Int = 0,
    val kept: Int = 0,
)

/** `preview`/`import` plan, mirrored from `BackupImpactView`. */
@Serializable
data class WireBackupImpactView(
    val mode: String,
    val backup: WireBackupInfo,
    val mangas: WireBackupImpact = WireBackupImpact(),
    val chapters: WireBackupImpact = WireBackupImpact(),
    val categories: WireBackupImpact = WireBackupImpact(),
    val categoryLinks: WireBackupImpact = WireBackupImpact(),
    val history: WireBackupImpact = WireBackupImpact(),
    val metadataEdits: WireBackupImpact = WireBackupImpact(),
    val preferences: WireBackupImpact = WireBackupImpact(),
    val totalAdded: Int = 0,
    val totalOverwritten: Int = 0,
    val totalKept: Int = 0,
)

@Serializable
data class WireBackupImportRequest(
    val path: String = "",
    /** Alias for [path]. */
    val file: String = "",
    /** `merge` (default) or `overwrite`; anything else is a 400. */
    val mode: String = "merge",
) {
    val effectivePath: String get() = path.ifBlank { file }
}

@Serializable
data class WireBackupImportResponse(
    val imported: Boolean,
    val mode: String,
    val impact: WireBackupImpactView,
    val durationMillis: Long,
)

// --- extensions ----------------------------------------------------------------------------

/** One installed extension; mirrors `InstalledExtensionUi`. */
@Serializable
data class WireExtension(
    val packageName: String,
    val versionName: String,
    val fileName: String,
    val displayName: String? = null,
    val lang: String? = null,
    val sourceNames: List<String> = emptyList(),
    val sourceIds: List<String> = emptyList(),
    val isConfigurable: Boolean = false,
    val iconUrl: String? = null,
    val loaded: Boolean,
    val loadError: String? = null,
)

@Serializable
data class WireExtensionsResponse(
    /** Directory the host reads/writes; empty when the host seam is not wired. */
    val directory: String,
    val extensions: List<WireExtension>,
    val total: Int,
)

@Serializable
data class WireExtensionInstallRequest(
    val path: String = "",
    /** Alias for [path]. */
    val filePath: String = "",
) {
    val effectivePath: String get() = path.ifBlank { filePath }
}

@Serializable
data class WireExtensionInstallResponse(
    val ok: Boolean,
    /** `ExtensionInstallCode` name (`INSTALLED`, `FILE_CORRUPT`, …). */
    val code: String,
    val message: String,
    val packageName: String? = null,
    val versionName: String? = null,
    val previousVersionName: String? = null,
    val addedSources: List<String> = emptyList(),
)

@Serializable
data class WireExtensionUninstallResponse(
    val ok: Boolean,
    /** `ExtensionUninstallCode` name (`UNINSTALLED`, `NOT_FOUND`, …). */
    val code: String,
    val message: String,
    val packageName: String,
    val removedSources: List<String> = emptyList(),
)

/** Body of `PUT /api/extensions/preferences`. */
@Serializable
data class WireExtensionPreferenceUpdateRequest(
    val sourceId: String = "",
    /** Alias for [sourceId]. */
    val source: String = "",
    val key: String = "",
    /** BOOLEAN/LIST/TEXT value. */
    val value: String? = null,
    /** MULTI_SELECT values. */
    val values: List<String>? = null,
) {
    val effectiveSourceId: String get() = sourceId.ifBlank { source }
}

@Serializable
data class WireExtensionPreferenceUpdateResponse(
    val ok: Boolean,
    /** `ExtensionPreferenceUpdateCode` name (`UPDATED`, `UNKNOWN_KEY`, …). */
    val code: String,
    val message: String,
    /** The refreshed settings screen (same shape as `GET /api/extensions/preferences`). */
    val preferences: WireSourcePreferences? = null,
)

// --- mapping -------------------------------------------------------------------------------

internal fun HistoryEntry.toWire(): WireHistoryEntry = WireHistoryEntry(
    id = id,
    mangaId = mangaId,
    sourceId = sourceId,
    mangaUrl = mangaUrl,
    title = title,
    chapterName = chapterName,
    readAt = readAt,
    thumbnailUrl = thumbnailUrl,
    coverSeed = coverSeed,
    read = read,
    lastPageRead = lastPageRead,
    coverPath = coverPathFor(sourceId, thumbnailUrl),
)

internal fun UpdateEntry.toWire(): WireUpdateEntry = WireUpdateEntry(
    mangaId = mangaId,
    sourceId = sourceId,
    mangaUrl = mangaUrl,
    title = title,
    latestUpload = latestUpload,
    unreadCount = unreadCount,
    chapterCount = chapterCount,
    lastReadAt = lastReadAt,
    thumbnailUrl = thumbnailUrl,
    coverSeed = coverSeed,
    coverPath = coverPathFor(sourceId, thumbnailUrl),
)

internal fun LibraryUpdateFailure.toWire(): WireUpdateFailure = WireUpdateFailure(
    errorId = errorId,
    mangaId = mangaId,
    mangaTitle = mangaTitle,
    mangaUrl = mangaUrl,
    sourceId = sourceId,
    sourceName = sourceName,
    reason = reason.name,
    message = message,
    detail = detail,
    lastUpdate = lastUpdate,
    thumbnailUrl = thumbnailUrl,
    coverSeed = coverSeed,
    coverPath = coverPathFor(sourceId, thumbnailUrl),
)

internal fun LibraryUpdateOutcome.toWire(): WireUpdateCheckResponse = WireUpdateCheckResponse(
    mangaChecked = mangaChecked,
    mangaUpdated = mangaUpdated,
    newChapters = newChapters,
    updatedChapters = updatedChapters,
    failed = failed,
    skipped = skipped,
    durationMillis = durationMillis,
    hasFailures = hasFailures,
    failureSummaries = failureSummaries,
)

internal fun ShioriCategory.toWire(): WireCategory = WireCategory(
    id = id,
    name = name,
    order = order,
    isSystem = isSystem,
    hidden = hidden,
    mangaCount = mangaCount,
)

internal fun SortTag.toWire(): WireSortTag = WireSortTag(name = name, index = index)

internal fun StatisticsSummary.toWire(sourceNames: Map<String, String>): WireStatisticsResponse =
    WireStatisticsResponse(
        libraryMangaCount = libraryMangaCount,
        chapterCount = chapterCount,
        readChapterCount = readChapterCount,
        unreadChapterCount = unreadChapterCount,
        bookmarkedChapterCount = bookmarkedChapterCount,
        historyEntryCount = historyEntryCount,
        readDurationMillis = readDurationMillis,
        isEmpty = isEmpty,
        bySource = bySource.map { slice ->
            WireStatisticsSourceSlice(
                sourceId = slice.sourceId,
                sourceName = slice.sourceName ?: sourceNames[slice.sourceId],
                mangaCount = slice.mangaCount,
            )
        },
        byCategory = byCategory.map { slice ->
            WireStatisticsCategorySlice(
                categoryId = slice.categoryId,
                categoryName = slice.categoryName,
                mangaCount = slice.mangaCount,
            )
        },
    )

internal fun ShioriSettings.toWire(): WireSettings = WireSettings(
    themeMode = themeMode.key,
    themePreset = themePreset.key,
    customThemeSeed = customThemeSeed,
    amoledDark = amoledDark,
    panoramaCovers = panoramaCovers,
    readerMode = readerMode.key,
    readerPageLayout = readerPageLayout.key,
    readerDualPageSplit = readerDualPageSplit,
    readerDualPageInvert = readerDualPageInvert,
    readerImageScale = readerImageScale.key,
    readerTheme = readerTheme.key,
    readerShowPageNumber = readerShowPageNumber,
    readerCropBorders = readerCropBorders,
    readerGrayscale = readerGrayscale,
    readerInvertedColors = readerInvertedColors,
    readerColorFilter = readerColorFilter,
    readerColorFilterValue = readerColorFilterValue,
    readerColorFilterMode = readerColorFilterMode.key,
    readerWebtoonScale = readerWebtoonScale.key,
    readerMaxZoom = readerMaxZoom,
    tapZoneMode = tapZoneMode.key,
    libraryColumns = libraryColumns,
    libraryDisplayMode = libraryDisplayMode.key,
    librarySort = WireLibrarySort(type = librarySort.type.key, ascending = librarySort.ascending),
    libraryDownloadBadge = libraryDownloadBadge,
    libraryLocalBadge = libraryLocalBadge,
    libraryLanguageBadge = libraryLanguageBadge,
    libraryLanguageIcon = libraryLanguageIcon,
    librarySourceBadge = librarySourceBadge,
    libraryContinueReadingButton = libraryContinueReadingButton,
    libraryCategoryLabels = libraryCategoryLabels,
    showUnreadBadges = showUnreadBadges,
    defaultCategoryId = defaultCategoryId,
    libraryDownloadedOnly = libraryDownloadedOnly,
    incognitoMode = incognitoMode,
    downloadConcurrency = downloadConcurrency,
    downloadDirectory = downloadDirectory,
    onboardingDone = onboardingDone,
    searchConcurrency = searchConcurrency,
)

internal fun StorageUsage.toWire(): WireStorageUsage = WireStorageUsage(
    available = true,
    dataDirectory = dataDirectory,
    logDirectory = logDirectory,
    downloadDirectory = downloadDirectory,
    cacheDirectory = cacheDirectory,
    totalBytes = totalBytes,
    downloadBytes = downloadBytes,
    cacheBytes = cacheBytes,
    logBytes = logBytes,
)

internal fun BackupCounts.toWire(): WireBackupCounts = WireBackupCounts(
    mangas = mangas,
    chapters = chapters,
    categories = categories,
    categoryLinks = categoryLinks,
    history = history,
    metadataEdits = metadataEdits,
    preferences = preferences,
)

internal fun BackupExportOutcome.toWire(): WireBackupExportResponse = WireBackupExportResponse(
    exported = true,
    fileName = fileName,
    path = path,
    bytes = bytes,
    counts = counts.toWire(),
)

private fun BackupInfoView.toWire(): WireBackupInfo = WireBackupInfo(
    schemaVersion = schemaVersion,
    supportedSchemaVersion = supportedSchemaVersion,
    appVersion = appVersion,
    databaseSchemaVersion = databaseSchemaVersion,
    createdAtIso = createdAtIso,
    counts = counts.toWire(),
    isSupported = isSupported,
)

private fun BackupImpact.toWire(): WireBackupImpact = WireBackupImpact(
    added = added,
    overwritten = overwritten,
    kept = kept,
)

internal fun BackupImpactView.toWire(): WireBackupImpactView = WireBackupImpactView(
    mode = mode.name.lowercase(),
    backup = backup.toWire(),
    mangas = mangas.toWire(),
    chapters = chapters.toWire(),
    categories = categories.toWire(),
    categoryLinks = categoryLinks.toWire(),
    history = history.toWire(),
    metadataEdits = metadataEdits.toWire(),
    preferences = preferences.toWire(),
    totalAdded = totalAdded,
    totalOverwritten = totalOverwritten,
    totalKept = totalKept,
)

internal fun BackupImportOutcome.toWire(): WireBackupImportResponse = WireBackupImportResponse(
    imported = true,
    mode = mode.name.lowercase(),
    impact = impact.toWire(),
    durationMillis = durationMillis,
)

internal fun InstalledExtensionUi.toWire(): WireExtension = WireExtension(
    packageName = packageName,
    versionName = versionName,
    fileName = fileName,
    displayName = displayName,
    lang = lang,
    sourceNames = sourceNames,
    sourceIds = sourceIds,
    isConfigurable = isConfigurable,
    iconUrl = iconUrl,
    loaded = loaded,
    loadError = loadError,
)

internal fun ExtensionInstallUiResult.toWire(): WireExtensionInstallResponse =
    WireExtensionInstallResponse(
        ok = ok,
        code = code,
        message = message,
        packageName = packageName,
        versionName = versionName,
        previousVersionName = previousVersionName,
        addedSources = addedSources,
    )

internal fun ExtensionUninstallUiResult.toWire(): WireExtensionUninstallResponse =
    WireExtensionUninstallResponse(
        ok = ok,
        code = code,
        message = message,
        packageName = packageName,
        removedSources = removedSources,
    )

internal fun ExtensionSettingsUi.toWire(): WireSourcePreferences = WireSourcePreferences(
    sourceId = sourceId,
    sourceName = sourceName,
    supported = supported,
    preferences = items.map { it.toWire() },
    diagnostics = diagnostics,
    readOnlyReason = readOnlyReason,
)

internal fun ExtensionSettingsUpdateUi.toWire(): WireExtensionPreferenceUpdateResponse =
    WireExtensionPreferenceUpdateResponse(
        ok = ok,
        code = code,
        message = message,
        preferences = screen?.toWire(),
    )

private fun ExtensionPreferenceItem.toWire(): WirePreference = WirePreference(
    key = key,
    type = kind.name,
    title = title,
    summary = summary,
    enabled = enabled,
    visible = visible,
    defaultValue = defaultValue,
    defaultValues = defaultValues,
    value = value,
    values = values,
    entries = choices.map { WirePreferenceEntry(value = it.value, label = it.label) },
    children = children.map { it.toWire() },
)
