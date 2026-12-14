package app.shiori.engine.server

import app.shiori.sourcehost.api.ExtensionPreferenceDto
import app.shiori.sourcehost.api.ExtensionPreferenceScreenDto
import app.shiori.sourcehost.api.SourceDto
import app.shiori.sourcehost.api.filters.AutoCompleteFilterDto
import app.shiori.sourcehost.api.filters.CheckBoxFilterDto
import app.shiori.sourcehost.api.filters.FilterDto
import app.shiori.sourcehost.api.filters.FilterListDto
import app.shiori.sourcehost.api.filters.GroupFilterDto
import app.shiori.sourcehost.api.filters.HeaderFilterDto
import app.shiori.sourcehost.api.filters.SelectFilterDto
import app.shiori.sourcehost.api.filters.SeparatorFilterDto
import app.shiori.sourcehost.api.filters.SortFilterDto
import app.shiori.sourcehost.api.filters.TextFilterDto
import app.shiori.sourcehost.api.filters.TriStateFilterDto
import app.shiori.ui.model.ChapterItem
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.SourceRef
import kotlinx.serialization.Serializable
import java.net.URLEncoder

/*
 * Wire DTOs of the local HTTP protocol.
 *
 * Why they are not the `:engine-api` types: those are plain Kotlin data classes with no
 * serialization annotations on purpose (docs/tasks/T42-engine-api.md §4, rule 3 — adding
 * kotlinx.serialization to `:engine-api` would tie the contract to one protocol). The transport
 * module owns the JSON shape, so a wire change never forces a UI/engine change.
 *
 * Field names are camelCase and mirror the seam DTOs; enums are the Kotlin `enum.name` strings
 * (`"ONGOING"`, …) so the frontend gets stable machine values instead of localized labels.
 */

@Serializable
data class WireSource(
    val id: String,
    val name: String,
    val lang: String,
    val extension: String,
    val supportsLatest: Boolean,
    /** `file:` URI of the extension icon extracted by the host; null when there is none. */
    val iconUrl: String? = null,
)

@Serializable
data class WireSourcesResponse(val sources: List<WireSource>)

/**
 * T52: one source with the extension metadata the list DTO leaves out.
 *
 * `id` is the same string `/api/sources` returns and every other endpoint takes as `source`.
 * `isConfigurable` is the extension's own `ConfigurableSource` flag; the settings screen itself
 * is a separate endpoint (`/api/sources/{id}/preferences`) because it can be large.
 */
@Serializable
data class WireSourceDetail(
    val id: String,
    val name: String,
    val displayName: String,
    val lang: String,
    val supportsLatest: Boolean,
    val contentWarning: String,
    val isConfigurable: Boolean,
    val iconUrl: String? = null,
    val extensionName: String? = null,
    val extensionPackage: String? = null,
    val extensionVersion: String? = null,
)

@Serializable
data class WirePreferenceEntry(val value: String, val label: String)

/**
 * T52: one row of an extension's settings screen, mapped from `ExtensionPreferenceDto`.
 *
 * `type` is `BOOLEAN` / `LIST` / `TEXT` / `MULTI_SELECT` / `GROUP` / `UNKNOWN` (the enum name);
 * `value`/`values` are the persisted current values, `entries` the choices for LIST/MULTI_SELECT,
 * and `children` the nested rows of a GROUP.
 */
@Serializable
data class WirePreference(
    val key: String? = null,
    val type: String,
    val title: String? = null,
    val summary: String? = null,
    val enabled: Boolean = true,
    val visible: Boolean = true,
    val defaultValue: String? = null,
    val defaultValues: List<String> = emptyList(),
    val value: String? = null,
    val values: List<String> = emptyList(),
    val entries: List<WirePreferenceEntry> = emptyList(),
    val children: List<WirePreference> = emptyList(),
)

/**
 * T52: the whole settings screen of one source. `supported=false` (+ [readOnlyReason]) means
 * "this extension has no editable settings / the screen could not be built" — the UI hides the
 * editor instead of pretending an empty form is a real configuration.
 */
@Serializable
data class WireSourcePreferences(
    val sourceId: String,
    val sourceName: String,
    val supported: Boolean,
    val preferences: List<WirePreference> = emptyList(),
    val diagnostics: List<String> = emptyList(),
    val readOnlyReason: String? = null,
)

