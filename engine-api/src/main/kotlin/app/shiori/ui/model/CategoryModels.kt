package app.shiori.ui.model

/**
 * A library category (T14).
 *
 * Mirrors upstream `tachiyomi.domain.category.model.Category`: the default category is row
 * [DEFAULT_CATEGORY_ID] (0), always present, cannot be renamed or deleted, and receives every
 * library entry that has no explicit category.
 */
data class ShioriCategory(
    val id: Long,
    val name: String,
    val order: Long,
    val isSystem: Boolean = id == DEFAULT_CATEGORY_ID,
    val hidden: Boolean = false,
    /** Number of library manga in this category; filled by the store. */
    val mangaCount: Int = 0,
) {
    companion object {
        const val DEFAULT_CATEGORY_ID = 0L
        const val DEFAULT_CATEGORY_NAME = "默认分类"
    }
}

/** Outcome of a category mutation, so screens can report *why* something failed. */
sealed interface CategoryMutation {
    data object Success : CategoryMutation

    /** A category with the same name (case-insensitive) already exists. */
    data object DuplicateName : CategoryMutation

    data object InvalidName : CategoryMutation

    data class Failed(val message: String) : CategoryMutation
}

/**
 * One shelf entry as seen from a category screen.
 *
 * [inCategory] tells the two panels of [CategoryDetailScreen] apart: the category's own manga
 * (can be removed) and the rest of the shelf (can be added).
 */
data class CategoryManga(
    val mangaId: Long,
    val title: String,
    val sourceId: Long,
    val url: String,
    val inCategory: Boolean,
    val author: String? = null,
    val unreadCount: Int = 0,
)

/** A user-defined shelf sort tag (upstream `SortTag`): ordered by [index], persisted as a set. */
data class SortTag(
    val name: String,
    val index: Int,
)

/** Outcome of a sort-tag mutation. */
sealed interface SortTagMutation {
    data object Success : SortTagMutation

    data object DuplicateName : SortTagMutation

    data object InvalidName : SortTagMutation

    data class Failed(val message: String) : SortTagMutation
}
