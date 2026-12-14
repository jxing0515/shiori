package app.shiori.desktop.integration

import app.shiori.desktop.data.SqlCategoryStore
import app.shiori.desktop.data.SqlSortTagStore
import app.shiori.ui.model.CategoryMutation
import app.shiori.ui.model.ShioriCategory
import app.shiori.ui.model.SortTagMutation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.ShioriDataLayer
import tachiyomi.domain.manga.model.Manga
import java.nio.file.Path

/**
 * T14 persistence tests on the real SQLite database (JUnit 5, no Compose, no network).
 *
 * They pin the acceptance points that the UI tests cannot prove on their own:
 *  1. category CRUD lands in `categories` and survives a database restart;
 *  2. ordering (up/down) is `Category.order` and is still dense/ordered after reopening;
 *  3. membership is `mangas_categories` (via `MangaRepository.setMangaCategories`) — visible as
 *     `LibraryManga.categories`, so the library filter and the category screens agree;
 *  4. deleting a category keeps the manga on the shelf and makes them uncategorized (= default
 *     category), while "delete and remove" clears `favorite`;
 *  5. sort tags are written in upstream's `"<index>|<name>"` format and keep their order after a
 *     restart.
 */
class CategoryStoreDbTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @AfterEach
    fun tearDown() {
        scope.cancel()
    }

    private fun open(dir: Path): ShioriDataLayer =
        ShioriDataLayer.open(dir.toFile()).also { it.registerInjekt() }

    private suspend fun ShioriDataLayer.addManga(url: String, title: String): Manga {
        mangaRepository.insertNetworkManga(
            listOf(
                // The JVM port's `Manga` is an immutable data class (unlike upstream `SManga`).
                // `title` is a computed getter (ogTitle + custom info), so the stored column to
                // set is `ogTitle`; mutating create()'s defaults is impossible.
                Manga.create().copy(
                    url = url,
                    ogTitle = title,
                    source = 42L,
                    favorite = true,
                ),
            ),
            updateInfo = false,
        )
        // Re-read so the test works with the real row id (insertNetworkManga does not have to
        // hand back generated ids for every dialect).
        return requireNotNull(mangaRepository.getMangaByUrlAndSourceId(url, 42L)) {
            "manga $url was not inserted"
        }
    }

    // --- 1: default category is fixed ------------------------------------------------------
    @Test
    fun defaultCategoryIsFirstAndCannotBeRenamedOrDeleted(@TempDir dir: Path) = runBlocking {
        val data = open(dir)
        try {
            val store = SqlCategoryStore(data)
            store.refresh()
            val categories = store.categories.value
            assertTrue(categories.first().isSystem, "default category must sort first")
            assertEquals(1, categories.count { it.isSystem })
            assertEquals(ShioriCategory.DEFAULT_CATEGORY_NAME, categories.first().name)
            assertTrue(store.rename(ShioriCategory.DEFAULT_CATEGORY_ID, "改名") is CategoryMutation.Failed)
            assertTrue(store.delete(ShioriCategory.DEFAULT_CATEGORY_ID, false) is CategoryMutation.Failed)
        } finally {
            data.close()
        }
    }

    // --- 1 + 2: CRUD and ordering survive a restart ----------------------------------------
    @Test
    fun createRenameReorderPersistAcrossDatabaseRestart(@TempDir dir: Path) = runBlocking {
        val first = open(dir)
        try {
            val store = SqlCategoryStore(first)
            store.refresh()
            assertEquals(CategoryMutation.Success, store.create("在看"))
            assertEquals(CategoryMutation.Success, store.create("想补"))
            assertEquals(CategoryMutation.DuplicateName, store.create("在看"))
            val onGoing = store.categories.value.first { it.name == "在看" }
            assertEquals(CategoryMutation.Success, store.rename(onGoing.id, "在追"))
            assertEquals(CategoryMutation.Success, store.move(onGoing.id, up = false))
        } finally {
            first.close()
        }

        val second = open(dir)
        try {
            val store = SqlCategoryStore(second)
            store.refresh()
            val names = store.categories.value.map { it.name }
            assertEquals(listOf(ShioriCategory.DEFAULT_CATEGORY_NAME, "想补", "在追"), names)
            // `order` is dense again after the reopen (what the up/down buttons rely on).
            val orders = store.categories.value.filterNot(ShioriCategory::isSystem).map { it.order }
            assertEquals(listOf(0L, 1L), orders)
        } finally {
            second.close()
        }
    }

    // --- 3: membership lives in mangas_categories ------------------------------------------
    @Test
    fun mangaMembershipIsVisibleThroughTheLibraryAndSurvivesRestart(@TempDir dir: Path) = runBlocking {
        val first = open(dir)
        var categoryId = 0L
        var mangaId = 0L
        var secondId = 0L
        try {
            val store = SqlCategoryStore(first)
            store.refresh()
            assertEquals(CategoryMutation.Success, store.create("在看"))
            categoryId = store.categories.value.first { !it.isSystem }.id
            mangaId = first.addManga("/m/one", "作品一").id
            secondId = first.addManga("/m/two", "作品二").id

            assertEquals(CategoryMutation.Success, store.addToCategory(listOf(mangaId, secondId), categoryId))
            store.refresh()
            assertEquals(2, store.categories.value.first { it.id == categoryId }.mangaCount)
            assertTrue(store.mangaFor(categoryId).filter { it.inCategory }.map { it.title }.containsAll(listOf("作品一", "作品二")))

            // Removing one leaves the other in place; the library's category list agrees.
            assertEquals(CategoryMutation.Success, store.removeFromCategory(listOf(mangaId), categoryId))
            assertEquals(listOf(categoryId), first.mangaRepository.getLibraryManga()
                .first { it.manga.id == secondId }.categories)
            assertEquals(
                listOf(ShioriCategory.DEFAULT_CATEGORY_ID),
                first.mangaRepository.getLibraryManga().first { it.manga.id == mangaId }.categories,
            )
        } finally {
            first.close()
        }

        val second = open(dir)
        try {
            val store = SqlCategoryStore(second)
            store.refresh()
            assertEquals(1, store.categories.value.first { it.id == categoryId }.mangaCount)
            assertEquals(mangaId, second.mangaRepository.getLibraryManga()
                .first { it.manga.id == mangaId }.manga.id)
            assertEquals(
                listOf(ShioriCategory.DEFAULT_CATEGORY_ID),
                second.mangaRepository.getLibraryManga().first { it.manga.id == mangaId }.categories,
            )
        } finally {
            second.close()
        }
    }

    // --- 4: delete semantics ----------------------------------------------------------------
    @Test
    fun deletingCategoryKeepsMangaOnShelfAndFallsBackToDefault(@TempDir dir: Path) = runBlocking {
        val data = open(dir)
        try {
            val store = SqlCategoryStore(data)
            store.refresh()
            assertEquals(CategoryMutation.Success, store.create("临时"))
            val categoryId = store.categories.value.first { it.name == "临时" }.id
            val manga = data.addManga("/m/temp", "临时作品")
            store.addToCategory(listOf(manga.id), categoryId)

            assertEquals(CategoryMutation.Success, store.delete(categoryId, deleteManga = false))
            val library = data.mangaRepository.getLibraryManga()
            assertEquals(1, library.size, "manga must stay on the shelf")
            assertEquals(
                listOf(ShioriCategory.DEFAULT_CATEGORY_ID),
                library.first().categories,
                "membership row cascades away -> default category",
            )
            store.refresh()
            assertEquals(1, store.categories.value.first { it.isSystem }.mangaCount)
            assertTrue(store.categories.value.none { it.id == categoryId })
        } finally {
            data.close()
        }
    }

    @Test
    fun deletingCategoryWithMangaRemovesThemFromTheShelf(@TempDir dir: Path) = runBlocking {
        val data = open(dir)
        try {
            val store = SqlCategoryStore(data)
            store.refresh()
            assertEquals(CategoryMutation.Success, store.create("临时"))
            val categoryId = store.categories.value.first { it.name == "临时" }.id
            val manga = data.addManga("/m/gone", "要移除的作品")
            store.addToCategory(listOf(manga.id), categoryId)

            assertEquals(CategoryMutation.Success, store.delete(categoryId, deleteManga = true))
            assertTrue(data.mangaRepository.getLibraryManga().isEmpty(), "favorite was cleared")
            assertEquals(false, data.mangaRepository.getMangaById(manga.id).favorite)
        } finally {
            data.close()
        }
    }

    // --- 5: sort tags -----------------------------------------------------------------------
    @Test
    fun sortTagsUseUpstreamFormatAndKeepOrderAfterRestart(@TempDir dir: Path) = runBlocking {
        val first = open(dir)
        try {
            val store = SqlSortTagStore(first)
            store.refresh()
            assertTrue(store.tags.value.isEmpty())
            assertEquals(SortTagMutation.Success, store.create("优先"))
            assertEquals(SortTagMutation.Success, store.create("其次"))
            assertEquals(SortTagMutation.Success, store.create("最后"))
            assertEquals(SortTagMutation.DuplicateName, store.create("优先"))
            assertEquals(SortTagMutation.Success, store.move("最后", up = true))
            assertEquals(listOf("优先", "最后", "其次"), store.tags.value.map { it.name })

            // Raw preference values keep upstream's "<index>|<name>" encoding.
            val raw = tachiyomi.domain.library.service.LibraryPreferences(first.preferences)
                .sortTagsForLibrary().get()
            assertEquals(setOf("0|优先", "1|最后", "2|其次"), raw)
        } finally {
            first.close()
        }

        val second = open(dir)
        try {
            val store = SqlSortTagStore(second)
            store.refresh()
            assertEquals(listOf("优先", "最后", "其次"), store.tags.value.map { it.name })
            assertEquals(listOf(0, 1, 2), store.tags.value.map { it.index })

            assertEquals(SortTagMutation.Success, store.delete("最后"))
            assertEquals(listOf("优先", "其次"), store.tags.value.map { it.name })
            val raw = tachiyomi.domain.library.service.LibraryPreferences(second.preferences)
                .sortTagsForLibrary().get()
            assertEquals(setOf("0|优先", "1|其次"), raw)
            assertFalse(raw.any { it.contains("最后") })
        } finally {
            second.close()
        }
    }
}