/**
 * T52/T53: one browse page of a source — `order=popular` is `getPopularManga`,
 * `order=latest` is `getLatestUpdates`.
 *
 * Pagination contract (T53 §2): [page] is the source's own 1-based page; the engine does not
 * re-slice it (extension pages are not random access). [pageSize] is how many entries *this
 * response* carries and never exceeds [MAX_PAGE_ITEMS]; [truncated] is true when the source page
 * was larger and was cut at that hard cap (a pathological extension, not a normal 20–60 item page).
 */
@Serializable
data class WireSourceBrowseResponse(
    val sourceId: String,
    /** `popular` or `latest` (lower case machine value). */
    val order: String,
    val page: Int,
    val pageSize: Int,
    val truncated: Boolean,
    val mangas: List<WireManga>,
    val hasNextPage: Boolean,
)

/** T53: one search page (`getSearchManga`) of a source; same pagination contract as browse. */
@Serializable
data class WireSourceSearchResponse(
    val sourceId: String,
    /** Echo of the `q` query parameter, so a client can discard a stale response. */
    val query: String,
    val page: Int,
    val pageSize: Int,
    val truncated: Boolean,
    val mangas: List<WireManga>,
    val hasNextPage: Boolean,
)

/**
 * T52: one node of a source's filter tree (the "配置/筛选" surface of an extension).
 *
 * `type` is the DTO class name in upper case (`HEADER` / `SEPARATOR` / `TEXT` / `CHECKBOX` /
 * `TRISTATE` / `SELECT` / `SORT` / `GROUP` / `AUTOCOMPLETE`). Only the fields meaningful for
 * that type are set; the rest keep their defaults so the JSON stays small and the frontend can
 * switch on `type` without optional-field guessing.
 */
@Serializable
data class WireFilter(
    val type: String,
    val name: String,
    val value: String? = null,
    val checked: Boolean? = null,
    /** `IGNORE` / `INCLUDE` / `EXCLUDE` for TRISTATE. */
    val state: String? = null,
    val options: List<String> = emptyList(),
    val selected: Int? = null,
    val ascending: Boolean? = null,
    val hint: String? = null,
    val values: List<String> = emptyList(),
    val suggestions: List<String> = emptyList(),
    val skipAutoFillTags: List<String> = emptyList(),
    val validPrefixes: List<String> = emptyList(),
    val children: List<WireFilter> = emptyList(),
)

/**
 * T52: a source's filter tree. `unsupportedReason != null` means "this source has no filters or
 * they could not be read"; the UI then hides the filter section instead of showing an empty one.
 */
@Serializable
data class WireSourceFilters(
    val sourceId: String,
    val filters: List<WireFilter> = emptyList(),
    val unsupportedReason: String? = null,
)

@Serializable
data class WireManga(
    val sourceId: String,
    val url: String,
    val title: String,
    val author: String? = null,
    val artist: String? = null,
    val description: String? = null,
    val genres: List<String> = emptyList(),
    /** `MangaStatus.name`: `UNKNOWN` / `ONGOING` / `COMPLETED` / `LICENSED` / … */
    val status: String,
    val thumbnailUrl: String? = null,
    val chapterCount: Int? = null,
    val inLibrary: Boolean,
    val unreadCount: Int = 0,
    /** Epoch millis (0 = unknown). */
    val lastUpdate: Long = 0L,
    /** Epoch millis (0 = unknown). */
    val dateAdded: Long = 0L,
    val trackerScore: Double? = null,
    val downloadCount: Int = 0,
    val isLocal: Boolean = false,
    val categories: List<String> = emptyList(),
    /** Stable identity `"<sourceId>/<url>"` (matches `MangaSummary.key`). */
    val key: String,
    /**
     * Engine-relative cover path, ready for `<img src>`: `/img/cover?source=…&url=…`.
     * Append `&token=<token>` (or use the Bearer header via `fetch`). Null when the source has no
     * cover or the cover is an inline `data:` URI (feed `thumbnailUrl` to `<img>` directly then).
     */
    val coverPath: String? = null,
)

