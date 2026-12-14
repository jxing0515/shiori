package app.shiori.desktop.data

import app.shiori.ui.model.ChapterReadFilter
import app.shiori.ui.model.ChapterSortMode
import app.shiori.ui.model.ChapterView
import tachiyomi.domain.manga.model.Manga

/**
 * T24 — the UI's [ChapterView] <-> `manga.chapter_flags` codec.
 *
 * Upstream stores the chapter sort mode, the sort direction and the unread/download/bookmark
 * filters in one bit field (`Manga.CHAPTER_*`, SY's `applyFilter` reads it). Reusing the same
 * storage means a per-manga sort/filter survives a restart without a new table or preference file,
 * exactly like on Android.
 *
 * Only the bits this feature owns are touched, so a future download/bookmark filter written by
 * another path is preserved by [encodeChapterView].
 */
object ChapterFlags {

    private const val OWNED_MASK = Manga.CHAPTER_SORTING_MASK or
        Manga.CHAPTER_SORT_DIR_MASK or
        Manga.CHAPTER_UNREAD_MASK

    /** `true` when no sort/filter preference was ever written for this manga. */
    fun isUntouched(flags: Long): Boolean = flags and OWNED_MASK == 0L

    fun decode(flags: Long): ChapterView {
        // A fresh row has chapter_flags = 0. That must mean "the screen's default", not upstream's
        // zero-valued "descending" flag, or the chapter list would flip order for every manga the
        // user never sorted.
        if (isUntouched(flags)) return ChapterView()
        return ChapterView(
            sort = when (flags and Manga.CHAPTER_SORTING_MASK) {
                Manga.CHAPTER_SORTING_NUMBER -> ChapterSortMode.NUMBER
                Manga.CHAPTER_SORTING_UPLOAD_DATE -> ChapterSortMode.UPLOADED
                Manga.CHAPTER_SORTING_ALPHABET -> ChapterSortMode.ALPHABET
                else -> ChapterSortMode.SOURCE
            },
            descending = flags and Manga.CHAPTER_SORT_DIR_MASK == Manga.CHAPTER_SORT_DESC,
            readFilter = when (flags and Manga.CHAPTER_UNREAD_MASK) {
                Manga.CHAPTER_SHOW_UNREAD -> ChapterReadFilter.UNREAD
                Manga.CHAPTER_SHOW_READ -> ChapterReadFilter.READ
                else -> ChapterReadFilter.ALL
            },
        )
    }

    fun encode(view: ChapterView, existingFlags: Long): Long {
        var flags = existingFlags and OWNED_MASK.inv()
        flags = flags or when (view.sort) {
            ChapterSortMode.SOURCE -> Manga.CHAPTER_SORTING_SOURCE
            ChapterSortMode.NUMBER -> Manga.CHAPTER_SORTING_NUMBER
            ChapterSortMode.UPLOADED -> Manga.CHAPTER_SORTING_UPLOAD_DATE
            ChapterSortMode.ALPHABET -> Manga.CHAPTER_SORTING_ALPHABET
        }
        flags = flags or if (view.descending) Manga.CHAPTER_SORT_DESC else Manga.CHAPTER_SORT_ASC
        flags = flags or when (view.readFilter) {
            ChapterReadFilter.ALL -> Manga.SHOW_ALL
            ChapterReadFilter.UNREAD -> Manga.CHAPTER_SHOW_UNREAD
            ChapterReadFilter.READ -> Manga.CHAPTER_SHOW_READ
        }
        return flags
    }
}
