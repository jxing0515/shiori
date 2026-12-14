package app.shiori.ui.model

/**
 * Shiori-owned UI models (ADR-0001 D5 "适配层": extension ABI types never reach the UI).
 *
 * These are deliberately *not* `tachiyomi.domain.*` entities nor `source-api` types:
 * the UI process must stay free of Android/source-api bytecode, and the real data layer
 * is adapted into these DTOs at the seam (`app.shiori.ui.data.Catalogue` / `LibraryStore`).
 */

enum class MangaStatus {
    UNKNOWN,
    ONGOING,
    COMPLETED,
    LICENSED,
    PUBLISHING_FINISHED,
    CANCELLED,
    ON_HIATUS,
}

/** An installed source as the UI needs it: identity, display name, language, extension group. */
data class SourceRef(
    val id: String,
    val name: String,
    val lang: String,
    val extension: String,
    val supportsLatest: Boolean = true,
    /** T29: `file:` URI of the extension icon extracted by the host; null falls back to text. */
    val iconUrl: String? = null,
) {
    /** ISO-ish language tag shown in the source row, e.g. "en" / "zh". */
    val langLabel: String get() = lang
}

/** A manga entry as shown in a list/grid and in the detail header. */
data class MangaSummary(
    val sourceId: String,
    val url: String,
    val title: String,
    val author: String? = null,
    val artist: String? = null,
    val description: String? = null,
    val genres: List<String> = emptyList(),
    val status: MangaStatus = MangaStatus.UNKNOWN,
    val thumbnailUrl: String? = null,
    /** Deterministic seed used by the placeholder cover painter (until Coil lands). */
    val coverSeed: Int = title.hashCode(),
    val chapterCount: Int? = null,
    val inLibrary: Boolean = false,
    val unreadCount: Int = 0,
    /** T33: 最近更新 (upstream `Manga.lastUpdate`), epoch millis; 0 = unknown. */
    val lastUpdate: Long = 0L,
    /** T33: 最近入库 (upstream `Manga.dateAdded`), epoch millis; 0 = unknown. */
    val dateAdded: Long = 0L,
    /**
     * T33: 追踪分数 (upstream `LibrarySort.Type.TrackerMean`). No tracker is connected in this
     * version, so the shelf source leaves it null and sorting uses the upstream -1 sentinel;
     * when tracking lands, one adapter fills this field and the sort stays the same.
     */
    val trackerScore: Double? = null,
    /**
     * T34: chapters fully downloaded on disk (upstream `LibraryItem.downloadCount`). Filled by the
     * SQL shelf from the download engine; `0` renders no badge.
     */
    val downloadCount: Int = 0,
    /** T34: the manga comes from the local source (upstream `Manga.isLocal()`). */
    val isLocal: Boolean = false,
    /** T34: category names this manga belongs to (system "未分类" is not included). */
    val categories: List<String> = emptyList(),
) {
    val key: String get() = "$sourceId/$url"
}

/** A single chapter row. */
data class ChapterItem(
    val url: String,
    val name: String,
    val chapterNumber: Float? = null,
    val scanlator: String? = null,
    val uploadedAt: Long = 0L,
    val read: Boolean = false,
    val bookmark: Boolean = false,
    val pageCount: Int = 0,
    /**
     * 0-based page the reader should open on (upstream `Chapter.lastPageRead`). A non-zero value
     * means "this chapter has a reading position"; the detail screen uses it for 继续阅读.
     */
    val lastPageRead: Int = 0,
)

/** Everything the detail screen needs in one shot. */
data class MangaDetails(
    val manga: MangaSummary,
    val chapters: List<ChapterItem>,
    val lastReadChapterUrl: String? = null,
    /**
     * T24: the overrides currently applied to [manga]. Empty means "showing the source values".
     * Loaded by the data layer from `edits.json`; the edit dialog uses it to distinguish what the
     * user changed from what the source said.
     */
    val edit: MangaEdit = MangaEdit(),
    /**
     * T24: the source's own values (`og_*` columns / source DTO) with **no** overrides applied.
     * This is what "恢复源数据" restores and what the edit dialog shows as the source hint.
     */
    val sourceManga: MangaSummary = manga,
    /** T24: persisted per-manga chapter sort/filter (`manga.chapter_flags`). */
    val chapterView: ChapterView = ChapterView(),
)

/** One page of a source listing or search result. */
class CataloguePage(
    val items: List<MangaSummary>,
    val hasNextPage: Boolean,
)

enum class BrowseOrder {
    POPULAR,
    LATEST,
}