@Serializable
data class WireChapter(
    val url: String,
    val name: String,
    val chapterNumber: Float? = null,
    val scanlator: String? = null,
    val uploadedAt: Long = 0L,
    val read: Boolean = false,
    val bookmark: Boolean = false,
    val pageCount: Int = 0,
    val lastPageRead: Int = 0,
)

@Serializable
data class WireLibraryResponse(
    val entries: List<WireManga>,
    val total: Int,
    val unreadTotal: Int,
)

@Serializable
data class WireAddLibraryRequest(
    /** Source id (same value as the `source` query parameter elsewhere). */
    val sourceId: String = "",
    /** Alias for [sourceId]; accepted so a client can send the query-parameter name. */
    val source: String = "",
    val url: String = "",
) {
    val effectiveSourceId: String get() = sourceId.ifBlank { source }
}

@Serializable
data class WireAddLibraryResponse(
    val added: Boolean,
    val alreadyInLibrary: Boolean,
    val entry: WireManga,
)

/**
 * T53: the detail page's reading progress summary. Per-chapter positions stay on
 * [WireChapter.read] / [WireChapter.lastPageRead]; this object answers "where did I stop" in one
 * place so the detail screen can offer 继续阅读 without scanning the chapter list.
 */
@Serializable
data class WireReadingProgress(
    val lastReadChapterUrl: String? = null,
    val lastReadChapterName: String? = null,
    /** Chapters whose `read` flag is set in the engine database. */
    val readChapters: Int = 0,
    val totalChapters: Int = 0,
)

@Serializable
data class WireMangaResponse(
    val manga: WireManga,
    val chapters: List<WireChapter>,
    /** Kept from T44 (same value as `progress.lastReadChapterUrl`) for the existing frontend. */
    val lastReadChapterUrl: String? = null,
    val progress: WireReadingProgress = WireReadingProgress(),
)

@Serializable
data class WireReaderPage(
    val index: Int,
    val number: Int,
    /** Engine-relative image path: `/img/page?url=…` (append `&token=…`). */
    val url: String,
    val aspectRatio: Float,
)

/**
 * T53: one chapter's page list. [sourceId] echoes the resolved source (the request may omit it and
 * let the engine resolve it from the shelf), so the reader can carry it into
 * `/img/page?source=…` and future progress calls without guessing.
 *
 * T55: [progress] is the chapter row's persisted state read back from the engine database. `null`
 * means the chapter has no row (the detail was never decorated / the manga was never added to the
 * shelf), so the reader opens at page 1 and writes are honest no-ops — it never invents a position.
 */
@Serializable
data class WireReaderPagesResponse(
    val sourceId: String,
    val manga: String,
    val chapter: String,
    val pageCount: Int,
    val pages: List<WireReaderPage>,
    val progress: WireChapterReadingState? = null,
    /**
     * T79: the per-work mode from `mangas.viewer` (upstream's column), as its flag value.
     * `0` = the work never picked one, so the reader falls back to the global default
     * (`GET /api/settings` → `readerMode`).
     */
    val viewer: Int = 0,
)

/** T55: persisted reading state of one chapter row (`Chapter.lastPageRead` / `Chapter.read`). */
@Serializable
data class WireChapterReadingState(
    /** 0-based `lastPageRead`; 0 is both "page 1" and "never moved", exactly like the column. */
    val pageIndex: Int = 0,
    /** `read` — set by the reader only after the last page was reached. */
    val read: Boolean = false,
)

/**
 * T55: body of `PUT /api/reader/progress` — write the reader's position through the engine's own
 * reader seam (`ReaderProgressStore.saveProgress`, i.e. `Chapter.lastPageRead` + history + read at
 * the end), then read the row back.
 *
 * `sourceId` may be omitted for a shelf manga (resolved from the shelf entry with the same manga
 * URL, like `/api/reader/pages`). `manga`/`chapter` are accepted as aliases of `mangaUrl`/`chapterUrl`
 * so a client can reuse the names of the page-list query parameters.
 */
@Serializable
data class WireReaderProgressRequest(
    val sourceId: String = "",
    val source: String = "",
    val mangaUrl: String = "",
    val manga: String = "",
    val chapterUrl: String = "",
    val chapter: String = "",
    /** 0-based page index. */
    val pageIndex: Int = -1,
    /** Pages in the chapter; 0 = unknown (then the read flag is never set). */
    val pageCount: Int = 0,
) {
    val effectiveSourceId: String get() = sourceId.ifBlank { source }
    val effectiveMangaUrl: String get() = mangaUrl.ifBlank { manga }
    val effectiveChapterUrl: String get() = chapterUrl.ifBlank { chapter }
}

