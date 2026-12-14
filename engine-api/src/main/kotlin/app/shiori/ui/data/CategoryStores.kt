package app.shiori.ui.data

import app.shiori.ui.model.CategoryManga
import app.shiori.ui.model.CategoryMutation
import app.shiori.ui.model.ShioriCategory
import app.shiori.ui.model.SortTag
import app.shiori.ui.model.SortTagMutation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Category management seam (T14).
 *
 * Backed by the already-ported `CategoryRepository` + `MangaRepository` through a desktop
 * adapter — **no new storage**. Everything the screens need is expressed here so the UI never
 * imports `tachiyomi.domain.*`:
 *
 *  - [categories] reactive list (default category included, ordered by `Category.order`);
 *  - CRUD + reordering (two neighbours swap, like upstream's drag handle);
 *  - per-category shelf membership (`LibraryManga.categories`), plus bulk add/remove;
 *  - deletion semantics: `deleteManga = true` removes the manga from the shelf as well,
 *    `false` keeps them and they fall back to the default category (upstream's
 *    `DeleteCategory` behaviour), which is what the confirmation dialog explains.
 *
 * Contract: mutations never throw; they return a [CategoryMutation] so the screen can show the
 * real reason (duplicate name, repository error) instead of a generic toast.
 */
interface CategoryStore {
    val categories: StateFlow<List<ShioriCategory>>

    /** Re-reads categories and their manga counts (on entry / after a mutation). */
    suspend fun refresh()

    suspend fun create(name: String): CategoryMutation

    suspend fun rename(id: Long, name: String): CategoryMutation

    suspend fun delete(id: Long, deleteManga: Boolean): CategoryMutation

    /** Moves a category one position up or down relative to its siblings. */
    suspend fun move(id: Long, up: Boolean): CategoryMutation

    /** Category members first (`inCategory = true`), then the rest of the shelf. */
    suspend fun mangaFor(categoryId: Long): List<CategoryManga>

    /** Every shelf manga once (source grouping for the "by source" screen). */
    suspend fun shelfManga(): List<CategoryManga>

    /** Replaces one manga's category set (upstream `setMangaCategories`). */
    suspend fun setMangaCategories(mangaId: Long, categoryIds: Set<Long>): CategoryMutation

    suspend fun addToCategory(mangaIds: List<Long>, categoryId: Long): CategoryMutation

    suspend fun removeFromCategory(mangaIds: List<Long>, categoryId: Long): CategoryMutation
}

/**
 * Sort-tag seam (T14).
 *
 * Upstream stores these in `LibraryPreferences.sortTagsForLibrary()` as `"<index>|<name>"`
 * entries in a string set; the desktop adapter writes exactly that format, so the tags stay
 * compatible with the database/preference file rather than inventing a second store.
 */
interface SortTagStore {
    val tags: StateFlow<List<SortTag>>

    suspend fun refresh()

    suspend fun create(name: String): SortTagMutation

    suspend fun delete(name: String): SortTagMutation

    /** Moves a tag one position up or down; persisted by rewriting the index prefixes. */
    suspend fun move(name: String, up: Boolean): SortTagMutation
}

/**
 * In-memory implementation used by previews and UI tests.
 *
 * It follows the same rules as the desktop adapter (default category fixed at the top, duplicate
 * names rejected, deletion moves manga to the default category or removes them) so the screen
 * tests assert product behaviour rather than a simplified fake.
 */
class InMemoryCategoryStore(
    initialCategories: List<ShioriCategory> = listOf(
        ShioriCategory(ShioriCategory.DEFAULT_CATEGORY_ID, ShioriCategory.DEFAULT_CATEGORY_NAME, 0L),
        ShioriCategory(1L, "在看", 1L),
        ShioriCategory(2L, "想补", 2L),
    ),
    initialShelf: List<CategoryManga> = emptyList(),
) : CategoryStore {

    private val _categories = MutableStateFlow(normalise(initialCategories))
    override val categories: StateFlow<List<ShioriCategory>> = _categories.asStateFlow()

    /** mangaId -> (entry, categoryIds) */
    private val shelf = LinkedHashMap<Long, Pair<CategoryManga, MutableSet<Long>>>()

    init {
        initialShelf.forEach { entry ->
            val ids = if (entry.inCategory) mutableSetOf(1L) else mutableSetOf()
            shelf[entry.mangaId] = entry.copy(inCategory = false) to ids
        }
        recount()
    }

    override suspend fun refresh() = recount()

    override suspend fun create(name: String): CategoryMutation {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return CategoryMutation.InvalidName
        if (_categories.value.any { it.name.equals(trimmed, ignoreCase = true) }) {
            return CategoryMutation.DuplicateName
        }
        val next = _categories.value.maxOf { it.order } + 1
        val id = (_categories.value.maxOf { it.id }) + 1
        _categories.value = normalise(_categories.value + ShioriCategory(id, trimmed, next))
        return CategoryMutation.Success
    }

    override suspend fun rename(id: Long, name: String): CategoryMutation {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return CategoryMutation.InvalidName
        val current = _categories.value.firstOrNull { it.id == id } ?: return CategoryMutation.Failed("分类不存在")
        if (current.isSystem) return CategoryMutation.Failed("默认分类不能改名")
        if (_categories.value.any { it.id != id && it.name.equals(trimmed, ignoreCase = true) }) {
            return CategoryMutation.DuplicateName
        }
        _categories.value = _categories.value.map { if (it.id == id) it.copy(name = trimmed) else it }
        return CategoryMutation.Success
    }

    override suspend fun delete(id: Long, deleteManga: Boolean): CategoryMutation {
        val target = _categories.value.firstOrNull { it.id == id } ?: return CategoryMutation.Failed("分类不存在")
        if (target.isSystem) return CategoryMutation.Failed("默认分类不能删除")
        shelf.values.forEach { (_, ids) -> ids.remove(id) }
        if (deleteManga) {
            shelf.entries.removeAll { (_, pair) -> pair.second.isEmpty() && pair.first.inCategory }
        }
        _categories.value = normalise(_categories.value.filterNot { it.id == id })
        recount()
        return CategoryMutation.Success
    }

    override suspend fun move(id: Long, up: Boolean): CategoryMutation {
        val list = _categories.value.filterNot(ShioriCategory::isSystem).sortedBy(ShioriCategory::order).toMutableList()
        val from = list.indexOfFirst { it.id == id }
        if (from < 0) return CategoryMutation.Failed("分类不存在")
        val to = if (up) from - 1 else from + 1
        if (to !in list.indices) return CategoryMutation.Success
        list.add(to, list.removeAt(from))
        val reordered = list.mapIndexed { index, category -> category.copy(order = index.toLong()) }
        _categories.value = normalise(_categories.value.filter(ShioriCategory::isSystem) + reordered)
        return CategoryMutation.Success
    }

    override suspend fun mangaFor(categoryId: Long): List<CategoryManga> = shelf.values.map { (entry, ids) ->
        // Same rule as the SQL adapter: an uncategorized manga belongs to the default category
        // (upstream `libraryView` stores that as category id 0).
        val member = if (categoryId == ShioriCategory.DEFAULT_CATEGORY_ID) {
            ids.isEmpty() || ShioriCategory.DEFAULT_CATEGORY_ID in ids
        } else {
            categoryId in ids
        }
        entry.copy(inCategory = member)
    }.sortedBy { it.inCategory.not() }

    override suspend fun shelfManga(): List<CategoryManga> =
        shelf.values.map { (entry, _) -> entry.copy(inCategory = false) }

    override suspend fun setMangaCategories(mangaId: Long, categoryIds: Set<Long>): CategoryMutation {
        val row = shelf[mangaId] ?: return CategoryMutation.Failed("漫画不在书架")
        row.second.clear()
        row.second.addAll(categoryIds)
        recount()
        return CategoryMutation.Success
    }

    override suspend fun addToCategory(mangaIds: List<Long>, categoryId: Long): CategoryMutation {
        mangaIds.forEach { shelf[it]?.second?.add(categoryId) }
        recount()
        return CategoryMutation.Success
    }

    override suspend fun removeFromCategory(mangaIds: List<Long>, categoryId: Long): CategoryMutation {
        mangaIds.forEach { shelf[it]?.second?.remove(categoryId) }
        recount()
        return CategoryMutation.Success
    }

    private fun recount() {
        _categories.value = _categories.value.map { category ->
            val count = if (category.isSystem) {
                shelf.values.count { (_, ids) -> ids.isEmpty() || ShioriCategory.DEFAULT_CATEGORY_ID in ids }
            } else {
                shelf.values.count { (_, ids) -> category.id in ids }
            }
            category.copy(mangaCount = count)
        }
    }

    private fun normalise(list: List<ShioriCategory>): List<ShioriCategory> {
        val system = list.filter(ShioriCategory::isSystem)
        val others = list.filterNot(ShioriCategory::isSystem)
            .sortedBy(ShioriCategory::order)
            .mapIndexed { index, category -> category.copy(order = index.toLong()) }
        return system + others
    }
}

/** In-memory sort-tag store for previews/tests; mirrors the desktop preference-backed rules. */
class InMemorySortTagStore(initial: List<String> = emptyList()) : SortTagStore {

    private val _tags = MutableStateFlow(initial.mapIndexed { index, name -> SortTag(name, index) })
    override val tags: StateFlow<List<SortTag>> = _tags.asStateFlow()

    override suspend fun refresh() = Unit

    override suspend fun create(name: String): SortTagMutation {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return SortTagMutation.InvalidName
        if (_tags.value.any { it.name.equals(trimmed, ignoreCase = true) }) return SortTagMutation.DuplicateName
        _tags.value = _tags.value + SortTag(trimmed, _tags.value.size)
        return SortTagMutation.Success
    }

    override suspend fun delete(name: String): SortTagMutation {
        if (_tags.value.none { it.name == name }) return SortTagMutation.Failed("标签不存在")
        _tags.value = _tags.value.filterNot { it.name == name }.mapIndexed { index, tag -> tag.copy(index = index) }
        return SortTagMutation.Success
    }

    override suspend fun move(name: String, up: Boolean): SortTagMutation {
        val list = _tags.value.toMutableList()
        val from = list.indexOfFirst { it.name == name }
        if (from < 0) return SortTagMutation.Failed("标签不存在")
        val to = if (up) from - 1 else from + 1
        if (to !in list.indices) return SortTagMutation.Success
        list.add(to, list.removeAt(from))
        _tags.value = list.mapIndexed { index, tag -> tag.copy(index = index) }
        return SortTagMutation.Success
    }
}
