package app.shiori.desktop.data

import app.shiori.desktop.source.SourceKeys
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.settings.SettingsKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.ShioriDataLayer
import tachiyomi.domain.category.model.Category
import java.io.File

/**
 * T21 acceptance for the default-category write path (real SQLite).
 *
 * The setting is the exact key upstream reads (`default_category`), `SqlLibraryStore.add` applies
 * it via `MangaRepository.setMangaCategories`, and a deleted default category degrades to "no
 * category" instead of writing a dangling id or throwing.
 */
class SqlLibraryStoreDefaultCategoryTest {

    private fun openData(dir: File): ShioriDataLayer =
        ShioriDataLayer.open(dir).also { it.registerInjekt() }

    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun summary(url: String, title: String) = MangaSummary(
        sourceId = SOURCE_ID.toString(),
        url = url,
        title = title,
        thumbnailUrl = null,
        coverSeed = title.hashCode(),
    )

    private fun setDefaultCategory(data: ShioriDataLayer, categoryId: Long?) {
        data.preferences
            .getInt(SettingsKeys.DEFAULT_CATEGORY, SettingsKeys.DEFAULT_CATEGORY_NONE)
            .set(categoryId?.toInt() ?: SettingsKeys.DEFAULT_CATEGORY_NONE)
    }

    private suspend fun mangaId(data: ShioriDataLayer, url: String): Long =
        data.mangaRepository.getMangaByUrlAndSourceId(url, SourceKeys.of(SOURCE_ID.toString()))!!.id

    private suspend fun categoryIdsOf(data: ShioriDataLayer, mangaId: Long): Set<Long> =
        data.categoryRepository.getCategoriesByMangaId(mangaId).map { it.id }.toSet()

    @Test
    fun `new shelf entry joins the configured default category`(@TempDir dir: File) = runBlocking {
        val data = openData(dir)
        val scope = newScope()
        try {
            val categoryId = data.categoryRepository.insert(
                Category(id = -1, name = "Action", order = 0, flags = 0, hidden = false),
            )
            setDefaultCategory(data, categoryId)

            SqlLibraryStore(data, scope).add(summary("https://ex.test/alpha", "Alpha"))

            val id = mangaId(data, "https://ex.test/alpha")
            assertEquals(setOf(categoryId), categoryIdsOf(data, id))
        } finally {
            scope.cancel()
            data.close()
        }
    }

    @Test
    fun `deleted default category degrades to no category`(@TempDir dir: File) = runBlocking {
        val data = openData(dir)
        val scope = newScope()
        try {
            val categoryId = data.categoryRepository.insert(
                Category(id = -1, name = "Temp", order = 0, flags = 0, hidden = false),
            )
            setDefaultCategory(data, categoryId)
            // The user deletes the category afterwards; the preference now points at a dead id.
            data.categoryRepository.delete(categoryId)

            // Must not throw, must not attach a dangling id.
            SqlLibraryStore(data, scope).add(summary("https://ex.test/beta", "Beta"))

            val id = mangaId(data, "https://ex.test/beta")
            assertTrue(categoryIdsOf(data, id).isEmpty(), "no category expected, got ${categoryIdsOf(data, id)}")
            // The stale preference is kept (upstream behaviour) — only this add degrades.
            assertEquals(
                categoryId.toInt(),
                data.preferences.getInt(SettingsKeys.DEFAULT_CATEGORY, -1).get(),
            )
        } finally {
            scope.cancel()
            data.close()
        }
    }

    @Test
    fun `default category survives a restart and still applies to new entries`(@TempDir dir: File) = runBlocking {
        var data = openData(dir)
        var scope = newScope()
        val categoryId: Long
        try {
            categoryId = data.categoryRepository.insert(
                Category(id = -1, name = "Ongoing", order = 0, flags = 0, hidden = false),
            )
            setDefaultCategory(data, categoryId)
            SqlLibraryStore(data, scope).add(summary("https://ex.test/first", "First"))
            assertEquals(setOf(categoryId), categoryIdsOf(data, mangaId(data, "https://ex.test/first")))
        } finally {
            scope.cancel()
            data.close()
        }

        // New process: reopen the same data directory.
        data = openData(dir)
        scope = newScope()
        try {
            assertEquals(
                categoryId,
                data.preferences.getInt(SettingsKeys.DEFAULT_CATEGORY, -1).get().toLong(),
                "the default category must be read back from preferences.json",
            )
            SqlLibraryStore(data, scope).add(summary("https://ex.test/second", "Second"))
            assertEquals(setOf(categoryId), categoryIdsOf(data, mangaId(data, "https://ex.test/second")))
        } finally {
            scope.cancel()
            data.close()
        }
    }

    private companion object {
        const val SOURCE_ID = 100L
    }
}
