package app.shiori.desktop.data

import app.shiori.ui.data.CategoryStore
import app.shiori.ui.model.CategoryManga
import app.shiori.ui.model.CategoryMutation
import app.shiori.ui.model.ShioriCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import shiori.log.JvmLog
import shiori.log.JvmLogLevel
import tachiyomi.data.ShioriDataLayer
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryUpdate
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.MangaUpdate

/**
 * T14 category adapter over the already-ported T3 repositories — **no new storage**.
 *
 * Mapping decisions (all mirror upstream `CategoryScreenModel` / `DeleteCategory`):
 *  - row `_id = 0` is the system "默认分类": always first, not renamable/deletable; its count is
 *    the number of shelf entries with **no** explicit category (`LibraryManga.categories` empty);
 *    every other category counts entries whose `categories` contains its id;
 *  - `Category.order` is what the up/down buttons rewrite (upstream `ReorderCategory` does the
 *    same swap-and-renumber), so ordering survives a restart through the database;
 *  - deleting a category leaves the manga on the shelf: `mangas_categories` has
 *    `ON DELETE CASCADE`, so they fall back to "no category" = the default category. Shiori also
 *    offers "delete and remove from shelf" (`deleteManga = true`), which clears `favorite` first;
 *  - membership changes go through `MangaRepository.setMangaCategories` (replace-set semantics),
 *    the same call the reader/detail wiring already uses.
 */