/**
 * T55: result of a progress write.
 *
 * [saved] is a **read-back fact**: true only when the chapter row was read again and holds
 * [pageIndex]. A row that does not exist (never decorated), or a write suppressed by incognito mode,
 * answers `saved=false` with [lastPageRead] null — the UI must show that instead of pretending.
 */
@Serializable
data class WireReaderProgressResponse(
    val sourceId: String,
    val mangaUrl: String,
    val chapterUrl: String,
    val pageIndex: Int,
    val pageCount: Int,
    val saved: Boolean,
    /** The chapter row's `read` flag after the write. */
    val chapterRead: Boolean = false,
    /** 0-based position actually stored on the chapter row; null = no row (never decorated). */
    val lastPageRead: Int? = null,
)

/**
 * T79: body of `PUT /api/reader/mode` — the reader's per-work mode, written to `mangas.viewer`
 * (the upstream column, so a Komikku backup round-trips the same number).
 *
 * `mode` is one of the six `ReaderDisplayMode` keys; `default` clears the per-work choice
 * (the row goes back to `viewer = 0`, i.e. "inherit the global default"). `manga` is accepted as
 * an alias of `mangaUrl`, like the other reader calls.
 */
@Serializable
data class WireReaderModeRequest(
    val sourceId: String = "",
    val source: String = "",
    val mangaUrl: String = "",
    val manga: String = "",
    val mode: String? = null,
) {
    val effectiveSourceId: String get() = sourceId.ifBlank { source }
    val effectiveMangaUrl: String get() = mangaUrl.ifBlank { manga }
}

/**
 * T79: result of a mode write; [viewer] is the row's `mangas.viewer` **read back**, so a client can
 * tell "the work really carries this mode" from "the write was a no-op" ([saved] false = the manga
 * has no database row yet, e.g. a catalogue entry that was never opened).
 */
@Serializable
data class WireReaderModeResponse(
    val saved: Boolean,
    val viewer: Int,
    /** The mode the reader should use now: the work's own, or `default` when nothing was stored. */
    val mode: String,
)

/** T53: result of `DELETE /api/library/{key}`; `entry` is the removed shelf row (null if filtered). */
@Serializable
data class WireRemoveLibraryResponse(
    val removed: Boolean,
    /** `<sourceId>/<url>` — the same `key` value `GET /api/library` returns. */
    val key: String,
    val entry: WireManga? = null,
)
// --- mapping from the engine's seam DTOs ------------------------------------------------

internal fun SourceRef.toWire(): WireSource = WireSource(
    id = id,
    name = name,
    lang = lang,
    extension = extension,
    supportsLatest = supportsLatest,
    iconUrl = iconUrl,
)

internal fun SourceDto.toWireDetail(): WireSourceDetail = WireSourceDetail(
    id = id,
    name = name,
    displayName = displayName,
    lang = lang,
    supportsLatest = supportsLatest,
    contentWarning = contentWarning,
    isConfigurable = isConfigurable,
    iconUrl = iconUrl,
    extensionName = extensionName,
    extensionPackage = extensionPackage,
    extensionVersion = extensionVersion,
)

internal fun ExtensionPreferenceScreenDto.toWire(): WireSourcePreferences = WireSourcePreferences(
    sourceId = sourceId,
    sourceName = sourceName,
    supported = supported,
    preferences = preferences.map { it.toWire() },
    diagnostics = diagnostics,
    readOnlyReason = readOnlyReason,
)

/**
 * Recursive mapping of the host's preference tree. `type` is the enum name (`BOOLEAN`, `LIST`,
 * `TEXT`, `MULTI_SELECT`, `GROUP`, `UNKNOWN`) so the frontend switches on stable machine values
 * instead of localized labels, matching the wire convention used for manga status.
 */
