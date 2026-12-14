package app.shiori.ui.model

/**
 * T24 — models for the manga detail page's action surface.
 *
 * The distinction that matters here is **source data vs user override**, which is exactly how
 * upstream Komikku keeps it: the source keeps writing `og_title` / `og_author` / `og_description`
 * ... columns, while an edit is stored separately (`CustomMangaInfo`, `edits.json`). [MangaEdit]
 * is the Shiori-side view of that separate record: `null` means "no override, show the source
 * value", never "blank value".
 *
 * [ChapterView] is the per-manga chapter-list state upstream stores in `manga.chapter_flags`
 * (sorting mode + direction + unread filter). It is applied in this layer so the rendered list,
 * the unread count and the "continue reading" target all agree, and the desktop store persists it
 * through `MangaRepository.update(MangaUpdate(chapterFlags = ...))`.
 */

/** User-authored overrides of one manga's metadata. `null` = fall back to the source value. */
data class MangaEdit(
    val title: String? = null,
    val author: String? = null,
    val artist: String? = null,
    val thumbnailUrl: String? = null,
    val description: String? = null,
    val genres: List<String>? = null,
    val status: MangaStatus? = null,
) {
    /** True when nothing is overridden — the detail page shows the source values. */
    val isEmpty: Boolean
        get() = title == null &&
            author == null &&
            artist == null &&
            thumbnailUrl == null &&
            description == null &&
            genres == null &&
            status == null

    /** How many fields the user overrides (shown next to the edit entry). */
    val overriddenFieldCount: Int
        get() = listOf(
            title != null,
            author != null,
            artist != null,
            thumbnailUrl != null,
            description != null,
            genres != null,
            status != null,
        ).count { it }
}

/** Applies the user overrides on top of a source-provided summary (never mutates the source one). */
fun MangaSummary.withEdit(edit: MangaEdit): MangaSummary = copy(
    title = edit.title ?: title,
    author = edit.author ?: author,
    artist = edit.artist ?: artist,
    thumbnailUrl = edit.thumbnailUrl ?: thumbnailUrl,
    description = edit.description ?: description,
    genres = edit.genres ?: genres,
    status = edit.status ?: status,
    coverSeed = (edit.title ?: title).hashCode(),
)

/** Upstream `Manga.CHAPTER_SORTING_*`, as a UI-level enum. */
enum class ChapterSortMode(val label: String) {
    SOURCE("来源顺序"),
    NUMBER("章节号"),
    UPLOADED("上传时间"),
    ALPHABET("标题"),
}

/** Upstream `Manga.unreadFilter` (`TriState`) as the three states the detail page offers. */
enum class ChapterReadFilter(val label: String) {
    ALL("全部"),
    UNREAD("未读"),
    READ("已读"),
    ;

    fun accepts(chapter: ChapterItem): Boolean = when (this) {
        ALL -> true
        UNREAD -> !chapter.read
        READ -> chapter.read
    }
}

/** Per-manga chapter list view state (upstream `manga.chapterFlags`). */
data class ChapterView(
    val sort: ChapterSortMode = ChapterSortMode.SOURCE,
    /**
     * `false` keeps the order the source returned (the pre-T24 behaviour); `true` reverses it.
     * Upstream calls its own default "descending", but its `sourceOrder` is generated in reverse,
     * so the observable default (oldest first) is not what this flag means here.
     */
    val descending: Boolean = false,
    val readFilter: ChapterReadFilter = ChapterReadFilter.ALL,
) {
    /** One-line description used by the chapter header ("来源顺序 · 从新到旧 · 未读"). */
    val summary: String
        get() = listOf(
            sort.label,
            if (descending) "倒序" else "正序",
            if (readFilter == ChapterReadFilter.ALL) "全部章节" else readFilter.label,
        ).joinToString(" · ")
}

/**
 * The chapter list as the user configured it: **real** filtering and sorting, not a UI toggle.
 *
 * Rules (all stable sorts, so equal keys keep the source order):
 *  - [ChapterSortMode.SOURCE] keeps the source order and only reverses it when [ChapterView.descending];
 *  - number / upload date / title sort by that key; a chapter without the key always goes last,
 *    in both directions (a missing chapter number must not jump to the top when reversed);
 *  - [ChapterReadFilter] drops the rows it does not accept.
 */
fun List<ChapterItem>.applyChapterView(view: ChapterView): List<ChapterItem> {
    val filtered = filter { view.readFilter.accepts(it) }
    return when (view.sort) {
        ChapterSortMode.SOURCE -> if (view.descending) filtered.reversed() else filtered

        ChapterSortMode.NUMBER -> filtered.sortedByKey(view.descending) { it.chapterNumber }

        ChapterSortMode.UPLOADED -> filtered.sortedByKey(view.descending) {
            it.uploadedAt.takeIf { date -> date > 0L }
        }

        ChapterSortMode.ALPHABET -> filtered.sortedByKey(view.descending) { it.name.lowercase() }
    }
}

/**
 * Sorts by [selector] with [descending] applied to the *present* values only; rows whose key is
 * `null` stay at the end. `sortedWith` is stable, so ties keep the source order.
 */
private fun <K : Comparable<K>> List<ChapterItem>.sortedByKey(
    descending: Boolean,
    selector: (ChapterItem) -> K?,
): List<ChapterItem> {
    val present = filter { selector(it) != null }
        .sortedWith { first, second ->
            val comparator = compareValues(selector(first), selector(second))
            if (descending) -comparator else comparator
        }
    val missing = filter { selector(it) == null }
    return present + missing
}

/** Unread chapters in the current view (used by the header and the batch actions). */
val List<ChapterItem>.unreadCount: Int get() = count { !it.read }

/** What to tear down when a manga leaves the library (upstream `ClearMangaDialog`). */
data class LibraryRemoval(
    /** Drop the `chapters` rows (reading progress for this manga is lost). */
    val deleteChapters: Boolean = false,
    /** Delete the chapter files this manga downloaded. */
    val deleteDownloads: Boolean = false,
)