class SqlCategoryStore(
    private val data: ShioriDataLayer,
) : CategoryStore {

    private val mangaRepository = data.mangaRepository
    private val categoryRepository = data.categoryRepository
    private val state = MutableStateFlow<List<ShioriCategory>>(emptyList())

    override val categories: StateFlow<List<ShioriCategory>> = state.asStateFlow()


    override suspend fun refresh() = withContext(Dispatchers.IO) {
        val library = mangaRepository.getLibraryManga()
        state.value = categoryRepository.getAll()
            .sortedWith(compareBy<Category>({ if (it.isSystemCategory) 0 else 1 }, { it.order }))
            .map { category ->
                ShioriCategory(
                    id = category.id,
                    name = category.name.ifBlank { ShioriCategory.DEFAULT_CATEGORY_NAME },
                    order = category.order,
                    isSystem = category.isSystemCategory,
                    hidden = category.hidden,
                    mangaCount = countFor(category, library),
                )
            }
    }

    /**
     * `libraryView` coalesces a missing membership to `0` (`coalesce(MC.categories, '0')`), so the
     * default category is present in `categories` exactly when the manga is uncategorized.
     */
    private fun countFor(category: Category, library: List<LibraryManga>): Int =
        library.count { category.id in it.categories }

    override suspend fun create(name: String): CategoryMutation = withContext(Dispatchers.IO) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return@withContext CategoryMutation.InvalidName
        val existing = categoryRepository.getAll()
        if (existing.any { it.name.equals(trimmed, ignoreCase = true) }) {
            return@withContext CategoryMutation.DuplicateName
        }
        runCatching {
            categoryRepository.insert(
                Category(
                    id = 0,
                    name = trimmed,
                    order = (existing.maxOfOrNull { it.order } ?: 0L) + 1,
                    flags = 0,
                    hidden = false,
                ),
            )
        }.onFailure { return@withContext CategoryMutation.Failed(it.message ?: it::class.java.simpleName) }
        refresh()
        CategoryMutation.Success
    }

    override suspend fun rename(id: Long, name: String): CategoryMutation = withContext(Dispatchers.IO) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return@withContext CategoryMutation.InvalidName
        val current = categoryRepository.get(id) ?: return@withContext CategoryMutation.Failed("分类不存在")
        if (current.isSystemCategory) return@withContext CategoryMutation.Failed("默认分类不能重命名")
        if (categoryRepository.getAll().any { it.id != id && it.name.equals(trimmed, ignoreCase = true) }) {
            return@withContext CategoryMutation.DuplicateName
        }
        runCatching { categoryRepository.updatePartial(CategoryUpdate(id = id, name = trimmed)) }
            .onFailure { return@withContext CategoryMutation.Failed(it.message ?: "rename failed") }
        refresh()
        CategoryMutation.Success
    }

    override suspend fun delete(id: Long, deleteManga: Boolean): CategoryMutation = withContext(Dispatchers.IO) {
        val target = categoryRepository.get(id) ?: return@withContext CategoryMutation.Failed("分类不存在")
        if (target.isSystemCategory) return@withContext CategoryMutation.Failed("默认分类不能删除")
        runCatching {
            val members = mangaRepository.getLibraryManga().filter { id in it.categories }
            if (deleteManga) {
                // Removing from the shelf is `favorite = false` (upstream keeps the row/history).
                members.forEach { entry ->
                    mangaRepository.update(MangaUpdate(id = entry.manga.id, favorite = false))
                }
            }
            // Do not rely on `ON DELETE CASCADE`: the JDBC driver can hand out a connection where
            // `PRAGMA foreign_keys` was not applied, and then the membership rows survive a
            // deleted category (CategoryStoreDbTest caught exactly that: categories stayed [1]).
            // Clear them through the existing repository call; survivors become uncategorized,
            // which `libraryView` reports as category "0" (the default category).
            members.forEach { entry ->
                mangaRepository.setMangaCategories(
                    entry.manga.id,
                    entry.categories.filterNot { it == id },
                )
            }
            categoryRepository.delete(id)
        }.onFailure { return@withContext CategoryMutation.Failed(it.message ?: "delete failed") }

        // Upstream renumbers after a delete so up/down keeps a dense order.
        val remaining = categoryRepository.getAll()
        categoryRepository.updatePartial(
            remaining.mapIndexed { index, category -> CategoryUpdate(id = category.id, order = index.toLong()) },
        )
        refresh()
        CategoryMutation.Success
    }

    override suspend fun move(id: Long, up: Boolean): CategoryMutation = withContext(Dispatchers.IO) {
        val ordered = categoryRepository.getAll()
            .filterNot(Category::isSystemCategory)
            .sortedBy(Category::order)
            .toMutableList()
        val from = ordered.indexOfFirst { it.id == id }
        if (from < 0) return@withContext CategoryMutation.Failed("分类不存在")
        val to = if (up) from - 1 else from + 1
        if (to !in ordered.indices) return@withContext CategoryMutation.Success
        ordered.add(to, ordered.removeAt(from))
        runCatching {
            categoryRepository.updatePartial(
                ordered.mapIndexed { index, category -> CategoryUpdate(id = category.id, order = index.toLong()) },
            )
        }.onFailure { return@withContext CategoryMutation.Failed(it.message ?: "reorder failed") }
        refresh()
        CategoryMutation.Success
    }

    override suspend fun mangaFor(categoryId: Long): List<CategoryManga> = withContext(Dispatchers.IO) {
        mangaRepository.getLibraryManga()
            .map { it.toCategoryManga(categoryId) }
            .sortedWith(compareByDescending<CategoryManga> { it.inCategory }.thenBy { it.title.lowercase() })
    }

    override suspend fun shelfManga(): List<CategoryManga> = withContext(Dispatchers.IO) {
        mangaRepository.getLibraryManga()
            .map { it.toCategoryManga(categoryId = null) }
            .sortedBy { it.title.lowercase() }
    }

    override suspend fun setMangaCategories(mangaId: Long, categoryIds: Set<Long>): CategoryMutation =
        withContext(Dispatchers.IO) {
            runCatching { mangaRepository.setMangaCategories(mangaId, categoryIds.toList()) }
                .onFailure { return@withContext CategoryMutation.Failed(it.message ?: "set categories failed") }
            refresh()
            CategoryMutation.Success
        }

    override suspend fun addToCategory(mangaIds: List<Long>, categoryId: Long): CategoryMutation =
        mutateMembership(mangaIds, categoryId, add = true)

    override suspend fun removeFromCategory(mangaIds: List<Long>, categoryId: Long): CategoryMutation =
        mutateMembership(mangaIds, categoryId, add = false)

    private suspend fun mutateMembership(
        mangaIds: List<Long>,
        categoryId: Long,
        add: Boolean,
    ): CategoryMutation = withContext(Dispatchers.IO) {
        runCatching {
            mangaIds.forEach { mangaId ->
                val current = data.categoryRepository.getCategoriesByMangaId(mangaId).map { it.id }.toMutableSet()
                if (add) current.add(categoryId) else current.remove(categoryId)
                mangaRepository.setMangaCategories(mangaId, current.toList())
            }
        }.onFailure { return@withContext CategoryMutation.Failed(it.message ?: "membership failed") }
        refresh()
        CategoryMutation.Success
    }

    private fun LibraryManga.toCategoryManga(categoryId: Long?): CategoryManga {
        val member = when (categoryId) {
            null -> false
            // The default category is "no explicit category"; `libraryView` stores that as `0`.
            else -> categoryId in categories
        }
        return CategoryManga(
            mangaId = manga.id,
            title = manga.title,
            sourceId = manga.source,
            url = manga.url,
            inCategory = member,
            author = manga.author,
            unreadCount = unreadCount.coerceAtLeast(0L).toInt(),
        )
    }

    private fun log(stage: String, error: Throwable) {
        JvmLog.log(
            JvmLogLevel.ERROR.priority,
            "SqlCategoryStore",
            "$stage failed: ${error::class.java.simpleName}: ${error.message}",
        )
    }
}
