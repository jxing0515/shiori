package app.shiori.ui.model

import java.text.Collator
import java.util.Locale

/**
 * T33 — the library's display/sort model, owned by the UI.
 *
 * Upstream keeps these in `tachiyomi.domain.library.model` and stores them through
 * `LibraryPreferences` (`pref_display_mode_library`, `library_sorting_mode`). The UI process must
 * not depend on `:domain` (ADR-0003 D1), so the same *values* live here as DTOs and the desktop
 * settings store writes the **same preference keys and the same serialized strings** upstream
 * uses. That keeps a future data-layer adapter on the same values instead of forking the format.
 */

/** Upstream `LibraryDisplayMode` (five modes, Komikku's panorama one included). */
enum class LibraryDisplayMode(val key: String) {
    COMPACT_GRID("COMPACT_GRID"),
    COMFORTABLE_GRID("COMFORTABLE_GRID"),
    LIST("LIST"),
    COVER_ONLY_GRID("COVER_ONLY_GRID"),
    COMFORTABLE_GRID_PANORAMA("COMFORTABLE_GRID_PANORAMA"),
    ;

    /** A grid mode offers "每行数目"; the list mode does not (upstream `displayMode != List`). */
    val isGrid: Boolean get() = this != LIST

    companion object {
        val default: LibraryDisplayMode = COMPACT_GRID

        /** Upstream serialized names are the enum names themselves. */
        fun fromKey(key: String?): LibraryDisplayMode =
            entries.firstOrNull { it.key == key } ?: default

        fun serialize(mode: LibraryDisplayMode): String = mode.key
    }
}

/**
 * The sort dimensions this milestone covers — the six a desktop library actually has data for.
 *
 * Upstream's `LibrarySort.Type` also has LastRead / LatestChapter / ChapterFetchDate / Random /
 * TagList; those need reading history, chapter upload timestamps or sort tags and are out of
 * T33's scope. The serialized names are upstream's, not ours.
 */
enum class LibrarySortType(val key: String) {
    /** 标题 — upstream `ALPHABETICAL`. */
    TITLE("ALPHABETICAL"),

    /** 最近更新 — upstream `LAST_MANGA_UPDATE`. */
    LAST_UPDATE("LAST_MANGA_UPDATE"),

    /** 最近入库 — upstream `DATE_ADDED`. */
    DATE_ADDED("DATE_ADDED"),

    /** 未读数量 — upstream `UNREAD_COUNT`. */
    UNREAD_COUNT("UNREAD_COUNT"),

    /** 章节数 — upstream `TOTAL_CHAPTERS`. */
    TOTAL_CHAPTERS("TOTAL_CHAPTERS"),

    /** 追踪分数 — upstream `TRACKER_MEAN`; no tracker is connected yet, so values stay `null`. */
    TRACKER_SCORE("TRACKER_MEAN"),
    ;

    companion object {
        fun fromKey(key: String?): LibrarySortType? = entries.firstOrNull { it.key == key }
    }
}

/**
 * T34 — the eight shelf-card switches of the 显示 tab. The panel reports one field at a time so the
 * settings store writes exactly the key the user toggled (no write amplification).
 */
enum class LibraryBadgeField(val key: String) {
    DOWNLOAD_COUNT("download-count"),
    UNREAD_COUNT("unread-count"),
    LOCAL("local"),
    LANGUAGE("language"),
    LANGUAGE_ICON("language-icon"),
    SOURCE_ICON("source-icon"),
    CONTINUE_READING("continue-reading"),
    CATEGORY_LABELS("category-labels"),
}

/**
 * One sort selection: a dimension plus a direction, serialized exactly like upstream
 * (`"ALPHABETICAL,ASCENDING"`) into `library_sorting_mode`.
 */
data class LibrarySort(
    val type: LibrarySortType = LibrarySortType.TITLE,
    val ascending: Boolean = true,
) {
    /** Upstream serializer format, so both stacks read one preference value. */
    val key: String
        get() = "${type.key},${if (ascending) "ASCENDING" else "DESCENDING"}"

    val descending: Boolean get() = !ascending

    /**
     * Upstream `SortItem` semantics: tapping the active dimension flips its direction, tapping a
     * different one selects it while keeping the current direction.
     */
    fun select(next: LibrarySortType): LibrarySort =
        if (next == type) copy(ascending = !ascending) else copy(type = next)

    /**
     * Real, testable ordering of shelf entries (upstream `applySort`).
     *
     * Unread sorting keeps fully-read works last in **both** directions, exactly like upstream:
     * the zero branch consults the direction, then the whole comparator is reversed.
     * Equal keys fall back to the title, so the order is stable and predictable.
     */
    fun apply(entries: List<MangaSummary>): List<MangaSummary> {
        // Upstream sorts titles with a collator (`compareToWithCollator`), so Chinese titles come
        // out in pinyin order instead of code-point order. The UI is Chinese-only, so the
        // simplified-Chinese collator is the right one here.
        val collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE)
            .apply { strength = Collator.PRIMARY }
        val titleComparator = Comparator<MangaSummary> { first, second ->
            collator.compare(first.title, second.title)
        }
        val comparator: Comparator<MangaSummary> = when (type) {
            LibrarySortType.TITLE -> titleComparator
            LibrarySortType.LAST_UPDATE -> compareBy { it.lastUpdate }
            LibrarySortType.DATE_ADDED -> compareBy { it.dateAdded }
            LibrarySortType.TOTAL_CHAPTERS -> compareBy { it.chapterCount ?: 0 }
            LibrarySortType.TRACKER_SCORE -> compareBy { it.trackerScore ?: NO_TRACKER_SCORE }
            LibrarySortType.UNREAD_COUNT -> Comparator { first, second ->
                val firstUnread = first.unreadCount
                val secondUnread = second.unreadCount
                when {
                    firstUnread == secondUnread -> 0
                    firstUnread == 0 -> if (ascending) 1 else -1
                    secondUnread == 0 -> if (ascending) -1 else 1
                    else -> firstUnread.compareTo(secondUnread)
                }
            }
        }
        val directed = if (ascending) comparator else comparator.reversed()
        return entries.sortedWith(
            directed.thenComparator { first, second -> collator.compare(first.title, second.title) },
        )
    }

    companion object {
        /** Upstream `LibrarySort.default`. */
        val default: LibrarySort = LibrarySort(LibrarySortType.TITLE, ascending = true)

        /** Upstream's "no tracker score" sentinel. */
        const val NO_TRACKER_SCORE: Double = -1.0

        fun fromKey(serialized: String?): LibrarySort {
            if (serialized.isNullOrBlank()) return default
            val parts = serialized.split(",")
            val type = LibrarySortType.fromKey(parts.getOrNull(0)) ?: return default
            val ascending = parts.getOrNull(1) != "DESCENDING"
            return LibrarySort(type, ascending)
        }
    }
}