private fun ExtensionPreferenceDto.toWire(): WirePreference = WirePreference(
    key = key,
    type = type.name,
    title = title,
    summary = summary,
    enabled = enabled,
    visible = visible,
    defaultValue = defaultValue,
    defaultValues = defaultValues,
    value = value,
    values = values,
    entries = entries.map { WirePreferenceEntry(value = it.value, label = it.label) },
    children = children.map { it.toWire() },
)

internal fun FilterListDto.toWire(sourceId: String): WireSourceFilters = WireSourceFilters(
    sourceId = sourceId,
    filters = filters.map { it.toWire() },
    unsupportedReason = unsupportedReason,
)

/**
 * Filter DTO → wire node. The sealed interface is exhaustive here on purpose: a new filter kind
 * in `:source-host-api` fails compilation rather than silently disappearing from the UI.
 */
private fun FilterDto.toWire(): WireFilter = when (this) {
    is HeaderFilterDto -> WireFilter(type = "HEADER", name = name)
    is SeparatorFilterDto -> WireFilter(type = "SEPARATOR", name = name)
    is TextFilterDto -> WireFilter(type = "TEXT", name = name, value = value)
    is CheckBoxFilterDto -> WireFilter(type = "CHECKBOX", name = name, checked = checked)
    is TriStateFilterDto -> WireFilter(type = "TRISTATE", name = name, state = state.name)
    is SelectFilterDto -> WireFilter(type = "SELECT", name = name, options = options, selected = selected)
    is SortFilterDto -> WireFilter(
        type = "SORT",
        name = name,
        options = options,
        selected = selected,
        ascending = ascending,
    )

    is GroupFilterDto -> WireFilter(type = "GROUP", name = name, children = children.map { it.toWire() })
    is AutoCompleteFilterDto -> WireFilter(
        type = "AUTOCOMPLETE",
        name = name,
        hint = hint,
        values = values,
        suggestions = suggestions,
        skipAutoFillTags = skipAutoFillTags,
        validPrefixes = validPrefixes,
    )
}

internal fun MangaSummary.toWire(): WireManga = WireManga(
    sourceId = sourceId,
    url = url,
    title = title,
    author = author,
    artist = artist,
    description = description,
    genres = genres,
    status = status.name,
    thumbnailUrl = thumbnailUrl,
    chapterCount = chapterCount,
    inLibrary = inLibrary,
    unreadCount = unreadCount,
    lastUpdate = lastUpdate,
    dateAdded = dateAdded,
    trackerScore = trackerScore,
    downloadCount = downloadCount,
    isLocal = isLocal,
    categories = categories,
    key = key,
    coverPath = coverPathOf(this),
)

internal fun ChapterItem.toWire(): WireChapter = WireChapter(
    url = url,
    name = name,
    chapterNumber = chapterNumber,
    scanlator = scanlator,
    uploadedAt = uploadedAt,
    read = read,
    bookmark = bookmark,
    pageCount = pageCount,
    lastPageRead = lastPageRead,
)

/**
 * `/img/cover?…` for one summary. `data:` covers are deliberately not proxied (they are already
 * self-contained and would bloat every JSON response with a base64 image); the client feeds
 * `thumbnailUrl` to `<img>` directly in that case.
 */
internal fun coverPathOf(manga: MangaSummary): String? = coverPathFor(manga.sourceId, manga.thumbnailUrl)

/**
 * T57: the same `/img/cover?…` path for the seams that carry a `(sourceId, thumbnailUrl)` pair
 * instead of a [MangaSummary] (history/update rows). One implementation, so every list exposes
 * the identical URL shape.
 */
internal fun coverPathFor(sourceId: String, thumbnailUrl: String?): String? {
    val url = thumbnailUrl?.takeIf { it.isNotBlank() } ?: return null
    if (url.startsWith("data:", ignoreCase = true)) return null
    return "/img/cover?source=" + encodeQueryValue(sourceId) + "&url=" + encodeQueryValue(url)
}

/** `/img/page?url=…` for one reader page URL (the reader URL is opaque to the client). */
internal fun pagePathOf(readerUrl: String): String = "/img/page?url=" + encodeQueryValue(readerUrl)

/** Single-level percent-encoding for query values (`a&b` safe); decoded with [java.net.URLDecoder]. */
internal fun encodeQueryValue(value: String): String = URLEncoder.encode(value, Charsets.UTF_8)
